package com.jarvis.core.storage

import com.jarvis.core.agent.AliasKeyValueBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryKvBackend : AliasKeyValueBackend {
    private val map = linkedMapOf<String, String>()
    override fun getAllEntries(): Map<String, String> = map.toMap()
    override fun putString(key: String, value: String) { map[key] = value }
    override fun removeKey(key: String) { map.remove(key) }
}

class AssistantSettingsTest {
    @Test
    fun defaultsAndClampingWork() {
        val backend = InMemoryKvBackend()
        val store = AssistantSettingsStore(backend)
        assertEquals(0, store.current().kokoroSpeakerId)
        assertEquals(1.0f, store.current().kokoroSpeed, 0.001f)
        assertEquals(PersonaPreset.CONCISE, store.current().personaPreset)

        store.setKokoroSpeakerId(999)
        assertEquals(AssistantSettings.MAX_SPEAKER_ID, store.current().kokoroSpeakerId)
        store.setKokoroSpeakerId(-5)
        assertEquals(AssistantSettings.MIN_SPEAKER_ID, store.current().kokoroSpeakerId)

        store.setKokoroSpeed(2.5f)
        assertEquals(AssistantSettings.MAX_SPEED, store.current().kokoroSpeed, 0.001f)
        store.setKokoroSpeed(0.2f)
        assertEquals(AssistantSettings.MIN_SPEED, store.current().kokoroSpeed, 0.001f)
    }

    @Test
    fun personaCustomOverrideAndPersistenceRoundTrip() {
        val backend = InMemoryKvBackend()
        val store = AssistantSettingsStore(backend)
        store.setKokoroSpeakerId(11)
        store.setKokoroSpeed(1.1f)
        store.setPersonaPreset(PersonaPreset.HINGLISH_CASUAL)
        store.setBubblePosition(42, 320)
        store.setPocketLazyMode(true)

        val reloaded = AssistantSettingsStore(backend)
        assertEquals(11, reloaded.current().kokoroSpeakerId)
        assertEquals(1.1f, reloaded.current().kokoroSpeed, 0.001f)
        assertEquals(PersonaPreset.HINGLISH_CASUAL, reloaded.current().personaPreset)
        assertTrue(reloaded.effectivePersonaPrompt().contains("Hinglish"))
        assertEquals(42, reloaded.current().bubbleX)
        assertEquals(320, reloaded.current().bubbleY)
        assertTrue(reloaded.current().pocketLazyMode)

        reloaded.setCustomPersonaPrompt("Speak like a calm butler.")
        assertEquals("Speak like a calm butler.", reloaded.effectivePersonaPrompt())
        reloaded.setCustomPersonaPrompt("")
        assertTrue(reloaded.effectivePersonaPrompt().contains("Hinglish"))
    }
}
