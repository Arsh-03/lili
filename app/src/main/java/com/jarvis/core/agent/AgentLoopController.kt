package com.jarvis.core.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AgentLoopState(
    val lastRawCommand: String = "",
    val lastNormalizedCommand: String = "",
    val lastDecision: String = "IDLE",
    val lastRouteRaw: String = "",
    val pendingPrompt: String? = null,
    val lastActionResult: String = "",
    val history: List<String> = emptyList()
)

/**
 * Orchestrates the offline voice/text -> Needle 3 -> ConfidenceRouter -> ToolExecutor loop.
 * Pure Kotlin so the full routing + confirmation lifecycle is unit-testable on the JVM.
 */
class AgentLoopController(
    private val router: ConfidenceRouter,
    private val normalizer: DialectNormalizer,
    private val executor: ToolExecutor,
    private val routeWithModel: (transcript: String, screenJson: String, toolsJson: String) -> String,
    private val getScreenSnapshot: () -> Pair<String, String>,
    private val onSpeakPrompt: ((String) -> Unit)? = null,
    private val onFallback: ((rawCommand: String, normalizedCommand: String, reason: String) -> String)? = null,
    private val waitBetweenSteps: ((toolName: String) -> Unit)? = null,
    private val onConfirmationChanged: ((String?) -> Unit)? = null
) {
    private val lock = Any()
    private val _state = MutableStateFlow(AgentLoopState())
    val state: StateFlow<AgentLoopState> = _state.asStateFlow()

    fun processCommand(rawCommand: String, alreadyNormalized: Boolean = false): AgentLoopState {
        synchronized(lock) {
            val trimmed = rawCommand.trim()
            if (trimmed.isEmpty()) return _state.value

            // If awaiting a medium-confidence yes/no confirmation, resolve it before routing again.
            if (router.hasPendingConfirmation()) {
                return resolvePendingTranscriptLocked(trimmed)
            }

            val steps = MultiStepPlanner.split(trimmed)
            if (steps.size <= 1) {
                val single = executeSingleStepLocked(trimmed, alreadyNormalized)
                return publishState(single.state)
            }

            val summaries = mutableListOf<String>()
            var lastRawRoute = ""
            var normalizedCombined = steps.joinToString(" -> ")
            var finalState: AgentLoopState? = null

            for ((index, stepRaw) in steps.withIndex()) {
                val stepOutcome = executeSingleStepLocked(stepRaw, alreadyNormalized = false)
                lastRawRoute = stepOutcome.state.lastRouteRaw
                summaries.add("${index + 1}. ${stepOutcome.state.lastActionResult}")

                if (stepOutcome.halted) {
                    val decisionLabel = if (stepOutcome.state.pendingPrompt != null) {
                        stepOutcome.state.lastDecision
                    } else {
                        "MULTI_STEP (${index + 1}/${steps.size} stopped: ${stepOutcome.state.lastDecision})"
                    }
                    finalState = recordState(
                        raw = trimmed,
                        normalized = normalizedCombined,
                        decision = decisionLabel,
                        routeRaw = lastRawRoute,
                        pendingPrompt = stepOutcome.state.pendingPrompt,
                        result = summaries.joinToString(" | ")
                    )
                    break
                }

                if (index < steps.lastIndex && stepOutcome.executedToolName != null) {
                    waitBetweenSteps?.invoke(stepOutcome.executedToolName)
                }
            }

            val updated = finalState ?: recordState(
                raw = trimmed,
                normalized = normalizedCombined,
                decision = "MULTI_STEP (${steps.size}/${steps.size})",
                routeRaw = lastRawRoute,
                pendingPrompt = null,
                result = summaries.joinToString(" | ")
            )
            return publishState(updated)
        }
    }

    private data class StepOutcome(
        val state: AgentLoopState,
        val halted: Boolean,
        val executedToolName: String? = null
    )

    private fun executeSingleStepLocked(trimmed: String, alreadyNormalized: Boolean): StepOutcome {
        val normalized = if (alreadyNormalized) {
            trimmed
        } else {
            normalizer.normalize(trimmed).normalized
        }

        // Fast zero-latency reflex path for obvious, reversible commands (skips Needle 3 + node dump).
        val reflexCall = FastCommandMatcher.match(normalized)
        if (reflexCall != null) {
            if (reflexCall.name in GUARDED_REFLEX_TOOLS) {
                val (activePkg, _) = getScreenSnapshot()
                when (val decision = router.decide(RouterResponse(listOf(reflexCall), 1.0), activePkg)) {
                    is RouteDecision.BlockedByGuard -> {
                        val blocked = recordState(
                            raw = trimmed,
                            normalized = normalized,
                            decision = "BLOCKED (${decision.packageName})",
                            routeRaw = """{"reflex":true,"tool":"${reflexCall.name}"}""",
                            pendingPrompt = null,
                            result = decision.reason
                        )
                        return StepOutcome(blocked, halted = true)
                    }
                    is RouteDecision.RequestConfirmation -> {
                        onSpeakPrompt?.invoke(decision.prompt)
                        val confirmState = recordState(
                            raw = trimmed,
                            normalized = normalized,
                            decision = "CONFIRM (1.00)",
                            routeRaw = """{"reflex":true,"tool":"${reflexCall.name}","args":${reflexCall.argsJson}}""",
                            pendingPrompt = decision.prompt,
                            result = "Awaiting yes/no for ${decision.call.name}"
                        )
                        return StepOutcome(confirmState, halted = true)
                    }
                    else -> {
                        // Safe to proceed below.
                    }
                }
            }
            val reflexResult = executor.execute(reflexCall)
            val summary = "${if (reflexResult.ok) "OK" else "FAIL"} ${reflexResult.tool}: ${reflexResult.detail}"
            val reflexState = recordState(
                raw = trimmed,
                normalized = normalized,
                decision = "REFLEX_EXECUTE (1.00)",
                routeRaw = """{"reflex":true,"tool":"${reflexCall.name}","args":${reflexCall.argsJson}}""",
                pendingPrompt = null,
                result = summary
            )
            return StepOutcome(
                state = reflexState,
                halted = !reflexResult.ok,
                executedToolName = if (reflexResult.ok) reflexCall.name else null
            )
        }

        val (activePackage, screenJson) = getScreenSnapshot()
        val rawRoute = routeWithModel(normalized, screenJson, ToolRegistry.toCompactJson())
        val parsed = NeedleResponseParser.parse(rawRoute)
        val decision = router.decide(parsed, activePackage)

        return when (decision) {
            is RouteDecision.AutoExecute -> {
                val result = executor.execute(decision.call)
                val summary = "${if (result.ok) "OK" else "FAIL"} ${result.tool}: ${result.detail}"
                StepOutcome(
                    state = recordState(
                        raw = trimmed,
                        normalized = normalized,
                        decision = "AUTO_EXECUTE (${formatConf(decision.confidence)})",
                        routeRaw = rawRoute,
                        pendingPrompt = null,
                        result = summary
                    ),
                    halted = !result.ok,
                    executedToolName = if (result.ok) decision.call.name else null
                )
            }

            is RouteDecision.RequestConfirmation -> {
                onSpeakPrompt?.invoke(decision.prompt)
                StepOutcome(
                    state = recordState(
                        raw = trimmed,
                        normalized = normalized,
                        decision = "CONFIRM (${formatConf(decision.confidence)})",
                        routeRaw = rawRoute,
                        pendingPrompt = decision.prompt,
                        result = "Awaiting yes/no for ${decision.call.name}"
                    ),
                    halted = true
                )
            }

            is RouteDecision.FallbackToLlm -> {
                val fallbackResult = onFallback?.invoke(trimmed, normalized, decision.reason)
                val summary = if (fallbackResult == null) {
                    "Queued for Fallback LLM (not wired yet)."
                } else {
                    formatFallbackOutput(fallbackResult)
                }
                StepOutcome(
                    state = recordState(
                        raw = trimmed,
                        normalized = normalized,
                        decision = "FALLBACK (${decision.reason}, ${formatConf(decision.confidence)})",
                        routeRaw = rawRoute,
                        pendingPrompt = null,
                        result = summary
                    ),
                    halted = true
                )
            }

            is RouteDecision.BlockedByGuard -> {
                StepOutcome(
                    state = recordState(
                        raw = trimmed,
                        normalized = normalized,
                        decision = "BLOCKED (${decision.packageName})",
                        routeRaw = rawRoute,
                        pendingPrompt = null,
                        result = decision.reason
                    ),
                    halted = true
                )
            }
        }
    }

    fun confirmPending(): AgentLoopState {
        synchronized(lock) {
            if (!router.hasPendingConfirmation()) return _state.value
            return resolvePendingTranscriptLocked("yes")
        }
    }

    fun cancelPending(): AgentLoopState {
        synchronized(lock) {
            if (!router.hasPendingConfirmation()) return _state.value
            return resolvePendingTranscriptLocked("no")
        }
    }

    private fun resolvePendingTranscriptLocked(reply: String): AgentLoopState {
        val current = _state.value
        val confirmedCall = router.handleConfirmationTranscript(reply)
        val updated = when {
            confirmedCall != null -> {
                val result = executor.execute(confirmedCall)
                val summary = "${if (result.ok) "OK" else "FAIL"} ${result.tool}: ${result.detail}"
                recordState(
                    raw = reply,
                    normalized = reply,
                    decision = "CONFIRMED (${confirmedCall.name})",
                    routeRaw = current.lastRouteRaw,
                    pendingPrompt = null,
                    result = summary
                )
            }
            !router.hasPendingConfirmation() -> {
                recordState(
                    raw = reply,
                    normalized = reply,
                    decision = "CANCELLED",
                    routeRaw = current.lastRouteRaw,
                    pendingPrompt = null,
                    result = "Pending action cancelled."
                )
            }
            else -> {
                recordState(
                    raw = reply,
                    normalized = reply,
                    decision = "CONFIRM_RETRY",
                    routeRaw = current.lastRouteRaw,
                    pendingPrompt = current.pendingPrompt,
                    result = "Did not hear yes/no. Still waiting for confirmation."
                )
            }
        }
        return publishState(updated)
    }

    private fun publishState(next: AgentLoopState): AgentLoopState {
        _state.value = next
        onConfirmationChanged?.invoke(next.pendingPrompt)
        return next
    }

    private fun recordState(
        raw: String,
        normalized: String,
        decision: String,
        routeRaw: String,
        pendingPrompt: String?,
        result: String
    ): AgentLoopState {
        val entry = "$normalized -> $decision | $result"
        val newHistory = (listOf(entry) + _state.value.history).take(MAX_HISTORY)
        return AgentLoopState(
            lastRawCommand = raw,
            lastNormalizedCommand = normalized,
            lastDecision = decision,
            lastRouteRaw = routeRaw,
            pendingPrompt = pendingPrompt,
            lastActionResult = result,
            history = newHistory
        )
    }

    private fun formatFallbackOutput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Fallback returned empty output."
        val obj = MiniJson.parseObject(trimmed) ?: return trimmed
        if (obj.containsKey("error_code") || obj["ok"] == false) {
            val code = obj["error_code"]?.toString() ?: "FALLBACK_ERROR"
            val msg = obj["message"]?.toString() ?: trimmed
            return "$code: $msg"
        }
        val text = listOf("text", "response", "answer", "content")
            .firstNotNullOfOrNull { key -> (obj[key] as? String)?.trim()?.takeIf { it.isNotEmpty() } }
        return text ?: trimmed
    }

    private fun formatConf(value: Double): String = "%.2f".format(java.util.Locale.US, value)

    companion object {
        private const val MAX_HISTORY = 10
        private val GUARDED_REFLEX_TOOLS = setOf(
            ToolRegistry.SCROLL_SCREEN,
            ToolRegistry.CAPTURE_PHOTO,
            ToolRegistry.CLICK_LABEL,
            ToolRegistry.DRAFT_MESSAGE
        )
    }
}
