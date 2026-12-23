package com.jarvis.core

import com.jarvis.core.agent.AliasStore
import com.jarvis.core.agent.DialectNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialectNormalizerTest {
    @Test
    fun normalizesBuiltInBelgaumHindiPhrases() {
        val normalizer = DialectNormalizer()

        val cam = normalizer.normalize("camera chalu kar")
        assertTrue(cam.wasModified)
        assertEquals("open camera", cam.normalized)
        assertEquals("BUILTIN_PHRASE", cam.source)

        val settings = normalizer.normalize("settings kholo!")
        assertEquals("open settings", settings.normalized)

        val scroll = normalizer.normalize("niche jao")
        assertEquals("scroll down", scroll.normalized)
    }

    @Test
    fun rewritesMixedDialectTokens() {
        val normalizer = DialectNormalizer()
        val result = normalizer.normalize("whatsapp kholo")
        assertTrue(result.wasModified)
        assertEquals("whatsapp open", result.normalized)
        assertEquals("TOKEN_REWRITE", result.source)
    }

    @Test
    fun learnsAndPersistsCustomAliasesWithHighestPriority() {
        val backing = mutableMapOf<String, String>()
        val fakeStore = object : AliasStore {
            override fun loadAll(): Map<String, String> = backing.toMap()
            override fun save(spokenPhrase: String, canonicalCommand: String) {
                backing[spokenPhrase] = canonicalCommand
            }
            override fun remove(spokenPhrase: String) {
                backing.remove(spokenPhrase)
            }
        }

        val normalizer = DialectNormalizer(fakeStore)
        normalizer.learnAlias("jara torch mar", "turn on flashlight")

        val result = normalizer.normalize("Jara torch mar!")
        assertEquals("turn on flashlight", result.normalized)
        assertEquals("LEARNED", result.source)
        assertEquals(1, backing.size)

        normalizer.forgetAlias("jara torch mar")
        assertEquals(0, normalizer.learnedAliasCount())
    }

    @Test
    fun handlesDialectAffirmativeAndNegativeConfirmations() {
        assertTrue(DialectNormalizer.isAffirmative("haan kar do"))
        assertTrue(DialectNormalizer.isAffirmative("howdu"))
        assertTrue(DialectNormalizer.isAffirmative("thik hai"))
        assertTrue(DialectNormalizer.isAffirmative("yes please"))

        assertTrue(DialectNormalizer.isNegative("nahi"))
        assertTrue(DialectNormalizer.isNegative("nako"))
        assertTrue(DialectNormalizer.isNegative("illa"))
        assertTrue(DialectNormalizer.isNegative("beda"))
        assertTrue(DialectNormalizer.isNegative("no thanks"))

        assertFalse(DialectNormalizer.isAffirmative("open settings"))
        assertFalse(DialectNormalizer.isNegative("open settings"))
    }

    @Test
    fun passesCleanEnglishThroughUnchanged() {
        val normalizer = DialectNormalizer()
        val result = normalizer.normalize("open calendar")
        assertFalse(result.wasModified)
        assertEquals("open calendar", result.normalized)
        assertEquals("PASSTHROUGH", result.source)
    }

    @Test
    fun normalizesDevanagariHindiCommandsAndConfirmations() {
        val normalizer = DialectNormalizer()
        assertEquals("turn on flashlight", normalizer.normalize("टॉर्च ऑन कर").normalized)
        assertEquals("open camera", normalizer.normalize("कैमरा खोलो!").normalized)
        assertTrue(DialectNormalizer.isAffirmative("हां"))
        assertTrue(DialectNormalizer.isNegative("नहीं"))
    }
}
