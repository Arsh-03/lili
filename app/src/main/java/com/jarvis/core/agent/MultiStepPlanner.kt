package com.jarvis.core.agent

/**
 * Pure-Kotlin splitter that turns compound commands (e.g. "close YouTube and open WhatsApp",
 * "open YouTube then go to Shorts", "open WhatsApp and message Rahul hi I will be late")
 * into ordered single-step commands (max 4 steps).
 *
 * Preserves phrases like "do not disturb" and avoids splitting inside a message body after
 * "message <contact> ..." / "text <contact> ...".
 */
object MultiStepPlanner {
    const val MAX_STEPS = 4

    private val MULTI_SPACE = Regex("\\s+")
    private val SEPARATOR_REGEX = Regex(
        """(?:\s*,\s*then\s+|\s+and\s+then\s+|\s+after\s+that\s+|\s*,\s*and\s+|\s+then\s+|\s*;\s*|\s+and\s+)""",
        RegexOption.IGNORE_CASE
    )
    private val MESSAGE_VERB_PREFIX = Regex(
        """^(?:send\s+(?:a\s+)?message\s+to|message|whatsapp|text|dm)\s+\S+\s+.+$""",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_WAKE_OR_POLITE = Regex(
        """^(?:(?:hey|hi|ok|okay)\s+)?(?:lili\s+)?(?:please\s+)?""",
        RegexOption.IGNORE_CASE
    )
    private val EDGE_PUNCT = Regex("""^[\s,.;:!?]+|[\s,.;:!?]+$""")

    fun split(rawCommand: String): List<String> {
        val trimmed = rawCommand.trim().replace(MULTI_SPACE, " ")
        if (trimmed.isEmpty()) return emptyList()

        // Strip trailing sentence punctuation cleanly.
        val cleaned = trimmed.trimEnd('.', '!', '?').trim()
        if (cleaned.isEmpty()) return emptyList()

        // If the entire command is already a single message command ("message Rahul hi and bye"),
        // keep it intact so "and" inside the message body isn't split into a bogus step.
        val withoutPrefix = cleaned.replace(LEADING_WAKE_OR_POLITE, "").trim()
        if (MESSAGE_VERB_PREFIX.matches(withoutPrefix)) {
            return listOf(cleaned)
        }

        val matches = SEPARATOR_REGEX.findAll(cleaned).toList()
        if (matches.isEmpty()) return listOf(cleaned)

        val steps = mutableListOf<String>()
        var start = 0
        for (match in matches) {
            val part = cleaned.substring(start, match.range.first).replace(EDGE_PUNCT, "").trim()
            if (part.isNotEmpty()) {
                val partNoPrefix = part.replace(LEADING_WAKE_OR_POLITE, "").trim()
                if (MESSAGE_VERB_PREFIX.matches(partNoPrefix)) {
                    // Everything from this message step to the end belongs to the message body.
                    val rest = cleaned.substring(start).replace(EDGE_PUNCT, "").trim()
                    if (rest.isNotEmpty()) steps.add(rest)
                    return steps.take(MAX_STEPS)
                }
                steps.add(part)
                if (steps.size >= MAX_STEPS) return steps
            }
            start = match.range.last + 1
        }
        val tail = cleaned.substring(start).replace(EDGE_PUNCT, "").trim()
        if (tail.isNotEmpty()) steps.add(tail)

        return steps.take(MAX_STEPS).ifEmpty { listOf(cleaned) }
    }
}
