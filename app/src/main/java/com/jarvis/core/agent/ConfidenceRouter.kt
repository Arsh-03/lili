package com.jarvis.core.agent

import com.jarvis.core.security.PackageGuard

data class ToolCall(
    val name: String,
    val argsJson: String
)

data class RouterResponse(
    val functionCalls: List<ToolCall>,
    val confidence: Double,
    val raw: String = ""
)

sealed class RouteDecision {
    data class AutoExecute(val call: ToolCall, val confidence: Double) : RouteDecision()
    data class RequestConfirmation(val call: ToolCall, val confidence: Double, val prompt: String) : RouteDecision()
    data class FallbackToLlm(val reason: String, val confidence: Double) : RouteDecision()
    data class BlockedByGuard(val packageName: String, val reason: String) : RouteDecision()
}

/**
 * Safety-gated confidence router for Needle 3 tool calls:
 * - Blocked package -> ALWAYS refuse (before any confidence check).
 * - > 0.75 with non-empty tool call -> Auto-execute.
 * - 0.35 .. 0.75 with non-empty tool call -> Speak confirmation via Kokoro TTS and wait for yes/no.
 * - < 0.35 or empty function_calls -> Route to FallbackLlmManager.
 */
class ConfidenceRouter(
    private val autoExecuteThreshold: Double = 0.75,
    private val confirmThreshold: Double = 0.35
) {
    @Volatile
    private var pendingConfirmation: ToolCall? = null

    fun decide(response: RouterResponse, activePackage: String?): RouteDecision {
        val call = response.functionCalls.firstOrNull()
        val isUiAction = call != null && call.name in UI_INTERACTION_TOOLS

        if (isUiAction && PackageGuard.isBlocked(activePackage)) {
            pendingConfirmation = null
            val pkg = activePackage ?: "unknown"
            return RouteDecision.BlockedByGuard(
                packageName = pkg,
                reason = PackageGuard.blockedReason(pkg) ?: "Sensitive package blocked."
            )
        }

        if (call == null) {
            pendingConfirmation = null
            return RouteDecision.FallbackToLlm("NO_FUNCTION_CALL", response.confidence)
        }

        return when {
            response.confidence > autoExecuteThreshold -> {
                pendingConfirmation = null
                RouteDecision.AutoExecute(call, response.confidence)
            }
            response.confidence >= confirmThreshold -> {
                pendingConfirmation = call
                RouteDecision.RequestConfirmation(
                    call = call,
                    confidence = response.confidence,
                    prompt = "Do you want me to run ${call.name}? Say yes or no."
                )
            }
            else -> {
                pendingConfirmation = null
                RouteDecision.FallbackToLlm("LOW_CONFIDENCE", response.confidence)
            }
        }
    }

    /**
     * Resolves a pending medium-confidence confirmation from a spoken "yes" / "no" transcript.
     * Returns the confirmed [ToolCall] on yes, or null on no/no pending call.
     */
    fun handleConfirmationTranscript(transcript: String): ToolCall? {
        val pending = pendingConfirmation ?: return null
        val normalized = transcript.trim().lowercase()
        return when {
            normalized.startsWith("yes") || normalized == "yeah" || normalized == "confirm" -> {
                pendingConfirmation = null
                pending
            }
            normalized.startsWith("no") || normalized == "cancel" || normalized == "stop" -> {
                pendingConfirmation = null
                null
            }
            else -> null
        }
    }

    fun hasPendingConfirmation(): Boolean = pendingConfirmation != null

    fun clearPending() {
        pendingConfirmation = null
    }

    companion object {
        private val UI_INTERACTION_TOOLS = setOf(
            ToolRegistry.CLICK_NODE,
            ToolRegistry.CLICK_XY,
            ToolRegistry.INPUT_TEXT,
            ToolRegistry.SCROLL_SCREEN
        )
    }
}
