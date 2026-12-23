package com.jarvis.core.agent

import kotlin.math.min

/**
 * Pure-Kotlin phonetic + fuzzy matcher for Indian/English contact names
 * (e.g., "momma" -> "Mumma", "mars coli" -> "Mars Koli", "craz" -> "Craze").
 */
object ContactNameMatcher {
    /**
     * Normalizes spelling variations common in Whisper output for Indian names:
     * digraphs (ph->f, bh->b, dh->d, th->t, kh->k, gh->g, sh->s), v/w, c/k,
     * vowel confusions (o/u/a in momma/mumma/mama, ee/i, oo/u), doubled letters,
     * and trailing silent 'h'.
     */
    fun phoneticKey(input: String): String {
        var s = input.trim().lowercase()
            .replace(NON_ALNUM_SPACE, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
        if (s.isEmpty()) return ""

        val words = s.split(" ").filter { it.isNotEmpty() }.map { normalizeWord(it) }
        return words.joinToString(" ")
    }

    private fun normalizeWord(raw: String): String {
        var w = raw
            .replace("ph", "f")
            .replace("bh", "b")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("sh", "s")
            .replace("zh", "j")
            .replace("ck", "k")
            .replace("qu", "k")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("aa", "a")
            .replace("ai", "e")
            .replace("ay", "e")
            .replace("au", "o")
            .replace("ou", "o")
            .replace("w", "v")
            .replace("z", "s")
            .replace("c", "k")
            .replace("y", "i")
            .replace("o", "a")
            .replace("u", "a")

        // Collapse consecutive duplicate characters ("mumma"/"momma" -> "mama", "lilly" -> "lily").
        val sb = StringBuilder(w.length)
        for (ch in w) {
            if (sb.isEmpty() || sb[sb.length - 1] != ch) {
                sb.append(ch)
            }
        }
        w = sb.toString()

        // Drop trailing silent 'h' on longer words ("rohith" -> "rohit", "suresh" stays distinct).
        if (w.length > 4 && w.endsWith("h")) {
            w = w.dropLast(1)
        }
        return w
    }

    /**
     * Scores how well [candidate] matches [query] on a 0..100 scale.
     * Higher is better; returns 0 when not a plausible match.
     */
    fun score(query: String, candidate: String): Int {
        val q = query.trim().lowercase()
        val c = candidate.trim().lowercase()
        if (q.isEmpty() || c.isEmpty()) return 0

        if (c == q) return 100
        if (c.startsWith(q)) return (85 - (c.length - q.length).coerceAtMost(20)).coerceAtLeast(65)
        if (q.length >= 3 && c.contains(q)) return (60 - (c.length - q.length).coerceAtMost(20)).coerceAtLeast(40)

        val qPhon = phoneticKey(q)
        val cPhon = phoneticKey(c)
        if (qPhon.isEmpty() || cPhon.isEmpty()) return 0

        if (cPhon == qPhon) return 90
        if (qPhon.length >= 3 && cPhon.startsWith(qPhon)) {
            return (78 - (cPhon.length - qPhon.length).coerceAtMost(18)).coerceAtLeast(60)
        }
        if (qPhon.length >= 4 && cPhon.contains(qPhon)) {
            return (64 - (cPhon.length - qPhon.length).coerceAtMost(16)).coerceAtLeast(48)
        }

        // Compare per-token fuzzy match (handles "Mars Coli" vs "Mars Koli, Online" or "Momma" vs "Mumma ❤️").
        val qTokens = qPhon.split(" ").filter { it.isNotEmpty() }
        val cTokens = cPhon.split(" ").filter { it.isNotEmpty() }
        if (qTokens.size == 1 && cTokens.isNotEmpty()) {
            val bestToken = cTokens.minOf { levenshtein(qTokens[0], it) }
            val maxAllowed = maxDistance(qTokens[0].length)
            if (bestToken <= maxAllowed) {
                return (74 - bestToken * 10 - (cTokens.size - 1) * 4).coerceAtLeast(50)
            }
        } else if (qTokens.size > 1 && cTokens.size >= qTokens.size) {
            val fullDist = levenshtein(qPhon, cPhon.take(qPhon.length + 2).trim())
            if (fullDist <= maxDistance(qPhon.length)) {
                return (72 - fullDist * 8).coerceAtLeast(50)
            }
        }

        val rawDist = levenshtein(q, c)
        if (rawDist <= maxDistance(q.length) && q.length >= 4) {
            return (70 - rawDist * 10).coerceAtLeast(48)
        }

        return 0
    }

    private fun maxDistance(len: Int): Int = when {
        len >= 7 -> 2
        len >= 4 -> 1
        else -> 0
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    /**
     * Pure-Kotlin local alias resolver for spoken contact names ("momma" -> "Mumma").
     * Keeps zero READ_CONTACTS permission and works 100% offline.
     */
    class ContactAliasResolver(
        private val store: AliasStore? = null
    ) {
        private val aliases = LinkedHashMap<String, String>().apply {
            store?.loadAll()?.forEach { (k, v) ->
                val key = clean(k)
                if (key.isNotEmpty() && v.isNotBlank()) put(key, v.trim())
            }
        }

        @Synchronized
        fun resolve(spokenName: String): String {
            val cleaned = clean(spokenName)
            if (cleaned.isEmpty()) return spokenName.trim()
            aliases[cleaned]?.let { return it }
            // Phonetic alias lookup ("mamma" matches saved "momma" -> "Mumma").
            val phon = phoneticKey(cleaned)
            if (phon.isNotEmpty()) {
                aliases.entries.firstOrNull { phoneticKey(it.key) == phon }?.let { return it.value }
            }
            return spokenName.trim()
        }

        @Synchronized
        fun learn(spokenName: String, actualContact: String) {
            val key = clean(spokenName)
            val value = actualContact.trim()
            if (key.isEmpty() || value.isEmpty() || key == clean(value)) return
            aliases[key] = value
            store?.save(key, value)
        }

        @Synchronized
        fun forget(spokenName: String) {
            val key = clean(spokenName)
            if (key.isEmpty()) return
            aliases.remove(key)
            store?.remove(key)
        }

        @Synchronized
        fun listAll(): Map<String, String> = aliases.toSortedMap()

        private fun clean(s: String): String =
            s.trim().lowercase().replace(MULTI_SPACE, " ")
    }

    private val NON_ALNUM_SPACE = Regex("[^a-z0-9\\s]+")
    private val MULTI_SPACE = Regex("\\s+")
}
