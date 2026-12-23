package com.jarvis.core.agent

/**
 * Pure-Kotlin dictation cleanup & action-suggestion pipeline.
 * Bridges any Android keyboard mic (Gboard offline Indian English/Hindi, SwiftKey, etc.)
 * to LiteRT-LM Gemma 4 E2B cleanup with instant zero-RAM offline fallback when unloaded.
 */
data class DictationResult(
    val rawText: String,
    val cleanedIntent: String,
    val answer: String,
    val usedDeepBrain: Boolean,
    val suggestedNote: String,
    val suggestedReminder: String
)

object DictationPipeline {
    private val FILLER_PREFIX = Regex(
        "^(?:um+|uh+|ah+|er+|like|so|okay|ok|accha|achha|arre|arey|sunno|suno|yaar|bro|hey\\s+lili|lili)[,\\s]+",
        RegexOption.IGNORE_CASE
    )
    private val NOTE_PREFIX = Regex(
        "^(?:note(?:\\s+down|\\s+that)?|save\\s+(?:a\\s+)?note|write\\s+down|yaad\\s+rakhna(?:\\s+ki)?|likh\\s+lo)[:\\s-]+",
        RegexOption.IGNORE_CASE
    )
    private val REMINDER_PREFIX = Regex(
        "^(?:remind\\s+me(?:\\s+to)?|set\\s+(?:a\\s+)?reminder(?:\\s+to|\\s+for)?|yaad\\s+dila(?:na|do)|reminder)[:\\s-]+",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE = Regex("\\s+")

    /**
     * Cleans common dictation noise & filler words without requiring an LLM in RAM.
     */
    fun cleanRawSurface(raw: String): String {
        var text = raw.replace('\n', ' ').replace(MULTI_SPACE, " ").trim()
        repeat(2) {
            text = FILLER_PREFIX.replace(text, "").trim()
        }
        return text
    }

    /**
     * Instant offline fallback when Gemma 4 E2B is not imported/loaded.
     */
    fun offlineFallback(
        rawText: String,
        normalizer: DialectNormalizer? = null
    ): DictationResult {
        val surface = cleanRawSurface(rawText)
        if (surface.isEmpty()) {
            return DictationResult(
                rawText = rawText,
                cleanedIntent = "",
                answer = "Type or dictate a sentence with your keyboard mic first.",
                usedDeepBrain = false,
                suggestedNote = "",
                suggestedReminder = ""
            )
        }

        val normalized = normalizer?.normalize(surface)?.normalized?.ifBlank { surface } ?: surface
        val noteCandidate = NOTE_PREFIX.replace(surface, "").trim().ifEmpty { surface }
        val reminderCandidate = REMINDER_PREFIX.replace(surface, "").trim().ifEmpty { surface }

        val hint = when {
            REMINDER_PREFIX.containsMatchIn(surface) -> "Looks like a reminder — tap Add Reminder."
            NOTE_PREFIX.containsMatchIn(surface) -> "Looks like a note — tap Save Note."
            else -> "Cleaned offline (import/load Gemma 4 E2B for deep Hinglish cleanup)."
        }

        return DictationResult(
            rawText = rawText.trim(),
            cleanedIntent = normalized,
            answer = hint,
            usedDeepBrain = false,
            suggestedNote = noteCandidate,
            suggestedReminder = reminderCandidate
        )
    }

    /**
     * Wraps Gemma 4 E2B's [LiteRtPromptHelper.CleanInterpretation] into actionable UI suggestions.
     */
    fun fromDeepBrain(
        rawText: String,
        interpreted: LiteRtPromptHelper.CleanInterpretation
    ): DictationResult {
        val rawClean = cleanRawSurface(rawText)
        val intent = interpreted.intent.trim().ifEmpty { rawClean }
        val noteCandidate = NOTE_PREFIX.replace(intent, "").trim().ifEmpty { rawClean }
        val reminderCandidate = REMINDER_PREFIX.replace(intent, "").trim().ifEmpty { intent }
        return DictationResult(
            rawText = rawText.trim(),
            cleanedIntent = intent,
            answer = interpreted.answer.trim(),
            usedDeepBrain = true,
            suggestedNote = noteCandidate,
            suggestedReminder = reminderCandidate
        )
    }
}
