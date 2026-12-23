package com.jarvis.core

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.agent.ContactNameMatcher
import com.jarvis.core.agent.DialectNormalizer
import com.jarvis.core.agent.PrefixedAliasStore
import com.jarvis.core.audio.VoiceprintStore
import com.jarvis.core.storage.SetupBackupManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupBackupManagerTest {
    private class FakeBackend : AliasKeyValueBackend {
        val data = LinkedHashMap<String, String>()
        override fun getAllEntries(): Map<String, String> = data.toMap()
        override fun putString(key: String, value: String) { data[key] = value }
        override fun removeKey(key: String) { data.remove(key) }
    }

    @Test
    fun roundTripsVoiceprintDialectAndContactAliases() {
        val srcBackend = FakeBackend()
        val srcVoice = VoiceprintStore(srcBackend)
        val srcDialect = DialectNormalizer(PrefixedAliasStore(srcBackend))
        val srcContacts = ContactNameMatcher.ContactAliasResolver(
            PrefixedAliasStore(srcBackend, prefix = "contact_alias::")
        )

        srcVoice.saveVoiceprint(floatArrayOf(0.6f, 0.8f, 0.0f), sampleCount = 3, modelName = "eres2net.onnx", autoEnable = true)
        srcVoice.setThreshold(0.55)
        srcDialect.learnAlias("torch jalao", "turn on flashlight")
        srcContacts.learn("momma", "Mumma")

        val json = SetupBackupManager.exportJson(srcVoice, srcDialect, srcContacts)
        assertTrue(json.contains("torch jalao"))
        assertTrue(json.contains("momma"))
        assertTrue(json.contains("eres2net.onnx"))

        val dstBackend = FakeBackend()
        val dstVoice = VoiceprintStore(dstBackend)
        val dstDialect = DialectNormalizer(PrefixedAliasStore(dstBackend))
        val dstContacts = ContactNameMatcher.ContactAliasResolver(
            PrefixedAliasStore(dstBackend, prefix = "contact_alias::")
        )

        val res = SetupBackupManager.importJson(json, dstVoice, dstDialect, dstContacts)
        assertTrue(res.ok)
        assertTrue(res.message.contains("voiceprint ✓"))
        assertEquals("turn on flashlight", dstDialect.normalize("torch jalao").normalized)
        assertEquals("Mumma", dstContacts.resolve("momma"))

        val restoredVp = dstVoice.load()
        assertNotNull(restoredVp.embedding)
        assertEquals(3, restoredVp.sampleCount)
        assertEquals("eres2net.onnx", restoredVp.modelName)
        assertEquals(0.55, restoredVp.threshold, 0.001)
        assertTrue(restoredVp.enabled)
    }

    @Test
    fun rejectsMalformedJsonGracefully() {
        val backend = FakeBackend()
        val res = SetupBackupManager.importJson(
            "not json",
            VoiceprintStore(backend),
            DialectNormalizer(),
            ContactNameMatcher.ContactAliasResolver()
        )
        assertFalse(res.ok)
    }
}
