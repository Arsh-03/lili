package com.jarvis.core.online

import com.jarvis.core.agent.AliasKeyValueBackend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.net.URLEncoder
import java.util.UUID

enum class OnlineActionType {
    WEB_SEARCH,
    WEB_FETCH,
    WORKSPACE_CALL
}

data class OnlineApprovalRequest(
    val id: String = UUID.randomUUID().toString().take(8),
    val type: OnlineActionType,
    val method: String,
    val displayTarget: String,
    val url: String,
    val payloadPreview: String = "",
    val attachedContextSummary: String = "None (no voiceprint, inbox, or Vault data attached)"
)

data class OnlinePolicyDecision(
    val allowed: Boolean,
    val reason: String
)

data class WorkspaceConfig(
    val oauthClientId: String = "",
    val mcpEndpointUrl: String = ""
) {
    val isConfigured: Boolean
        get() = oauthClientId.isNotBlank() && mcpEndpointUrl.startsWith("https://", ignoreCase = true)
}

/**
 * Pure-Kotlin security policy & config store for Lili's approval-gated Online MCP mode.
 *
 * Guarantees:
 * - Master toggle defaults to **OFF**.
 * - HTTPS-only (blocks cleartext HTTP and private/loopback SSRF addresses).
 * - Never embeds hardcoded OAuth secrets or tokens.
 * - Never attaches voiceprint, WhatsApp inbox, or offline Vault data automatically.
 */
object OnlineMcpPolicy {
    const val MAX_FETCH_CHARS = 4_000
    private val SCRIPT_STYLE_REGEX = Regex("(?is)<(script|style)[^>]*>.*?</\\1>")
    private val TAG_REGEX = Regex("(?s)<[^>]+>")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun validateRequest(
        onlineModeEnabled: Boolean,
        urlString: String
    ): OnlinePolicyDecision {
        if (!onlineModeEnabled) {
            return OnlinePolicyDecision(false, "Online Mode is OFF. Turn it ON first to approve web requests.")
        }
        val trimmed = urlString.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Throwable) {
            return OnlinePolicyDecision(false, "Invalid URL format.")
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) {
            return OnlinePolicyDecision(false, "Only HTTPS URLs are permitted.")
        }
        val host = uri.host?.lowercase()?.trim().orEmpty()
        if (host.isEmpty()) {
            return OnlinePolicyDecision(false, "URL is missing a valid host.")
        }
        if (isDisallowedHost(host)) {
            return OnlinePolicyDecision(false, "Blocked private or loopback host: $host")
        }
        return OnlinePolicyDecision(true, "OK — awaiting explicit user approval.")
    }

    internal fun isDisallowedHost(host: String): Boolean {
        val clean = host.trim('[', ']').lowercase()
        if (clean == "localhost" || clean.endsWith(".local") || clean == "::1" || clean == "0.0.0.0") {
            return true
        }
        val ipv4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(clean)
        if (ipv4 != null) {
            val a = ipv4.groupValues[1].toIntOrNull() ?: return true
            val b = ipv4.groupValues[2].toIntOrNull() ?: return true
            if (a == 127 || a == 10 || a == 0) return true
            if (a == 169 && b == 254) return true
            if (a == 192 && b == 168) return true
            if (a == 172 && b in 16..31) return true
        }
        return false
    }

    fun buildDuckDuckGoSearchUrl(query: String): String {
        val encoded = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        return "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
    }

    fun stripHtmlAndCap(raw: String, maxChars: Int = MAX_FETCH_CHARS): String {
        val noScripts = SCRIPT_STYLE_REGEX.replace(raw, " ")
        val noTags = TAG_REGEX.replace(noScripts, " ")
        val decoded = noTags
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
        val collapsed = WHITESPACE_REGEX.replace(decoded, " ").trim()
        return if (collapsed.length > maxChars) collapsed.take(maxChars) + " …(truncated)" else collapsed
    }

    fun createSearchRequest(query: String): OnlineApprovalRequest {
        val q = query.trim().take(200)
        return OnlineApprovalRequest(
            type = OnlineActionType.WEB_SEARCH,
            method = "GET",
            displayTarget = "Web Search: \"$q\"",
            url = buildDuckDuckGoSearchUrl(q)
        )
    }

    fun createFetchRequest(url: String): OnlineApprovalRequest {
        val clean = url.trim()
        return OnlineApprovalRequest(
            type = OnlineActionType.WEB_FETCH,
            method = "GET",
            displayTarget = "Fetch URL: $clean",
            url = clean
        )
    }

    fun createWorkspaceRequest(actionName: String, endpointUrl: String, argsPreview: String): OnlineApprovalRequest {
        return OnlineApprovalRequest(
            type = OnlineActionType.WORKSPACE_CALL,
            method = "POST",
            displayTarget = "Google Workspace MCP: $actionName",
            url = endpointUrl.trim(),
            payloadPreview = argsPreview.take(240)
        )
    }
}

/**
 * Encrypted config store for Online Mode master toggle (default **OFF**) and
 * user-supplied Google Workspace OAuth Client ID (ZERO hardcoded secrets).
 */
class OnlineMcpConfigStore(
    private val backend: AliasKeyValueBackend
) {
    private val _onlineEnabled = MutableStateFlow(backend.getAllEntries()[KEY_ONLINE_ENABLED] == "true")
    val onlineEnabled: StateFlow<Boolean> = _onlineEnabled.asStateFlow()

    private val _workspaceConfig = MutableStateFlow(loadWorkspaceConfig())
    val workspaceConfig: StateFlow<WorkspaceConfig> = _workspaceConfig.asStateFlow()

    fun isOnlineEnabled(): Boolean = _onlineEnabled.value

    fun setOnlineEnabled(enabled: Boolean) {
        backend.putString(KEY_ONLINE_ENABLED, if (enabled) "true" else "false")
        _onlineEnabled.value = enabled
    }

    fun saveWorkspaceConfig(oauthClientId: String, mcpEndpointUrl: String): WorkspaceConfig {
        val next = WorkspaceConfig(
            oauthClientId = oauthClientId.trim().take(200),
            mcpEndpointUrl = mcpEndpointUrl.trim().take(300)
        )
        backend.putString(KEY_WS_CLIENT_ID, next.oauthClientId)
        backend.putString(KEY_WS_ENDPOINT, next.mcpEndpointUrl)
        _workspaceConfig.value = next
        return next
    }

    fun clearWorkspaceConfig(): WorkspaceConfig {
        backend.removeKey(KEY_WS_CLIENT_ID)
        backend.removeKey(KEY_WS_ENDPOINT)
        val empty = WorkspaceConfig()
        _workspaceConfig.value = empty
        return empty
    }

    private fun loadWorkspaceConfig(): WorkspaceConfig {
        val map = backend.getAllEntries()
        return WorkspaceConfig(
            oauthClientId = map[KEY_WS_CLIENT_ID].orEmpty().trim(),
            mcpEndpointUrl = map[KEY_WS_ENDPOINT].orEmpty().trim()
        )
    }

    companion object {
        private const val KEY_ONLINE_ENABLED = "online::master_enabled"
        private const val KEY_WS_CLIENT_ID = "online::ws_oauth_client_id"
        private const val KEY_WS_ENDPOINT = "online::ws_mcp_endpoint"
    }
}
