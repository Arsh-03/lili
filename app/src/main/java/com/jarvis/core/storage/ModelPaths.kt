package com.jarvis.core.storage

import java.io.File

data class KokoroResolvedFiles(
    val modelFile: File?,
    val voicesFile: File?,
    val tokensFile: File?,
    val espeakDataDir: File?,
    val lexiconFile: File?
) {
    val hasPhontab: Boolean
        get() = espeakDataDir != null && File(espeakDataDir, "phontab").let { it.isFile && it.length() > 0L }

    val isReady: Boolean
        get() = modelFile != null &&
            voicesFile != null &&
            tokensFile != null &&
            (hasPhontab || lexiconFile != null)

    fun missingItems(): List<String> {
        val missing = mutableListOf<String>()
        if (modelFile == null) missing.add("model.int8.onnx (or model.onnx)")
        if (voicesFile == null) missing.add("voices.bin")
        if (tokensFile == null) missing.add("tokens.txt")
        if (!hasPhontab && lexiconFile == null) {
            missing.add("espeak-ng-data/ (with phontab) or lexicon.txt")
        }
        return missing
    }
}

data class WhisperResolvedFiles(
    val encoderFile: File?,
    val decoderFile: File?,
    val tokensFile: File?
) {
    val isReady: Boolean
        get() = encoderFile != null && decoderFile != null && tokensFile != null

    val modelLabel: String
        get() = encoderFile?.name?.substringBefore("-encoder") ?: "none"

    fun missingItems(): List<String> {
        val missing = mutableListOf<String>()
        if (encoderFile == null) missing.add("*-encoder.int8.onnx")
        if (decoderFile == null) missing.add("*-decoder.int8.onnx")
        if (tokensFile == null) missing.add("*-tokens.txt")
        return missing
    }
}

/**
 * Centralized app-private model storage layout (zero scoped-storage / external permissions needed).
 *
 * Layout under `<app filesDir>/models/`:
 * - `whistle.cact`, `mirage.cact`, `needle3.cact` (resident Cactus models)
 * - `kokoro/` (model.int8.onnx or model.onnx, voices.bin, tokens.txt, espeak-ng-data/ or lexicon*.txt)
 * - `whisper/` (*-encoder.int8.onnx, *-decoder.int8.onnx, *-tokens.txt via sherpa-onnx)
 * - `fallback/` (qwen3.5-2b-int4.cact or gemma4-e2b-int4.cact)
 */
object ModelPaths {
    const val MODELS_SUBDIR = "models"
    const val KOKORO_SUBDIR = "kokoro"
    const val WHISPER_SUBDIR = "whisper"
    const val VAD_SUBDIR = "vad"
    const val SPEAKER_SUBDIR = "speaker"
    const val DENOISER_SUBDIR = "denoiser"
    const val FALLBACK_SUBDIR = "fallback"
    const val LITERT_SUBDIR = "litert"
    const val DEFAULT_FALLBACK_FILENAME = "qwen3.5-2b-int4.cact"
    const val DEFAULT_SILERO_VAD_FILENAME = "silero_vad.onnx"
    const val DEFAULT_SPEAKER_FILENAME = "wespeaker_en_voxceleb_resnet34_LM.onnx"
    const val DEFAULT_DENOISER_FILENAME = "gtcrn_simple.onnx"

    fun modelsDir(filesDir: File): File = File(filesDir, MODELS_SUBDIR)

    fun kokoroDir(filesDir: File): File = File(modelsDir(filesDir), KOKORO_SUBDIR)

    fun whisperDir(filesDir: File): File = File(modelsDir(filesDir), WHISPER_SUBDIR)

    fun vadDir(filesDir: File): File = File(modelsDir(filesDir), VAD_SUBDIR)

    fun speakerDir(filesDir: File): File = File(modelsDir(filesDir), SPEAKER_SUBDIR)

    fun denoiserDir(filesDir: File): File = File(modelsDir(filesDir), DENOISER_SUBDIR)

    fun fallbackDir(filesDir: File): File = File(modelsDir(filesDir), FALLBACK_SUBDIR)

    fun litertDir(filesDir: File): File = File(modelsDir(filesDir), LITERT_SUBDIR)

    fun defaultFallbackModelFile(filesDir: File): File =
        File(fallbackDir(filesDir), DEFAULT_FALLBACK_FILENAME)

    fun ensureDirectories(filesDir: File): File {
        val root = modelsDir(filesDir).apply { mkdirs() }
        kokoroDir(filesDir).mkdirs()
        whisperDir(filesDir).mkdirs()
        vadDir(filesDir).mkdirs()
        speakerDir(filesDir).mkdirs()
        denoiserDir(filesDir).mkdirs()
        fallbackDir(filesDir).mkdirs()
        litertDir(filesDir).mkdirs()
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

    /**
     * Resolves sherpa-onnx Whisper files inside [whisperDir], preferring int8 quantized weights.
     * Supports both flat legacy `whisper/` layout and tiered `whisper/base/` + `whisper/small/`.
     */
    fun resolveWhisperFiles(whisperDir: File): WhisperResolvedFiles {
        val flat = resolveWhisperFilesInSingleDir(whisperDir)
        if (flat.isReady) return flat
        val small = resolveWhisperFilesInSingleDir(whisperTierDir(whisperDir, "small"))
        if (small.isReady) return small
        val base = resolveWhisperFilesInSingleDir(whisperTierDir(whisperDir, "base"))
        if (base.isReady) return base
        return flat
    }

    fun whisperTierDir(whisperRoot: File, tier: String): File = File(whisperRoot, tier)

    fun classifyWhisperTier(nameOrLabel: String): String {
        val lower = nameOrLabel.trim().lowercase()
        return if (
            lower.contains("small") ||
            lower.contains("medium") ||
            lower.contains("large") ||
            lower.contains("turbo")
        ) {
            "small"
        } else {
            "base"
        }
    }

    fun resolveWhisperFilesForTier(whisperRoot: File, tier: String): WhisperResolvedFiles {
        val tiered = resolveWhisperFilesInSingleDir(whisperTierDir(whisperRoot, tier))
        if (tiered.isReady) return tiered
        // Backwards compatibility with existing flat `files/models/whisper/` imports.
        val flat = resolveWhisperFilesInSingleDir(whisperRoot)
        if (flat.isReady && classifyWhisperTier(flat.modelLabel) == tier) {
            return flat
        }
        return WhisperResolvedFiles(null, null, null)
    }

    fun resolveAvailableWhisperTiers(whisperRoot: File): Map<String, WhisperResolvedFiles> {
        val result = LinkedHashMap<String, WhisperResolvedFiles>()
        for (tier in listOf("base", "small")) {
            val resolved = resolveWhisperFilesForTier(whisperRoot, tier)
            if (resolved.isReady) result[tier] = resolved
        }
        return result
    }

    private fun resolveWhisperFilesInSingleDir(dir: File): WhisperResolvedFiles {
        val files = dir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        val encoder = files.firstOrNull { it.name.lowercase().endsWith("-encoder.int8.onnx") }
            ?: files.firstOrNull { it.name.lowercase() == "encoder.int8.onnx" }
            ?: files.firstOrNull { it.name.lowercase().endsWith("-encoder.onnx") }
            ?: files.firstOrNull { it.name.lowercase() == "encoder.onnx" }
        val decoder = files.firstOrNull { it.name.lowercase().endsWith("-decoder.int8.onnx") }
            ?: files.firstOrNull { it.name.lowercase() == "decoder.int8.onnx" }
            ?: files.firstOrNull { it.name.lowercase().endsWith("-decoder.onnx") }
            ?: files.firstOrNull { it.name.lowercase() == "decoder.onnx" }
        val tokens = files.firstOrNull { it.name.lowercase().endsWith("-tokens.txt") }
            ?: files.firstOrNull { it.name.lowercase() == "tokens.txt" }
        return WhisperResolvedFiles(encoder, decoder, tokens)
    }

    fun isFallbackCactName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        if (!lower.endsWith(".cact")) return false
        return lower.contains("qwen") || lower.contains("gemma") || lower.contains("fallback")
    }

    fun resolveLiteRtModelFile(litertDir: File): File? {
        return litertDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && it.name.lowercase().endsWith(".litertlm") }
            ?.sortedByDescending { it.lastModified() }
            ?.firstOrNull()
    }

    fun resolveVadModelFile(vadDir: File): File? {
        val preferred = File(vadDir, DEFAULT_SILERO_VAD_FILENAME)
        if (preferred.isFile && preferred.length() > 0L) return preferred
        return vadDir.listFiles()
            ?.firstOrNull { it.isFile && it.length() > 0L && it.name.lowercase().endsWith(".onnx") }
    }

    fun isVadFileName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        return lower.endsWith(".onnx") && (lower.contains("silero") || lower.contains("vad"))
    }

    fun resolveSpeakerModelFile(speakerDir: File): File? {
        val preferred = File(speakerDir, DEFAULT_SPEAKER_FILENAME)
        if (preferred.isFile && preferred.length() > 0L) return preferred
        return speakerDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && it.name.lowercase().endsWith(".onnx") }
            ?.sortedByDescending { it.lastModified() }
            ?.firstOrNull()
    }

    fun isSpeakerFileName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        if (!lower.endsWith(".onnx")) return false
        return lower.contains("wespeaker") ||
            lower.contains("3dspeaker") ||
            lower.contains("eres2net") ||
            lower.contains("titanet") ||
            lower.contains("campplus") ||
            lower.contains("speaker")
    }

    fun resolveDenoiserModelFile(denoiserDir: File): File? {
        val preferred = File(denoiserDir, DEFAULT_DENOISER_FILENAME)
        if (preferred.isFile && preferred.length() > 0L) return preferred
        return denoiserDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && it.name.lowercase().endsWith(".onnx") }
            ?.sortedByDescending { it.lastModified() }
            ?.firstOrNull()
    }

    fun isDenoiserFileName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        if (!lower.endsWith(".onnx")) return false
        return lower.contains("gtcrn") ||
            lower.contains("denois") ||
            lower.contains("dpdfnet")
    }

    fun isWhisperLooseFileName(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        return lower.endsWith("-encoder.int8.onnx") ||
            lower.endsWith("-encoder.onnx") ||
            lower == "encoder.int8.onnx" ||
            lower == "encoder.onnx" ||
            lower.endsWith("-decoder.int8.onnx") ||
            lower.endsWith("-decoder.onnx") ||
            lower == "decoder.int8.onnx" ||
            lower == "decoder.onnx" ||
            lower.endsWith("-tokens.txt")
    }
}
