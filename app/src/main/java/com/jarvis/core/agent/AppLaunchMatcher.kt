package com.jarvis.core.agent

import kotlin.math.max

data class LaunchableApp(
    val label: String,
    val packageName: String
)

data class AppMatch(
    val app: LaunchableApp,
    val score: Int,
    val reason: String
)

/**
 * Pure-Kotlin offline matcher mapping spoken app names (including Whisper splits and
 * Indian-English phonetic misrecognitions like "and tick gravity" -> "Antigravity"
 * or "whats up" -> "WhatsApp") to an installed Android launcher app.
 */
object AppLaunchMatcher {
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun findBestMatch(query: String, installed: List<LaunchableApp>): LaunchableApp? {
        return findBestMatchWithReason(query, installed)?.app
    }

    fun findBestMatchWithReason(query: String, installed: List<LaunchableApp>): AppMatch? {
        val raw = query.trim()
        if (raw.length < 2 || installed.isEmpty()) return null
        val norm = normalize(raw)
        val compact = norm.replace(" ", "")
        if (compact.isEmpty()) return null

        // 1. Exact package name match
        installed.firstOrNull { it.packageName.equals(raw, ignoreCase = true) }?.let {
            return AppMatch(it, 100, "exact package")
        }

        // 2. Exact normalized app label match ("WhatsApp" == "whatsapp")
        installed.firstOrNull { normalize(it.label) == norm }?.let {
            return AppMatch(it, 100, "exact name")
        }

        // 3. Exact compact app label match ("anti gravity" == "Antigravity", "playstore" == "Play Store")
        installed.firstOrNull { normalize(it.label).replace(" ", "") == compact }?.let {
            return AppMatch(it, 98, "joined name")
        }

        // 4. Exact joined phonetic match ("auntie gravity" -> "Antigravity", "whats up" -> "WhatsApp")
        val qPhonCompact = phoneticCompact(norm)
        if (qPhonCompact.length >= 4) {
            installed.firstOrNull { phoneticCompact(normalize(it.label)) == qPhonCompact }?.let {
                return AppMatch(it, 94, "phonetic")
            }
        }

        // 5. Label prefix match (shortest label wins so "WhatsApp" beats "WhatsApp Business")
        installed
            .filter { normalize(it.label).startsWith(norm) }
            .minByOrNull { it.label.length }
            ?.let { return AppMatch(it, 88, "prefix") }

        // 6. Label substring match (shortest label wins)
        installed
            .filter {
                val labelNorm = normalize(it.label)
                labelNorm.contains(norm) || labelNorm.replace(" ", "").contains(compact)
            }
            .minByOrNull { it.label.length }
            ?.let { return AppMatch(it, 82, "contains") }

        // 7. Package segment exact match (e.g. com.whatsapp -> "whatsapp")
        installed
            .filter { app ->
                app.packageName.lowercase().split('.').any { it == compact }
            }
            .minByOrNull { it.packageName.length }
            ?.let { return AppMatch(it, 80, "package segment") }

        // 8. Fuzzy + phonetic joined-word match (handles Whisper syllable splits like
        //    "and tick gravity" -> "andtikgraviti" vs "antigraviti", distance 2 / 85%).
        if (qPhonCompact.length >= 5) {
            var best: AppMatch? = null
            for (app in installed) {
                val labelNorm = normalize(app.label)
                val labelCompact = labelNorm.replace(" ", "")
                val labelPhon = phoneticCompact(labelNorm)
                val pkgTail = app.packageName.lowercase().substringAfterLast('.')
                val pkgPhon = phoneticCompact(pkgTail)

                val candidateScore = maxOf(
                    fuzzyPhoneticScore(compact, labelCompact, qPhonCompact, labelPhon),
                    if (pkgPhon.length >= 5) fuzzyPhoneticScore(compact, pkgTail, qPhonCompact, pkgPhon) else 0
                )
                if (candidateScore >= MIN_FUZZY_SCORE) {
                    val prev = best
                    if (prev == null ||
                        candidateScore > prev.score ||
                        (candidateScore == prev.score && app.label.length < prev.app.label.length)
                    ) {
                        best = AppMatch(app, candidateScore, "fuzzy phonetic")
                    }
                }
            }
            if (best != null) return best
        }

        return null
    }

    private fun fuzzyPhoneticScore(
        qRaw: String,
        cRaw: String,
        qPhon: String,
        cPhon: String
    ): Int {
        if (cPhon.length < 4 || qPhon.length < 5) return 0
        val maxLen = max(qPhon.length, cPhon.length)
        val distPhon = ContactNameMatcher.levenshtein(qPhon, cPhon)
        val simPhon = 1.0 - (distPhon.toDouble() / maxLen.toDouble())
        val maxAllowed = when {
            maxLen >= 10 -> 3
            maxLen >= 7 -> 2
            else -> 1
        }
        val phonScore = if (distPhon <= maxAllowed && simPhon >= 0.71) {
            (simPhon * 95.0).toInt().coerceIn(0, 93)
        } else {
            0
        }

        val rawMaxLen = max(qRaw.length, cRaw.length)
        val distRaw = ContactNameMatcher.levenshtein(qRaw, cRaw)
        val simRaw = 1.0 - (distRaw.toDouble() / rawMaxLen.toDouble())
        val rawAllowed = if (rawMaxLen >= 10) 3 else if (rawMaxLen >= 7) 2 else 1
        val rawScore = if (distRaw <= rawAllowed && simRaw >= 0.71) {
            (simRaw * 96.0).toInt().coerceIn(0, 95)
        } else {
            0
        }

        return max(phonScore, rawScore)
    }

    private fun phoneticCompact(norm: String): String {
        val base = ContactNameMatcher.phoneticKey(norm)
            .replace(" ", "")
            .replace('e', 'i')
            .replace('d', 't')
            .replace('g', 'k')
            .replace('v', 'f')
            .replace('b', 'p')
        val sb = StringBuilder(base.length)
        for (ch in base) {
            if (sb.isEmpty() || sb[sb.length - 1] != ch) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun normalize(value: String): String =
        value.lowercase()
            .replace(NON_ALNUM, " ")
            .trim()

    private const val MIN_FUZZY_SCORE = 68
}
