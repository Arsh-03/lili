package com.jarvis.core

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.PrefixedAliasStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialectPersistenceTest {
    private class InMemoryBackend : AliasKeyValueBackend {
        val data = linkedMapOf<String, String>("unrelated_key" to "keep_me")
        override fun getAllEntries(): Map<String, String> = data.toMap()
        override fun putString(key: String, value: String) {
            data[key] = value
        }
        override fun removeKey(key: String) {
            data.remove(key)
        }
    }

    @Test
    fun persistsLearnedAliasesAcrossRestartAndIgnoresUnrelatedPrefs() {
        val backend = InMemoryBackend()
        val store1 = PrefixedAliasStore(backend)
        val firstRun = DialectNormalizer(store1)

        firstRun.learnAlias("Ghar ki light chalu!", "turn on flashlight")
        firstRun.learnAlias("camera kholo", "open camera app") // overrides built-in

        // Simulate fresh app process restart backed by same encrypted store.
        val store2 = PrefixedAliasStore(backend)
        val restarted = DialectNormalizer(store2)

        assertEquals(2, restarted.learnedAliasCount())
        val r1 = restarted.normalize("ghar ki light chalu")
        assertEquals("turn on flashlight", r1.normalized)
        assertEquals("LEARNED", r1.source)

        val r2 = restarted.normalize("camera kholo")
        assertEquals("open camera app", r2.normalized)
        assertEquals("LEARNED", r2.source)

        restarted.forgetAlias("ghar ki light chalu")
        assertEquals(1, restarted.learnedAliasCount())
        assertEquals("keep_me", backend.data["unrelated_key"])
        assertFalse(restarted.listAliases().containsKey("ghar ki light chalu"))
        assertTrue(restarted.listAliases().containsKey("camera kholo"))
    }
}
