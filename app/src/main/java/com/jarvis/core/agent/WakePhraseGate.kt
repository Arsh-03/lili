package com.jarvis.core.agent

/**
 * Result of checking an incoming voice transcript for the wake phrase ("Lili" / "Hey Lili").
 */
sealed class WakeGateResult {
    data class WakeMatched(val command: String) : WakeGateResult()
    data object WakeOnly : WakeGateResult()
    data object Ignored : WakeGateResult()
}

/**
 * Pure-Kotlin wake-phrase gate preventing casual conversations ("I'm talking to you, turn on
 * the flashlight") from triggering actions during always-on voice listening.
 *
 * Accepts common Whisper spellings of "Lili" (including Indian-accent phonetic variants like
 * "lily", "lilly", "leeli", "lilee", and Devanagari "लीली").
 */
object WakePhraseGate {
    private val WAKE_PREFIX_REGEX = Regex(
        """^(?:(?:hey|hi|ok|okay|hello|yo|arey|arre|suno)\s+)?(?:lili|lily|lilly|leeli|lilee|lilli|lyly|leelee|लीली|लिली)(?:['’]s)?(?:\s*[,:.!?-]\s*|\s+|$)(.*)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    // Allow the wake phrase after a short lead-in clause ("... ok lili turn on flashlight").
    private val MID_SENTENCE_WAKE_REGEX = Regex(
        """\b(?:hey|hi|ok|okay)\s+(?:lili|lily|lilly|leeli|lilee|lilli|lyly|leelee|लीली|लिली)(?:\s*[,:.!?-]\s*|\s+)(.+)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val EDGE_PUNCT = Regex("""^[\s,.:;!?-]+|[\s,.:;!?-]+$""")

    fun filter(rawTranscript: String): WakeGateResult {
        val cleaned = rawTranscript.trim()
        if (cleaned.isEmpty()) return WakeGateResult.Ignored

        WAKE_PREFIX_REGEX.matchEntire(cleaned)?.let { match ->
            val rest = match.groupValues[1].replace(EDGE_PUNCT, "").trim()
            return if (rest.isEmpty()) WakeGateResult.WakeOnly else WakeGateResult.WakeMatched(rest)
        }

        MID_SENTENCE_WAKE_REGEX.find(cleaned)?.let { match ->
            val rest = match.groupValues[1].replace(EDGE_PUNCT, "").trim()
            if (rest.isNotEmpty()) return WakeGateResult.WakeMatched(rest)
        }

        return WakeGateResult.Ignored
    }
}
