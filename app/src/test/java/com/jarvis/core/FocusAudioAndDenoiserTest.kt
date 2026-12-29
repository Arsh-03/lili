package com.jarvis.core

import com.jarvis.core.agent.AliasKeyValueBackend
import com.jarvis.core.audio.DenoiserAudioMath
import com.jarvis.core.audio.FocusTailTrimmer
import com.jarvis.core.storage.AssistantSettingsStore
import com.jarvis.core.storage.MediaFocusMode
import com.jarvis.core.storage.ModelImporter
import com.jarvis.core.storage.ModelPaths
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files

class FocusAudioAndDenoiserTest {
    private class InMemoryBackend : AliasKeyValueBackend {
        val map = mutableMapOf<String, String>()
        override fun getAllEntries(): Map<String, String> = map.toMap()
        override fun putString(key: String, value: String) { map[key] = value }
        override fun removeKey(key: String) { map.remove(key) }
    }

    @Test
    fun tailTrimmer_computesExpectedSamplesPerMode() {
        assertEquals(1920, FocusTailTrimmer.tailTrimSamples(16_000, MediaFocusMode.PAUSE))
        assertEquals(1920, FocusTailTrimmer.tailTrimSamples(16_000, MediaFocusMode.DUCK))
        assertEquals(0, FocusTailTrimmer.tailTrimSamples(16_000, MediaFocusMode.OFF))
        assertEquals(0, FocusTailTrimmer.tailTrimSamples(0, MediaFocusMode.PAUSE))
        assertEquals(1600, FocusTailTrimmer.tailTrimSamples(16_000, MediaFocusMode.PAUSE, trimMs = 100))
    }

    @Test
    fun mediaFocusMode_fromNameDefaultsToPause() {
        assertEquals(MediaFocusMode.PAUSE, MediaFocusMode.fromName(null))
        assertEquals(MediaFocusMode.PAUSE, MediaFocusMode.fromName("unknown"))
        assertEquals(MediaFocusMode.DUCK, MediaFocusMode.fromName("duck"))
        assertEquals(MediaFocusMode.OFF, MediaFocusMode.fromName("OFF"))
    }

    @Test
    fun assistantSettings_persistsMediaFocusAndDenoiser() {
        val backend = InMemoryBackend()
        val store = AssistantSettingsStore(backend)
        assertEquals(MediaFocusMode.PAUSE, store.current().mediaFocusMode)
        assertTrue(store.current().denoiserEnabled)

        store.setMediaFocusMode(MediaFocusMode.DUCK)
        store.setDenoiserEnabled(false)

        val reloaded = AssistantSettingsStore(backend)
        assertEquals(MediaFocusMode.DUCK, reloaded.current().mediaFocusMode)
        assertFalse(reloaded.current().denoiserEnabled)
    }

    @Test
    fun denoiserAudioMath_roundTripsPcm16AndClamps() {
        val src = shortArrayOf(0, 16384, -16384, 32767, -32768)
        val floats = DenoiserAudioMath.pcm16ToFloat(src)
        assertEquals(0.0f, floats[0], 1e-4f)
        assertEquals(0.5f, floats[1], 1e-4f)
        assertEquals(-0.5f, floats[2], 1e-4f)

        val back = DenoiserAudioMath.floatToPcm16(floats)
        assertEquals(0.toShort(), back[0])
        assertTrue(kotlin.math.abs(back[1] - src[1]) <= 1)
        assertTrue(kotlin.math.abs(back[2] - src[2]) <= 1)

        val clamped = DenoiserAudioMath.floatToPcm16(floatArrayOf(2.5f, -3.0f))
        assertArrayEquals(shortArrayOf(32767, -32767), clamped)
    }

    @Test
    fun modelPaths_classifiesAndResolvesDenoiserFiles() {
        assertTrue(ModelPaths.isDenoiserFileName("gtcrn_simple.onnx"))
        assertTrue(ModelPaths.isDenoiserFileName("speech-denoiser-v1.onnx"))
        assertTrue(ModelPaths.isDenoiserFileName("dpdfnet_16k.onnx"))
        assertFalse(ModelPaths.isDenoiserFileName("silero_vad.onnx"))
        assertFalse(ModelPaths.isDenoiserFileName("wespeaker_en_voxceleb_resnet34_LM.onnx"))
        assertFalse(ModelPaths.isDenoiserFileName("model.int8.onnx"))
        assertFalse(ModelPaths.isDenoiserFileName("gtcrn_simple.txt"))

        val tempDir = Files.createTempDirectory("lili_denoiser_test").toFile()
        try {
            val denoiserDir = ModelPaths.denoiserDir(tempDir)
            assertNull(ModelPaths.resolveDenoiserModelFile(denoiserDir))

            val res = ModelImporter.importFromStream(
                tempDir,
                "gtcrn_simple.onnx",
                ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
            )
            assertTrue(res.ok)
            assertTrue(res.message.contains("denoiser/"))
            val resolved = ModelPaths.resolveDenoiserModelFile(denoiserDir)
            assertNotNull(resolved)
            assertEquals("gtcrn_simple.onnx", resolved?.name)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
