package com.jarvis.core.storage

import java.io.File

data class KokoroResolvedFiles(
    val modelFile: File?,
    val voicesFile: File?,
    val tokensFile: File?,
    val espeakDataDir: File?,
    val lexiconFile: File?
) {
    val isReady: Boolean
        get() = modelFile != null &&
            voicesFile != null &&
            tokensFile != null &&
            (espeakDataDir != null || lexiconFile != null)

    fun missingItems(): List<String> {
        val missing = mutableListOf<String>()
        if (modelFile == null) missing.add("model.int8.onnx (or model.onnx)")
        if (voicesFile == null) missing.add("voices.bin")
        if (tokensFile == null) missing.add("tokens.txt")
        if (espeakDataDir == null && lexiconFile == null) {
            missing.add("espeak-ng-data/ (or lexicon.txt)")
        }
        return missing
    }
}

/**
 * Centralized app-private model storage layout (zero scoped-storage / external permissions needed).
 *
 * Layout under `<app filesDir>/models/`:
 * - `whistle.cact`, `mirage.cact`, `needle3.cact` (resident Cactus models)
 * - `kokoro/` (model.int8.onnx or model.onnx, voices.bin, tokens.txt, espeak-ng-data/ or lexicon*.txt)
 * - `fallback/` (qwen3.5-2b-int4.cact or gemma4-e2b-int4.cact)
 */
object ModelPaths {
    const val MODELS_SUBDIR = "models"
    const val KOKORO_SUBDIR = "kokoro"
    const val FALLBACK_SUBDIR = "fallback"
    const val DEFAULT_FALLBACK_FILENAME = "qwen3.5-2b-int4.cact"

    fun modelsDir(filesDir: File): File = File(filesDir, MODELS_SUBDIR)

    fun kokoroDir(filesDir: File): File = File(modelsDir(filesDir), KOKORO_SUBDIR)

    fun fallbackDir(filesDir: File): File = File(modelsDir(filesDir), FALLBACK_SUBDIR)

    fun defaultFallbackModelFile(filesDir: File): File =
        File(fallbackDir(filesDir), DEFAULT_FALLBACK_FILENAME)

    fun ensureDirectories(filesDir: File): File {
        val root = modelsDir(filesDir).apply { mkdirs() }
        kokoroDir(filesDir).mkdirs()
        fallbackDir(filesDir).mkdirs()
        return root
    }

    /**
     * Resolves Kokoro-82M files inside [kokoroDir], supporting both int8 and fp32 ONNX weights
     * as well as either `espeak-ng-data/` or a `lexicon*.txt` file (sherpa-onnx v2.0.4).
     */
    fun resolveKokoroFiles(kokoroDir: File): KokoroResolvedFiles {
        val model = listOf("model.int8.onnx", "model.onnx")
            .map { File(kokoroDir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }

        val voices = File(kokoroDir, "voices.bin")
            .takeIf { it.isFile && it.length() > 0L }

        val tokens = File(kokoroDir, "tokens.txt")
            .takeIf { it.isFile && it.length() > 0L }

        val espeakDir = File(kokoroDir, "espeak-ng-data")
            .takeIf { it.isDirectory && (it.list()?.isNotEmpty() == true) }

        val lexicon = listOf("lexicon-us-en.txt", "lexicon.txt")
            .map { File(kokoroDir, it) }
            .firstOrNull { it.isFile && it.length() > 0L }

        return KokoroResolvedFiles(
            modelFile = model,
            voicesFile = voices,
            tokensFile = tokens,
            espeakDataDir = espeakDir,
            lexiconFile = lexicon
        )
    }

    fun isFallbackCactName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        if (!lower.endsWith(".cact")) return false
        return lower.contains("qwen") || lower.contains("gemma") || lower.contains("fallback")
    }
}
