package com.jarvis.core.agent

import java.util.concurrent.ConcurrentHashMap

/**
 * Pluggable persistence hook for user-learned dialect aliases
 * (keeps DialectNormalizer 100% pure-Kotlin and JVM unit-testable).
 */
interface AliasStore {
    fun loadAll(): Map<String, String>
    fun save(spokenPhrase: String, canonicalCommand: String)
    fun remove(spokenPhrase: String)
}

data class NormalizationResult(
    val original: String,
    val normalized: String,
    val wasModified: Boolean,
    val source: String // "LEARNED", "BUILTIN_PHRASE", "TOKEN_REWRITE", "PASSTHROUGH"
)

/**
 * Zero-RAM (<5 ms) local normalizer for informal Belgaum Hindi / Dakhni
 * code-mixed with Marathi, Kannada, and English.
 *
 * Keeps Needle 3 (~29 MB) accurate without keeping a large multilingual model resident 24/7.
 * Supports an offline learning loop: aliases resolved by FallbackLlmManager can be cached
 * locally via [learnAlias] so future commands resolve immediately on the resident tier.
 */
class DialectNormalizer(
    private val store: AliasStore? = null
) {
    private val learnedAliases = ConcurrentHashMap<String, String>().apply {
        store?.loadAll()?.forEach { (k, v) ->
            val key = cleanKey(k)
            val value = v.trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                put(key, value)
            }
        }
    }

    fun normalize(rawTranscript: String): NormalizationResult {
        val trimmed = rawTranscript.trim()
        if (trimmed.isEmpty()) {
            return NormalizationResult(trimmed, trimmed, false, "PASSTHROUGH")
        }

        val key = cleanKey(trimmed)

        // 1. User-learned exact alias takes highest priority.
        learnedAliases[key]?.let { mapped ->
            return NormalizationResult(trimmed, mapped, true, "LEARNED")
        }

        // 2. Built-in exact phrase match.
        BUILTIN_PHRASES[key]?.let { mapped ->
            return NormalizationResult(trimmed, mapped, true, "BUILTIN_PHRASE")
        }

        // 3. Lightweight phrase/token rewrite (preserves app/entity names in the utterance).
        var rewritten = " $key "
        var modified = false
        for ((pattern, replacement) in REWRITE_RULES) {
            val target = " $pattern "
            if (rewritten.contains(target)) {
                rewritten = rewritten.replace(target, " $replacement ")
                modified = true
            }
        }

        val finalText = rewritten.trim().replace(MULTI_SPACE, " ")
        return if (modified && finalText != key) {
            NormalizationResult(trimmed, finalText, true, "TOKEN_REWRITE")
        } else {
            NormalizationResult(trimmed, trimmed, false, "PASSTHROUGH")
        }
    }

    /**
     * Offline learning hook: saves a spoken slang phrase -> canonical English command locally.
     */
    fun learnAlias(spokenPhrase: String, canonicalCommand: String) {
        val key = cleanKey(spokenPhrase)
        val value = canonicalCommand.trim()
        if (key.isEmpty() || value.isEmpty()) return
        learnedAliases[key] = value
        store?.save(key, value)
    }

    fun forgetAlias(spokenPhrase: String) {
        val key = cleanKey(spokenPhrase)
        if (key.isEmpty()) return
        learnedAliases.remove(key)
        store?.remove(key)
    }

    fun learnedAliasCount(): Int = learnedAliases.size

    fun listAliases(): Map<String, String> = learnedAliases.toSortedMap()

    companion object {
        private val MULTI_SPACE = Regex("\\s+")
        private val EDGE_PUNCT = Regex("^[^\\p{L}\\p{M}\\p{N}]+|[^\\p{L}\\p{M}\\p{N}]+$")

        private val AFFIRMATIVE_WORDS = setOf(
            // English
            "yes", "yeah", "yep", "sure", "ok", "okay", "confirm", "do it",
            // Hindi / Dakhni / Belgaum Hindi (Roman + Devanagari)
            "haan", "ha", "han", "ji", "thik hai", "theek hai", "kar do", "kardo",
            "chalega", "sahi hai", "bilkul", "हां", "हाँ", "जी", "ठीक है", "कर दो",
            // Marathi / Kannada border words
            "ho", "hoy", "howdu", "haudu", "sari"
        )

        private val NEGATIVE_WORDS = setOf(
            // English
            "no", "nope", "cancel", "stop", "don't", "dont",
            // Hindi / Dakhni / Belgaum Hindi (Roman + Devanagari)
            "nahi", "na", "mat kar", "mat", "rehne do", "band kar", "chhod do",
            "नहीं", "ना", "मत कर", "बंद कर", "रुक",
            // Marathi / Kannada border words
            "nako", "illa", "beda", "byada"
        )

        private val BUILTIN_PHRASES = mapOf(
            // Devanagari Hindi phrases (for multilingual Whisper output)
            "टॉर्च ऑन कर" to "turn on flashlight",
            "टॉर्च चालू कर" to "turn on flashlight",
            "टॉर्च ऑन" to "turn on flashlight",
            "टॉर्च बंद कर" to "turn off flashlight",
            "टॉर्च ऑफ कर" to "turn off flashlight",
            "फ्लैशलाइट ऑन कर" to "turn on flashlight",
            "फ्लैशलाइट बंद कर" to "turn off flashlight",
            "कैमरा खोलो" to "open camera",
            "सेटिंग्स खोलो" to "open settings",
            "सेटिंग खोलो" to "open settings",
            "वाईफाई ऑन कर" to "turn on wifi",
            "वाईफाई बंद कर" to "turn off wifi",
            "ब्लूटूथ ऑन कर" to "turn on bluetooth",
            "ब्लूटूथ बंद कर" to "turn off bluetooth",
            "नीचे जाओ" to "scroll down",
            "ऊपर जाओ" to "scroll up",
            "क्या दिख रहा है" to "inspect camera describe what is visible",
            "ये क्या है" to "inspect camera identify this object",
            // System & UI actions
            "camera kholo" to "open camera",
            "camera chalu kar" to "open camera",
            "camera on kar" to "open camera",
            "camera band kar" to "close camera",
            "settings kholo" to "open settings",
            "setting kholo" to "open settings",
            "settings on kar" to "open settings",
            "torch on" to "turn on flashlight",
            "torch off" to "turn off flashlight",
            "torch on kar" to "turn on flashlight",
            "torch on krr" to "turn on flashlight",
            "torch on kr" to "turn on flashlight",
            "torch on karo" to "turn on flashlight",
            "torch on kro" to "turn on flashlight",
            "torch chalu kar" to "turn on flashlight",
            "torch chalu" to "turn on flashlight",
            "flashlight on" to "turn on flashlight",
            "flashlight off" to "turn off flashlight",
            "flashlight on kar" to "turn on flashlight",
            "torch band kar" to "turn off flashlight",
            "torch band" to "turn off flashlight",
            "torch off kar" to "turn off flashlight",
            "torch off krr" to "turn off flashlight",
            "flashlight band kar" to "turn off flashlight",
            "wifi on kar" to "turn on wifi",
            "wifi chalu kar" to "turn on wifi",
            "wifi band kar" to "turn off wifi",
            "bluetooth on kar" to "turn on bluetooth",
            "bluetooth chalu kar" to "turn on bluetooth",
            "bluetooth band kar" to "turn off bluetooth",
            "awaaz kam kar" to "lower volume",
            "volume kam kar" to "lower volume",
            "awaaz badha" to "increase volume",
            "volume badha" to "increase volume",
            "niche jao" to "scroll down",
            "neeche jao" to "scroll down",
            "niche scroll kar" to "scroll down",
            "upar jao" to "scroll up",
            "upar scroll kar" to "scroll up",
            "peeche jao" to "go back",
            "wapas jao" to "go back",
            // Vision / Mirage prompts
            "kya dikh raha hai" to "inspect camera describe what is visible",
            "ye kya hai" to "inspect camera identify this object",
            "samne kya hai" to "inspect camera describe what is in front",
            "nod yenu ide" to "inspect camera describe what is visible"
        )

        // Ordered longest-first so multi-word phrases rewrite cleanly.
        private val REWRITE_RULES = listOf(
            "chalu kar do" to "turn on",
            "band kar do" to "turn off",
            "khol do" to "open",
            "chalu kar" to "open",
            "chalu krr" to "open",
            "chalu kr" to "open",
            "on kar do" to "turn on",
            "on karo" to "turn on",
            "on kro" to "turn on",
            "on krr" to "turn on",
            "on kr" to "turn on",
            "on kar" to "turn on",
            "off karo" to "turn off",
            "off kro" to "turn off",
            "off krr" to "turn off",
            "off kr" to "turn off",
            "off kar" to "turn off",
            "band kar" to "turn off",
            "band krr" to "turn off",
            "band kr" to "turn off",
            "torch" to "flashlight",
            "kholo" to "open",
            "khol" to "open",
            "niche scroll" to "scroll down",
            "upar scroll" to "scroll up",
            "dekho" to "inspect camera",
            "daba do" to "click",
            "dabao" to "click",
            "tap kar" to "click"
        )

        fun isAffirmative(transcript: String): Boolean {
            val cleaned = cleanKey(transcript)
            if (cleaned.isEmpty()) return false
            if (cleaned in AFFIRMATIVE_WORDS) return true
            return AFFIRMATIVE_WORDS.any { word ->
                cleaned.startsWith("$word ")
            }
        }

        fun isNegative(transcript: String): Boolean {
            val cleaned = cleanKey(transcript)
            if (cleaned.isEmpty()) return false
            if (cleaned in NEGATIVE_WORDS) return true
            return NEGATIVE_WORDS.any { word ->
                cleaned.startsWith("$word ")
            }
        }

        private fun cleanKey(input: String): String {
            return input
                .trim()
                .lowercase()
                .replace(MULTI_SPACE, " ")
                .replace(EDGE_PUNCT, "")
                .trim()
        }
    }
}
