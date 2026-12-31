package com.jarvis.core

import com.jarvis.core.storage.ModelImporter
import com.jarvis.core.storage.ModelPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModelStorageTest {
    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("lili_storage_test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun resolvesKokoroFilesWithEspeakOrLexiconAndReportsMissing() = withTempDir { filesDir ->
        val kokoroDir = ModelPaths.kokoroDir(filesDir).apply { mkdirs() }
        val initial = ModelPaths.resolveKokoroFiles(kokoroDir)
        assertFalse(initial.isReady)
        assertEquals(4, initial.missingItems().size)

        File(kokoroDir, "model.int8.onnx").writeBytes(byteArrayOf(1, 2, 3))
        File(kokoroDir, "voices.bin").writeBytes(byteArrayOf(4, 5))
        File(kokoroDir, "tokens.txt").writeText("a 1")
        File(kokoroDir, "lexicon-us-en.txt").writeText("hello h ə l oʊ")

        val readyWithLexicon = ModelPaths.resolveKokoroFiles(kokoroDir)
        assertTrue(readyWithLexicon.isReady)
        assertTrue(readyWithLexicon.missingItems().isEmpty())

        File(kokoroDir, "lexicon-us-en.txt").delete()
        val espeak = File(kokoroDir, "espeak-ng-data").apply { mkdirs() }
        File(espeak, "en_dict").writeBytes(byteArrayOf(9))
        assertFalse(ModelPaths.resolveKokoroFiles(kokoroDir).isReady)
        File(espeak, "phontab").writeBytes(byteArrayOf(1, 2))
        assertTrue(ModelPaths.resolveKokoroFiles(kokoroDir).isReady)
    }

    @Test
    fun routesCactFallbackAndKokoroFilesIntoAppPrivateSubdirs() = withTempDir { filesDir ->
        val res1 = ModelImporter.importFromStream(
            filesDir, "whistle.cact", ByteArrayInputStream(byteArrayOf(1, 2))
        )
        assertTrue(res1.ok)
        assertTrue(File(ModelPaths.modelsDir(filesDir), "whistle.cact").isFile)

        val res2 = ModelImporter.importFromStream(
            filesDir, "qwen3.5-2b-int4.cact", ByteArrayInputStream(byteArrayOf(3, 4))
        )
        assertTrue(res2.ok)
        assertTrue(File(ModelPaths.fallbackDir(filesDir), "qwen3.5-2b-int4.cact").isFile)

        val res3 = ModelImporter.importFromStream(
            filesDir, "voices.bin", ByteArrayInputStream(byteArrayOf(5, 6))
        )
        assertTrue(res3.ok)
        assertTrue(File(ModelPaths.kokoroDir(filesDir), "voices.bin").isFile)

        val resVad = ModelImporter.importFromStream(
            filesDir, "silero_vad.onnx", ByteArrayInputStream(byteArrayOf(8, 9))
        )
        assertTrue(resVad.ok)
        assertTrue(resVad.message.contains("vad/"))
        assertEquals("silero_vad.onnx", ModelPaths.resolveVadModelFile(ModelPaths.vadDir(filesDir))?.name)

        val resSpeaker = ModelImporter.importFromStream(
            filesDir, "wespeaker_en_voxceleb_resnet34_LM.onnx", ByteArrayInputStream(byteArrayOf(10, 11))
        )
        assertTrue(resSpeaker.ok)
        assertTrue(resSpeaker.message.contains("speaker/"))
        assertEquals(
            "wespeaker_en_voxceleb_resnet34_LM.onnx",
            ModelPaths.resolveSpeakerModelFile(ModelPaths.speakerDir(filesDir))?.name
        )

        val skipped = ModelImporter.importFromStream(
            filesDir, "notes.pdf", ByteArrayInputStream(byteArrayOf(7))
        )
        assertFalse(skipped.ok)
    }

    @Test
    fun extractsWrappedKokoroZipAndRejectsZipSlip() = withTempDir { filesDir ->
        val goodZip = buildZip(
            mapOf(
                "kokoro-int8-en-v0_19/model.int8.onnx" to byteArrayOf(1),
                "kokoro-int8-en-v0_19/voices.bin" to byteArrayOf(2),
                "kokoro-int8-en-v0_19/tokens.txt" to byteArrayOf(3),
                "kokoro-int8-en-v0_19/espeak-ng-data/phontab" to byteArrayOf(4)
            )
        )
        val ok = ModelImporter.importFromStream(
            filesDir, "kokoro-int8-en-v0_19.zip", ByteArrayInputStream(goodZip)
        )
        assertTrue(ok.ok)
        assertTrue(ok.message.contains("READY"))
        assertTrue(ModelPaths.resolveKokoroFiles(ModelPaths.kokoroDir(filesDir)).isReady)

        val badZip = buildZip(mapOf("../evil.txt" to byteArrayOf(9)))
        val rejected = ModelImporter.importFromStream(
            filesDir, "bad.zip", ByteArrayInputStream(badZip)
        )
        assertFalse(rejected.ok)
        assertFalse(File(ModelPaths.modelsDir(filesDir), "evil.txt").exists())
    }

    @Test
    fun extractsWhisperZipAutoRoutingAndRejectsDoublePackedTar() = withTempDir { filesDir ->
        val whisperZip = buildZip(
            mapOf(
                "sherpa-onnx-whisper-base/base-encoder.int8.onnx" to byteArrayOf(1, 2),
                "sherpa-onnx-whisper-base/base-decoder.int8.onnx" to byteArrayOf(3, 4),
                "sherpa-onnx-whisper-base/base-encoder.onnx" to byteArrayOf(5, 6),
                "sherpa-onnx-whisper-base/base-tokens.txt" to byteArrayOf(7, 8)
            )
        )
        val ok = ModelImporter.importFromStream(
            filesDir, "whisper-base.zip", ByteArrayInputStream(whisperZip)
        )
        assertTrue(ok.ok)
        assertTrue(ok.message.contains("Whisper"))
        val resolved = ModelPaths.resolveWhisperFiles(ModelPaths.whisperDir(filesDir))
        assertTrue(resolved.isReady)
        assertEquals("base-encoder.int8.onnx", resolved.encoderFile?.name)
        assertEquals("base", resolved.modelLabel)

        val doublePacked = buildZip(mapOf("kokoro-int8-en-v0_19.tar" to byteArrayOf(1, 2, 3)))
        val warned = ModelImporter.importFromStream(
            filesDir, "kokoro-int8-en-v0_19.zip", ByteArrayInputStream(doublePacked)
        )
        assertFalse(warned.ok)
        assertTrue(warned.message.contains("unextracted archive"))
    }

    @Test
    fun keepsBaseAndSmallWhisperTiersSideBySide() = withTempDir { filesDir ->
        val baseZip = buildZip(
            mapOf(
                "sherpa-onnx-whisper-base/base-encoder.int8.onnx" to byteArrayOf(1, 2),
                "sherpa-onnx-whisper-base/base-decoder.int8.onnx" to byteArrayOf(3, 4),
                "sherpa-onnx-whisper-base/base-tokens.txt" to byteArrayOf(5)
            )
        )
        val smallZip = buildZip(
            mapOf(
                "sherpa-onnx-whisper-small/small-encoder.int8.onnx" to byteArrayOf(6, 7),
                "sherpa-onnx-whisper-small/small-decoder.int8.onnx" to byteArrayOf(8, 9),
                "sherpa-onnx-whisper-small/small-tokens.txt" to byteArrayOf(10)
            )
        )
        assertTrue(ModelImporter.importFromStream(filesDir, "whisper-base.zip", ByteArrayInputStream(baseZip)).ok)
        assertTrue(ModelImporter.importFromStream(filesDir, "whisper-small.zip", ByteArrayInputStream(smallZip)).ok)

        val tiers = ModelPaths.resolveAvailableWhisperTiers(ModelPaths.whisperDir(filesDir))
        assertTrue(tiers.containsKey("base"))
        assertTrue(tiers.containsKey("small"))
        assertEquals("base", tiers["base"]?.modelLabel)
        assertEquals("small", tiers["small"]?.modelLabel)
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
