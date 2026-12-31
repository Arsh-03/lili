package com.jarvis.core.agent

/**
 * Pure-Kotlin prompt builder & output cleaner for the Deep Brain fallback LLM
 * (Gemma 4 E2B via LiteRT-LM). Stays 100% JVM unit-testable.
 */
object LiteRtPromptHelper {
    const val CHAT_SYSTEM_PROMPT =
        "You are Lili, a helpful, concise offline phone assistant. " +
            "The user speaks Indian English or informal Hindi/Hinglish (sometimes with typos from speech recognition). " +
            "Answer clearly in plain English (under 3-4 short sentences unless asked for detail)."

    const val CLEAN_SYSTEM_PROMPT =
        "You clean noisy speech-to-text transcripts from an Indian-English / Hinglish phone user " +
            "and figure out what they meant. Reply in this exact format:\n" +
            "INTENT: <one clean English command or question>\n" +
            "ANSWER: <short helpful explanation or reply, 1-2 sentences>"

    fun buildCleanSystemPrompt(personaPrompt: String = ""): String {
        val tone = personaPrompt.trim().take(240)
        val tonePart = if (tone.isNotEmpty()) "\nPersona/tone for ANSWER: $tone" else ""
        return CLEAN_SYSTEM_PROMPT + tonePart
    }

    fun buildDraftSystemPrompt(personaPrompt: String = ""): String {
        val tone = personaPrompt.trim().take(180)
        val base = "Write one short, natural, polite reply (max 18 words) on the user's behalf. " +
            "Output ONLY the reply text, no quotes."
        return if (tone.isNotEmpty()) "$base Tone: $tone" else base
    }

    fun buildCleanPrompt(rawTranscript: String, activeApp: String = ""): String {
        val cleaned = rawTranscript.trim()
        val appPart = if (activeApp.isNotBlank()) "Current app: $activeApp\n" else ""
        return "${appPart}Noisy transcript: \"$cleaned\""
    }

    data class CleanInterpretation(
        val intent: String,
        val answer: String
    )

    fun parseCleanResponse(raw: String, fallbackInput: String): CleanInterpretation {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return CleanInterpretation(fallbackInput.trim(), "")

        val intentRegex = Regex("(?im)^INTENT:\\s*(.+)$")
        val answerRegex = Regex("(?ims)^ANSWER:\\s*(.+)$")
        val intent = intentRegex.find(trimmed)?.groupValues?.get(1)?.trim()
            ?.trim('"', '\'')
            ?.takeIf { it.isNotEmpty() }
            ?: trimmed.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { fallbackInput.trim() }
        val answer = answerRegex.find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()
        return CleanInterpretation(intent = intent, answer = answer)
    }

    fun formatFallbackReply(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Deep Brain returned an empty reply."
        val obj = MiniJson.parseObject(trimmed) ?: return trimmed
        if (obj["ok"] == false || obj.containsKey("error_code")) {
            val code = obj["error_code"]?.toString() ?: "ERROR"
            val msg = obj["message"]?.toString() ?: trimmed
            return "$code: $msg"
        }
        return (obj["text"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: trimmed
    }

    /**
     * Detects corrupted multilingual token-salad output (e.g. Cyrillic + CJK + Tamil + Thai +
     * Arabic + Devanagari mixed together in one short reply). Normal English uses 0 non-Latin
     * scripts and Hindi/Hinglish uses at most 1 (Devanagari).
     */
    fun isLikelyGibberish(text: String): Boolean {
        if (text.length < 18) return false
        val scripts = mutableSetOf<String>()
        for (ch in text) {
            val code = ch.code
            when {
                code in 0x0400..0x04FF -> scripts.add("CYRILLIC")
                code in 0x0600..0x06FF -> scripts.add("ARABIC")
                code in 0x0900..0x097F -> scripts.add("DEVANAGARI")
                code in 0x0B80..0x0BFF -> scripts.add("TAMIL")
                code in 0x0E00..0x0E7F -> scripts.add("THAI")
                code in 0x3040..0x30FF -> scripts.add("KANA")
                code in 0x4E00..0x9FFF -> scripts.add("CJK")
                code in 0xAC00..0xD7AF -> scripts.add("HANGUL")
            }
            if (scripts.size >= 3) return true
        }
        return false
    }
}
