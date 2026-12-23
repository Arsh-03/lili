package com.jarvis.core

import com.jarvis.core.agent.AliasStore
import com.jarvis.core.agent.ContactNameMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactNameMatcherTest {
    private class InMemoryAliasStore : AliasStore {
        val data = LinkedHashMap<String, String>()
        override fun loadAll(): Map<String, String> = data.toMap()
        override fun save(spokenPhrase: String, canonicalCommand: String) {
            data[spokenPhrase] = canonicalCommand
        }
        override fun remove(spokenPhrase: String) {
            data.remove(spokenPhrase)
        }
    }

    @Test
    fun matchesIndianEnglishPhoneticAndFuzzyVariants() {
        assertEquals(100, ContactNameMatcher.score("mumma", "Mumma"))
        assertTrue(ContactNameMatcher.score("momma", "Mumma") >= 80)
        assertTrue(ContactNameMatcher.score("mamma", "Mumma") >= 80)
        assertTrue(ContactNameMatcher.score("mars coli", "Mars Koli") >= 80)
        assertTrue(ContactNameMatcher.score("rohith", "Rohit") >= 80)
        assertTrue(ContactNameMatcher.score("craz", "Craze") >= 60)
        assertTrue(ContactNameMatcher.score("momma", "Mumma Jio") >= 60)

        assertEquals(0, ContactNameMatcher.score("rahul", "pizza"))
        assertEquals(0, ContactNameMatcher.score("momma", "Settings"))
        assertEquals(0, ContactNameMatcher.score("", "Mumma"))
    }

    @Test
    fun aliasResolverPersistsAndMatchesPhonetically() {
        val store = InMemoryAliasStore()
        val resolver = ContactNameMatcher.ContactAliasResolver(store)

        resolver.learn("momma", "Mumma")
        assertEquals("Mumma", resolver.resolve("momma"))
        assertEquals("Mumma", resolver.resolve("mamma"))
        assertEquals("Rahul", resolver.resolve("Rahul"))

        val reloaded = ContactNameMatcher.ContactAliasResolver(store)
        assertEquals("Mumma", reloaded.resolve("momma"))

        reloaded.forget("momma")
        assertEquals("momma", reloaded.resolve("momma"))
    }
}
