package com.jarvis.core

import com.jarvis.core.audio.KokoroTextSanitizer
import com.jarvis.core.storage.FolderModelImporter
import com.jarvis.core.storage.ModelPaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class KokoroDiagnosticsTest {
    @Test
    fun sanitizerCleansMarkdownSmartQuotesAndSymbols() {
        assertEquals(
            "Hey, it's Lili, ready!",
            KokoroTextSanitizer.clean("  **Hey** — it’s *Lili*, ready! 😊 ")
        )
    }

    @Test
    fun extractsEspeakNgDataRelativePathsCleanly() {
        assertEquals(
            "espeak-ng-data/phontab",
            FolderModelImporter.extractEspeakSubpath("kokoro-int8-en-v0_19/espeak-ng-data/phontab")
        )
        assertEquals(
            "espeak-ng-data/lang/gmw/en",
            FolderModelImporter.extractEspeakSubpath("Downloads/Lili/espeak-ng-data/lang/gmw/en")
        )
        assertNull(FolderModelImporter.extractEspeakSubpath("kokoro/model.int8.onnx"))
        assertNull(FolderModelImporter.extractEspeakSubpath("kokoro/espeak-ng-data"))
    }

    @Test
    fun kokoroResolvedFilesChecksPhontabIntegrity() {
        val tempDir = Files.createTempDirectory("lili_kokoro_diag").toFile()
        try {
            File(tempDir, "model.int8.onnx").writeBytes(byteArrayOf(1))
            File(tempDir, "voices.bin").writeBytes(byteArrayOf(1))
            File(tempDir, "tokens.txt").writeText("a 1\n")
            val espeak = File(tempDir, "espeak-ng-data").apply { mkdirs() }
            File(espeak, "dummy.txt").writeText("incomplete")

            val incomplete = ModelPaths.resolveKokoroFiles(tempDir)
            assertFalse(incomplete.hasPhontab)
            assertFalse(incomplete.isReady)

            File(espeak, "phontab").writeBytes(byteArrayOf(1, 2, 3))
            val complete = ModelPaths.resolveKokoroFiles(tempDir)
            assertTrue(complete.hasPhontab)
            assertTrue(complete.isReady)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
