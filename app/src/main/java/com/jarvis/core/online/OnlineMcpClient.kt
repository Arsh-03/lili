package com.jarvis.core.online

import com.jarvis.core.agent.MiniJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class OnlineExecutionResult(
    val ok: Boolean,
    val summary: String,
    val body: String = ""
)

/**
 * Approval-gated Online MCP client implemented strictly with JDK [HttpURLConnection]
 * (ZERO OkHttp, Retrofit, analytics SDKs, or background network calls; `CACTUS_TELEMETRY=0`).
 *
 * Every request MUST be staged via [requestApproval] and explicitly approved by the user
 * via [approveAndExecute] while [OnlineMcpConfigStore.onlineEnabled] is `true`.
 */
class OnlineMcpClient(
    private val configStore: OnlineMcpConfigStore
) {
    private val _pendingRequest = MutableStateFlow<OnlineApprovalRequest?>(null)
    val pendingRequest: StateFlow<OnlineApprovalRequest?> = _pendingRequest.asStateFlow()

    private val _lastResult = MutableStateFlow<OnlineExecutionResult?>(null)
    val lastResult: StateFlow<OnlineExecutionResult?> = _lastResult.asStateFlow()

    fun requestApproval(request: OnlineApprovalRequest): OnlinePolicyDecision {
        val decision = OnlineMcpPolicy.validateRequest(configStore.isOnlineEnabled(), request.url)
        if (!decision.allowed) {
            _lastResult.value = OnlineExecutionResult(false, decision.reason)
            return decision
        }
        _pendingRequest.value = request
        return decision
    }

    fun denyPending() {
        val req = _pendingRequest.value ?: return
        _pendingRequest.value = null
        _lastResult.value = OnlineExecutionResult(false, "Denied by user: ${req.displayTarget}")
    }

    /**
     * Executes the currently staged request strictly after explicit user approval.
     * Caller MUST invoke off the main thread (`Dispatchers.IO`).
     */
    fun approveAndExecute(requestId: String): OnlineExecutionResult {
        val req = _pendingRequest.value
            ?: return OnlineExecutionResult(false, "No pending online request.").also { _lastResult.value = it }
        if (req.id != requestId) {
            return OnlineExecutionResult(false, "Approval token mismatch.").also { _lastResult.value = it }
        }
        _pendingRequest.value = null

        val decision = OnlineMcpPolicy.validateRequest(configStore.isOnlineEnabled(), req.url)
        if (!decision.allowed) {
            return OnlineExecutionResult(false, decision.reason).also { _lastResult.value = it }
        }

        val result = when (req.type) {
            OnlineActionType.WEB_SEARCH -> executeWebSearch(req.url)
            OnlineActionType.WEB_FETCH -> executeWebFetch(req.url)
            OnlineActionType.WORKSPACE_CALL -> executeWorkspaceScaffold(req)
        }
        _lastResult.value = result
        return result
    }

    private fun executeWebSearch(urlStr: String): OnlineExecutionResult {
        val raw = httpGet(urlStr) ?: return OnlineExecutionResult(false, "Network request failed (offline or blocked).")
        val obj = MiniJson.parseObject(raw)
        if (obj == null) {
            val clean = OnlineMcpPolicy.stripHtmlAndCap(raw, 1_500)
            return OnlineExecutionResult(true, "Web search response received.", clean)
        }
        val abstractText = (obj["AbstractText"] as? String)?.trim().orEmpty()
        val heading = (obj["Heading"] as? String)?.trim().orEmpty()
        val related = (obj["RelatedTopics"] as? List<*>)
            ?.mapNotNull { entry -> (entry as? Map<*, *>)?.get("Text") as? String }
            ?.take(4)
            .orEmpty()

        val body = buildString {
            if (heading.isNotEmpty()) append("$heading\n")
            if (abstractText.isNotEmpty()) append("$abstractText\n\n")
            if (related.isNotEmpty()) {
                append("Related:\n")
                related.forEach { append("• $it\n") }
            }
        }.trim().ifEmpty { "No instant answer found for that query (try Fetch URL on a specific HTTPS page)." }

        return OnlineExecutionResult(true, "Search complete (no personal data sent).", body)
    }

    private fun executeWebFetch(urlStr: String): OnlineExecutionResult {
        val raw = httpGet(urlStr) ?: return OnlineExecutionResult(false, "Failed to fetch URL.")
        val cleaned = OnlineMcpPolicy.stripHtmlAndCap(raw, OnlineMcpPolicy.MAX_FETCH_CHARS)
        return OnlineExecutionResult(true, "Fetched ${cleaned.length} chars (HTTPS only).", cleaned)
    }

    /**
     * Clean Google Workspace MCP scaffold: requires user-supplied OAuth Client ID & HTTPS MCP endpoint.
     * Zero hardcoded secrets; reports honestly that OAuth sign-in must be completed before live calls.
     */
    private fun executeWorkspaceScaffold(req: OnlineApprovalRequest): OnlineExecutionResult {
        val cfg = configStore.workspaceConfig.value
        if (!cfg.isConfigured) {
            return OnlineExecutionResult(
                false,
                "Google Workspace OAuth Client ID / HTTPS endpoint not configured yet."
            )
        }
        return OnlineExecutionResult(
            false,
            "Workspace MCP scaffold ready (${cfg.mcpEndpointUrl}). Attach an OAuth bearer token flow to execute ${req.displayTarget}."
        )
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Lili-Android/1.0 (opt-in)")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream ?: return null
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(2048)
                while (sb.length < 32_768) {
                    val read = reader.read(buf)
                    if (read <= 0) break
                    sb.append(buf, 0, read)
                }
                sb.toString()
            }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
                // Safe disconnect.
            }
        }
    }
}
