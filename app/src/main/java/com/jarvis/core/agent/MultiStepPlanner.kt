package com.jarvis.core.agent

/**
 * Pure-Kotlin splitter that turns compound commands (e.g. "first open YouTube and then go to
 * Reels page and then close YouTube and then open WhatsApp and message my friend Mars Koli, 'Hi'")
 * into ordered single-step commands (max 6 steps).
 *
 * Rules:
 * - Always splits on explicit sequence markers (", then", "and then", "after that", "then", ";").
 * - Only splits on "and" / ", and" when followed by a real command verb so phrases like
 *   "message Rahul hi and bye" or "open YouTube shorts and music" are NOT chopped mid-phrase.
 * - Never splits on "or".
 * - Keeps everything inside a "message/text/dm/whatsapp <contact> ..." body intact.
 */
object MultiStepPlanner {
    const val MAX_STEPS = 6

    private val MULTI_SPACE = Regex("\\s+")
    private val STRONG_SEPARATOR_REGEX = Regex(
        """(?:\s*,\s*then\s+|\s+and\s+then\s+|\s+after\s+that\s+|\s+then\s+|\s*;\s*)""",
        RegexOption.IGNORE_CASE
    )
    private val WEAK_AND_REGEX = Regex(
        """(?:\s*,\s*and\s+|\s+and\s+)""",
        RegexOption.IGNORE_CASE
    )
    private val ACTION_VERB_START = Regex(
        """^(?:first|second|third|finally|next|please|open|launch|start|close|exit|quit|go|take|switch|tap|click|press|message|text|whatsapp|dm|send|scroll|swipe|prev|previous|turn|enable|disable|search|find|type|draft|capture|snap|inspect|look|back|home)\b""",
        RegexOption.IGNORE_CASE
    )
    private val MESSAGE_VERB_PREFIX = Regex(
        """^(?:send\s+(?:a\s+)?message\s+to|message|whatsapp|text|dm)\s+\S+.*$""",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_ORDINAL_OR_POLITE = Regex(
        """^(?:(?:hey|hi|ok|okay)\s+)?(?:lili\s+)?(?:(?:first|second|third|fourth|finally|please)\s+[,:]?\s*)*""",
        RegexOption.IGNORE_CASE
    )
    private val APP_TAB_SHORTCUT = Regex(
        """^(?:open|launch)\s+(youtube)\s+(shorts|reels|subscriptions|library|home)$|^(?:open|launch)\s+(instagram)\s+(reels|home|profile|search|explore)$""",
        RegexOption.IGNORE_CASE
    )
    private val EDGE_PUNCT = Regex("""^[\s,.;:!?]+|[\s,.;:!?]+$""")

    fun split(rawCommand: String): List<String> {
        val trimmed = rawCommand.trim().replace(MULTI_SPACE, " ")
        if (trimmed.isEmpty()) return emptyList()

        val cleaned = trimmed.trimEnd('.', '!', '?').trim()
        if (cleaned.isEmpty()) return emptyList()

        // Split using strong sequence markers first, then only verb-gated "and".
        val roughSteps = splitByMarkers(cleaned)
        val result = mutableListOf<String>()
        for (rawStep in roughSteps) {
            val step = rawStep.replace(EDGE_PUNCT, "").replace(LEADING_ORDINAL_OR_POLITE, "").trim()
            if (step.isEmpty()) continue

            // Convenience expansion: "open YouTube shorts" -> ["open YouTube", "go to Shorts"]
            val shortcut = APP_TAB_SHORTCUT.matchEntire(step)
            if (shortcut != null) {
                val app = shortcut.groupValues[1].ifEmpty { shortcut.groupValues[3] }
                val tab = shortcut.groupValues[2].ifEmpty { shortcut.groupValues[4] }
                result.add("open $app")
                result.add("go to $tab")
            } else {
                result.add(step)
            }
            if (result.size >= MAX_STEPS) break
        }
        return result.take(MAX_STEPS).ifEmpty { listOf(cleaned) }
    }

    private fun splitByMarkers(input: String): List<String> {
        val out = mutableListOf<String>()
        val combined = Regex(
            """${STRONG_SEPARATOR_REGEX.pattern}|${WEAK_AND_REGEX.pattern}""",
            RegexOption.IGNORE_CASE
        )

        var start = 0
        for (match in combined.findAll(input)) {
            val sep = match.value
            val before = input.substring(start, match.range.first).replace(EDGE_PUNCT, "").trim()
            val after = input.substring(match.range.last + 1).trim()
            if (before.isEmpty() || after.isEmpty()) continue

            val beforeNoPrefix = before.replace(LEADING_ORDINAL_OR_POLITE, "").trim()
            // Never split inside a message draft body.
            if (MESSAGE_VERB_PREFIX.matches(beforeNoPrefix)) {
                val isExplicitNextCommand = STRONG_SEPARATOR_REGEX.matches(sep) && ACTION_VERB_START.containsMatchIn(after)
                if (!isExplicitNextCommand) {
                    continue
                }
            }

            val isStrong = STRONG_SEPARATOR_REGEX.matches(sep)
            val afterStartsAction = ACTION_VERB_START.containsMatchIn(after)
            if (isStrong || afterStartsAction) {
                out.add(before)
                if (out.size >= MAX_STEPS - 1) {
                    out.add(after)
                    return out
                }
                start = match.range.last + 1
            }
        }
        val tail = input.substring(start).replace(EDGE_PUNCT, "").trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }
}
