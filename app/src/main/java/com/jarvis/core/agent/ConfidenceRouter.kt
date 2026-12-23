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
 * - 0.35 .. 0.75 with low-risk reversible tool (toggle_system, scroll_screen, launch_app, inspect_camera) -> Auto-execute.
 * - 0.35 .. 0.75 with mutating UI tool (click_node, click_xy, input_text) -> Speak confirmation via Kokoro TTS and wait for yes/no.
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
            call.name == ToolRegistry.CLICK_LABEL && isRiskyLabelArgs(call.argsJson) -> {
                pendingConfirmation = call
                RouteDecision.RequestConfirmation(
                    call = call,
                    confidence = response.confidence,
                    prompt = "This taps a sensitive action button. Say yes or no to confirm."
                )
            }
            response.confidence > autoExecuteThreshold -> {
                pendingConfirmation = null
                RouteDecision.AutoExecute(call, response.confidence)
            }
            call.name in LOW_RISK_AUTO_TOOLS && response.confidence >= confirmThreshold -> {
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
     * Supports English as well as informal Belgaum Hindi / Marathi / Kannada replies.
     * Returns the confirmed [ToolCall] on affirmative, or null on negative / no pending call.
     */
    fun handleConfirmationTranscript(transcript: String): ToolCall? {
        val pending = pendingConfirmation ?: return null
        return when {
            DialectNormalizer.isAffirmative(transcript) -> {
                pendingConfirmation = null
                pending
            }
            DialectNormalizer.isNegative(transcript) -> {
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

    private fun isRiskyLabelArgs(argsJson: String): Boolean {
        val obj = MiniJson.parseObject(argsJson) ?: return true
        val label = (obj["label"] as? String).orEmpty()
        return isRiskyLabel(label)
    }

    companion object {
        private val RISKY_LABEL_REGEX = Regex(
            "\\b(send|pay|buy|purchase|order|delete|remove|uninstall|transfer|confirm|submit|format|reset|erase|call)\\b",
            RegexOption.IGNORE_CASE
        )

        fun isRiskyLabel(label: String): Boolean = RISKY_LABEL_REGEX.containsMatchIn(label)

        private val UI_INTERACTION_TOOLS = setOf(
            ToolRegistry.CLICK_NODE,
            ToolRegistry.CLICK_XY,
            ToolRegistry.CLICK_LABEL,
            ToolRegistry.INPUT_TEXT,
            ToolRegistry.SCROLL_SCREEN,
            ToolRegistry.CAPTURE_PHOTO,
            ToolRegistry.DRAFT_MESSAGE
        )

        // Reversible actions that should run immediately without an annoying yes/no prompt.
        // Sensitive UI tap/type tools (click_node, click_xy, input_text, risky click_label)
        // still require > 0.75 or explicit confirmation.
        private val LOW_RISK_AUTO_TOOLS = setOf(
            ToolRegistry.TOGGLE_SYSTEM,
            ToolRegistry.SCROLL_SCREEN,
            ToolRegistry.LAUNCH_APP,
            ToolRegistry.INSPECT_CAMERA,
            ToolRegistry.CAPTURE_PHOTO,
            ToolRegistry.GLOBAL_ACTION,
            ToolRegistry.CLICK_LABEL,
            ToolRegistry.DRAFT_MESSAGE
        )
    }
}
