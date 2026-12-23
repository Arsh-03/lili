package com.jarvis.core.vault

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

data class DetectedCommitment(
    val title: String,
    val sourceText: String,
    val dueEpochMs: Long?,
    val hasExplicitDateOrTime: Boolean
)

/**
 * Pure-Kotlin commitment / promise detector with English + Hinglish trigger phrases
 * and a deterministic [Clock]-injected relative date/time parser.
 */
object CommitmentDetector {
    private val COMMITMENT_REGEX = Regex(
        "\\b(?:" +
            "i\\s+will|i'll|i\\s+am\\s+going\\s+to|i'm\\s+going\\s+to|" +
            "let'?s\\s+meet|we\\s+(?:can|will|should)\\s+meet|meeting\\s+(?:with|at|on|tomorrow|today)|" +
            "i\\s+promise|remind\\s+me(?:\\s+to)?|don'?t\\s+let\\s+me\\s+forget|" +
            "have\\s+to\\s+(?:call|meet|send|submit|pay|buy|reply|check)|" +
            "need\\s+to\\s+(?:call|meet|send|submit|pay|buy|reply|check)|" +
            "will\\s+(?:call|meet|send|submit|pay|buy|reply|message|text|email)|" +
            "call\\s+(?:karunga|karungi|karta|karti|kar\\s+dunga)|" +
            "bhej\\s+(?:dunga|dungi|doon)|milte\\s+hai(?:n)?|milna\\s+hai|" +
            "yaad\\s+dila(?:na|do|dena)|reminder\\s+(?:set|rakh)" +
            ")\\b",
        RegexOption.IGNORE_CASE
    )

    private val TIME_AM_PM = Regex("\\b(1[0-2]|0?[1-9])(?::([0-5]\\d))?\\s*(am|pm)\\b", RegexOption.IGNORE_CASE)
    private val TIME_24H = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b")
    private val TIME_BAJE = Regex("\\b(1[0-2]|0?[1-9])(?::([0-5]\\d))?\\s*baje\\b", RegexOption.IGNORE_CASE)

    private val WEEKDAYS = mapOf(
        "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY, "somwar" to DayOfWeek.MONDAY,
        "tuesday" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY, "mangalwar" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY, "budhwar" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "thu" to DayOfWeek.THURSDAY, "guruwar" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY, "shukrawar" to DayOfWeek.FRIDAY,
        "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY, "shaniwar" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY, "raviwar" to DayOfWeek.SUNDAY
    )

    private val CLEAN_PREFIX = Regex(
        "^(?:hey\\s+lili|lili|ok(?:ay)?|accha|yaar|bro)[,\\s]+",
        RegexOption.IGNORE_CASE
    )

    /**
     * Detects a commitment/promise inside a spoken or dictated sentence.
     * Ignores very short utterances (<= 3 words) to avoid noise false positives.
     */
    fun detect(text: String, clock: Clock = Clock.systemDefaultZone()): DetectedCommitment? {
        val cleaned = text.trim()
        val wordCount = cleaned.split(Regex("\\s+")).count { it.isNotBlank() }
        if (wordCount <= 3) return null
        if (!COMMITMENT_REGEX.containsMatchIn(cleaned)) return null

        val duePair = parseRelativeDateTime(cleaned, clock)
        val title = extractTitle(cleaned)
        return DetectedCommitment(
            title = title,
            sourceText = cleaned,
            dueEpochMs = duePair.first,
            hasExplicitDateOrTime = duePair.second
        )
    }

    /**
     * Deterministic relative date/time parser supporting English + Hinglish phrases.
     * Returns `(epochMillisOrNull, hasExplicitDateOrTime)`.
     */
    fun parseRelativeDateTime(text: String, clock: Clock = Clock.systemDefaultZone()): Pair<Long?, Boolean> {
        val now = ZonedDateTime.now(clock)
        val lower = text.lowercase()

        var date: LocalDate? = null
        when {
            lower.contains("day after tomorrow") || Regex("\\bparso\\b").containsMatchIn(lower) -> {
                date = now.toLocalDate().plusDays(2)
            }
            Regex("\\b(?:tomorrow|kal)\\b").containsMatchIn(lower) -> {
                date = now.toLocalDate().plusDays(1)
            }
            Regex("\\b(?:tonight|aaj\\s+raat)\\b").containsMatchIn(lower) -> {
                date = now.toLocalDate()
            }
            Regex("\\b(?:today|aaj)\\b").containsMatchIn(lower) -> {
                date = now.toLocalDate()
            }
            else -> {
                for ((word, dow) in WEEKDAYS) {
                    if (Regex("\\b$word\\b").containsMatchIn(lower)) {
                        date = now.toLocalDate().with(TemporalAdjusters.next(dow))
                        break
                    }
                }
            }
        }

        val time: LocalTime? = parseTime(lower)
        if (date == null && time == null) return null to false

        val resolvedDate = date ?: run {
            val today = now.toLocalDate()
            val candidate = today.atTime(time!!).atZone(now.zone)
            if (candidate.isBefore(now)) today.plusDays(1) else today
        }
        val resolvedTime = time ?: when {
            lower.contains("tonight") || lower.contains("aaj raat") -> LocalTime.of(21, 0)
            else -> LocalTime.of(9, 0)
        }
        val zdt = resolvedDate.atTime(resolvedTime).atZone(now.zone)
        return zdt.toInstant().toEpochMilli() to true
    }

    private fun parseTime(lower: String): LocalTime? {
        TIME_AM_PM.find(lower)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val ampm = m.groupValues[3].lowercase()
            if (ampm == "pm" && h != 12) h += 12
            if (ampm == "am" && h == 12) h = 0
            return LocalTime.of(h.coerceIn(0, 23), min.coerceIn(0, 59))
        }
        TIME_BAJE.find(lower)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toIntOrNull() ?: 0
            // Disambiguate Hinglish "baje" using context words.
            val isMorning = Regex("\\b(?:subah|morning)\\b").containsMatchIn(lower)
            val isEvening = Regex("\\b(?:shaam|evening|raat|night|dopahar)\\b").containsMatchIn(lower)
            if (isEvening && h in 1..11) h += 12
            else if (!isMorning && h in 1..7) h += 12
            return LocalTime.of(h.coerceIn(0, 23), min.coerceIn(0, 59))
        }
        TIME_24H.find(lower)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            return LocalTime.of(h.coerceIn(0, 23), min.coerceIn(0, 59))
        }
        return when {
            Regex("\\b(?:morning|subah)\\b").containsMatchIn(lower) -> LocalTime.of(9, 0)
            Regex("\\b(?:afternoon|dopahar)\\b").containsMatchIn(lower) -> LocalTime.of(14, 0)
            Regex("\\b(?:evening|shaam)\\b").containsMatchIn(lower) -> LocalTime.of(18, 0)
            Regex("\\b(?:tonight|night|raat)\\b").containsMatchIn(lower) -> LocalTime.of(21, 0)
            else -> null
        }
    }

    private fun extractTitle(raw: String): String {
        var s = CLEAN_PREFIX.replace(raw.trim(), "").trim()
        s = s.replace(Regex("^(?:remind\\s+me\\s+to|i\\s+will|i'll|i\\s+promise\\s+to|don'?t\\s+let\\s+me\\s+forget\\s+to)\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
        return s.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }.take(96)
    }
}
