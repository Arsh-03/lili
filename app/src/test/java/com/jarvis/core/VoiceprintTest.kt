package com.jarvis.core

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.audio.VoiceprintMath
import com.jarvis.core.audio.VoiceprintStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceprintTest {
    private class FakeBackend : AliasKeyValueBackend {
        val data = LinkedHashMap<String, String>()
        override fun getAllEntries(): Map<String, String> = data.toMap()
        override fun putString(key: String, value: String) {
            data[key] = value
        }
        override fun removeKey(key: String) {
            data.remove(key)
        }
    }

    @Test
    fun cosineSimilarityAndAverageMatchOwnerAndRejectStranger() {
        val owner1 = floatArrayOf(1.0f, 0.0f, 0.2f, 0.1f)
        val owner2 = floatArrayOf(0.95f, 0.05f, 0.22f, 0.08f)
        val owner3 = floatArrayOf(1.02f, -0.02f, 0.18f, 0.12f)
        val centroid = VoiceprintMath.averageEmbeddings(listOf(owner1, owner2, owner3))
        assertNotNull(centroid)

        val ownerProbe = floatArrayOf(0.98f, 0.02f, 0.19f, 0.11f)
        val strangerProbe = floatArrayOf(0.05f, 1.0f, -0.4f, 0.2f)

        val ownerScore = VoiceprintMath.cosineSimilarity(ownerProbe, centroid!!)
        val strangerScore = VoiceprintMath.cosineSimilarity(strangerProbe, centroid)
        assertTrue("Owner score should be high, got $ownerScore", ownerScore > 0.95)
        assertTrue("Stranger score should be low, got $strangerScore", strangerScore < 0.30)
        assertTrue(VoiceprintMath.isMatch(ownerScore, 0.60))
        assertFalse(VoiceprintMath.isMatch(strangerScore, 0.60))
        assertEquals(0.0, VoiceprintMath.cosineSimilarity(floatArrayOf(1f, 2f), floatArrayOf(1f)), 1e-6)
    }

    @Test
    fun storePersistsVoiceprintThresholdToggleAndClear() {
        val store = VoiceprintStore(FakeBackend())
        val initial = store.load()
        assertFalse(initial.isEnrolled)
        assertFalse(initial.enabled)
        assertEquals(0.60, initial.threshold, 1e-6)

        val saved = store.saveVoiceprint(
            embedding = floatArrayOf(3f, 4f, 0f),
            sampleCount = 3,
            modelName = "wespeaker_en_voxceleb_resnet34_LM.onnx",
            autoEnable = true
        )
        assertTrue(saved.isEnrolled)
        assertTrue(saved.enabled)
        assertEquals(3, saved.sampleCount)
        assertEquals("wespeaker_en_voxceleb_resnet34_LM.onnx", saved.modelName)
        assertEquals(1.0, VoiceprintMath.cosineSimilarity(saved.embedding!!, floatArrayOf(3f, 4f, 0f)), 1e-4)

        val adjusted = store.setThreshold(0.75)
        assertEquals(0.75, adjusted.threshold, 1e-6)

        val clampedLow = store.setThreshold(0.10)
        assertEquals(0.40, clampedLow.threshold, 1e-6)

        val disabled = store.setEnabled(false)
        assertFalse(disabled.enabled)
        assertTrue(disabled.isEnrolled)

        val cleared = store.clear()
        assertFalse(cleared.isEnrolled)
        assertFalse(cleared.enabled)
        assertNull(cleared.embedding)
    }
}
