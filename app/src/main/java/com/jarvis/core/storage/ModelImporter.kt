package com.jarvis.core.storage

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class ModelImportResult(
    val ok: Boolean,
    val message: String,
    val importedFiles: Int = 0
)

/**
 * Pure-Kotlin importer routing `.cact` models, fallback `.cact` models,
 * loose Kokoro/Whisper files, and Kokoro/Whisper `.zip` bundles into app-private storage.
 * Protects against zip-slip path traversal and detects double-packed `.tar`/`.bz2` zips.
 */
object ModelImporter {
    private val KOKORO_EXACT_FILES = setOf("voices.bin", "tokens.txt")
    private val ARCHIVE_EXTENSIONS = listOf(".tar.bz2", ".tar.gz", ".tgz", ".tar", ".bz2", ".7z", ".zip")

    fun importFromStream(
        filesDir: File,
        displayName: String,
        inputStream: InputStream
    ): ModelImportResult {
        ModelPaths.ensureDirectories(filesDir)
        val cleanName = File(displayName.trim()).name
        val lower = cleanName.lowercase(Locale.US)

        return when {
            lower.endsWith(".litertlm") -> {
                copySingleFile(
                    inputStream,
                    File(ModelPaths.litertDir(filesDir), cleanName),
                    labelPrefix = "litert/"
                )
            }

            lower.endsWith(".cact") -> {
                val targetDir = if (ModelPaths.isFallbackCactName(cleanName)) {
                    ModelPaths.fallbackDir(filesDir)
                } else {
                    ModelPaths.modelsDir(filesDir)
                }
                copySingleFile(inputStream, File(targetDir, cleanName))
            }

            lower.endsWith(".zip") -> {
                extractModelZip(inputStream, filesDir)
            }

            ModelPaths.isWhisperLooseFileName(cleanName) -> {
                val tier = ModelPaths.classifyWhisperTier(cleanName)
                val targetDir = ModelPaths.whisperTierDir(ModelPaths.whisperDir(filesDir), tier)
                copySingleFile(
                    inputStream,
                    File(targetDir, cleanName),
                    labelPrefix = "whisper/$tier/"
                )
            }

            ModelPaths.isVadFileName(cleanName) -> {
                copySingleFile(
                    inputStream,
                    File(ModelPaths.vadDir(filesDir), cleanName),
                    labelPrefix = "vad/"
                )
            }

            ModelPaths.isSpeakerFileName(cleanName) -> {
                copySingleFile(
                    inputStream,
                    File(ModelPaths.speakerDir(filesDir), cleanName),
                    labelPrefix = "speaker/"
                )
            }

            ModelPaths.isDenoiserFileName(cleanName) -> {
                copySingleFile(
                    inputStream,
                    File(ModelPaths.denoiserDir(filesDir), cleanName),
                    labelPrefix = "denoiser/"
                )
            }

            lower.endsWith(".onnx") ||
                lower in KOKORO_EXACT_FILES ||
                (lower.startsWith("lexicon") && lower.endsWith(".txt")) -> {
                copySingleFile(
                    inputStream,
                    File(ModelPaths.kokoroDir(filesDir), cleanName),
                    labelPrefix = "kokoro/"
                )
            }

            else -> {
                ModelImportResult(
                    ok = false,
                    message = "Skipped '$cleanName' (pick .litertlm, .cact, Kokoro/Whisper .zip, .onnx, voices.bin, tokens.txt, or lexicon*.txt)"
                )
            }
        }
    }

    private fun copySingleFile(
        inputStream: InputStream,
        dest: File,
        labelPrefix: String = ""
    ): ModelImportResult {
        return try {
            dest.parentFile?.mkdirs()
            inputStream.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            val sizeMb = String.format(Locale.US, "%.1f", dest.length() / (1024.0 * 1024.0))
            ModelImportResult(
                ok = true,
                message = "Imported $labelPrefix${dest.name} ($sizeMb MB)",
                importedFiles = 1
            )
        } catch (t: Throwable) {
            ModelImportResult(ok = false, message = "Import failed: ${t.message}")
        }
    }

    /**
     * Extracts a zip archive, auto-detecting whether it contains a Whisper STT bundle
     * or a Kokoro TTS bundle, unwrapping a single top-level wrapper folder if present.
     */
    internal fun extractModelZip(inputStream: InputStream, filesDir: File): ModelImportResult {
        val modelsRoot = ModelPaths.modelsDir(filesDir)
        val tempDir = File(modelsRoot, ".zip_extract_${System.nanoTime()}")
        return try {
            tempDir.mkdirs()
            val canonicalTemp = tempDir.canonicalFile
            var extractedCount = 0
            val extractedNames = mutableListOf<String>()

            ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val rawPath = entry.name.replace('\\', '/')
                    if (rawPath.startsWith("/") || rawPath.contains("..")) {
                        zis.closeEntry()
                        return ModelImportResult(
                            ok = false,
                            message = "Rejected unsafe zip entry: '$rawPath'"
                        )
                    }
                    val target = File(canonicalTemp, rawPath).canonicalFile
                    if (!target.path.startsWith(canonicalTemp.path + File.separator) &&
                        target.path != canonicalTemp.path
                    ) {
                        zis.closeEntry()
                        return ModelImportResult(
                            ok = false,
                            message = "Rejected zip-slip path: '$rawPath'"
                        )
                    }

                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { out -> zis.copyTo(out) }
                        extractedCount++
                        if (extractedNames.size < 5) extractedNames.add(target.name)
                    }
                    zis.closeEntry()
                }
            }

            if (extractedCount == 0) {
                return ModelImportResult(ok = false, message = "Zip archive was empty.")
            }

            // Detect common mistake: zipping an unextracted .tar / .tar.bz2 archive.
            if (extractedCount == 1) {
                val singleLower = extractedNames.first().lowercase(Locale.US)
                if (ARCHIVE_EXTENSIONS.any { singleLower.endsWith(it) }) {
                    return ModelImportResult(
                        ok = false,
                        message = "Zip contains unextracted archive '${extractedNames.first()}'. Extract it completely first, then zip the folder containing the .onnx files."
                    )
                }
            }

            // If zip had a single top-level wrapper folder (e.g. kokoro-int8-en-v0_19/), unwrap it.
            val topEntries = tempDir.listFiles().orEmpty()
            val sourceRoot = if (topEntries.size == 1 && topEntries[0].isDirectory) {
                topEntries[0]
            } else {
                tempDir
            }

            val lowerFiles = sourceRoot.listFiles().orEmpty().map { it.name.lowercase(Locale.US) }
            val isWhisperBundle = lowerFiles.any { it.contains("-encoder") && it.endsWith(".onnx") } &&
                lowerFiles.any { it.contains("-decoder") && it.endsWith(".onnx") }

            if (isWhisperBundle) {
                val encoderName = lowerFiles.firstOrNull { it.contains("-encoder") && it.endsWith(".onnx") }.orEmpty()
                val tier = ModelPaths.classifyWhisperTier(encoderName)
                val whisperRoot = ModelPaths.whisperDir(filesDir).apply { mkdirs() }
                val tierDir = ModelPaths.whisperTierDir(whisperRoot, tier).apply { mkdirs() }
                // Clean only this tier's folder so base & small can coexist side by side.
                tierDir.listFiles()?.forEach { it.deleteRecursively() }
                moveRecursively(sourceRoot, tierDir)
                val resolved = ModelPaths.resolveWhisperFilesForTier(whisperRoot, tier)
                val statusMsg = if (resolved.isReady) {
                    "Imported Whisper '$tier' (${resolved.modelLabel}, $extractedCount files) — READY!"
                } else {
                    "Imported Whisper '$tier' zip ($extractedCount files). Still missing: ${resolved.missingItems().joinToString(", ")}"
                }
                ModelImportResult(ok = true, message = statusMsg, importedFiles = extractedCount)
            } else {
                val kokoroDir = ModelPaths.kokoroDir(filesDir).apply { mkdirs() }
                moveRecursively(sourceRoot, kokoroDir)
                val resolved = ModelPaths.resolveKokoroFiles(kokoroDir)
                val statusMsg = if (resolved.isReady) {
                    "Imported Kokoro zip ($extractedCount files) — READY!"
                } else {
                    "Imported zip ($extractedCount files). Still missing: ${resolved.missingItems().joinToString(", ")}"
                }
                ModelImportResult(ok = true, message = statusMsg, importedFiles = extractedCount)
            }
        } catch (t: Throwable) {
            ModelImportResult(ok = false, message = "Zip import failed: ${t.message}")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun moveRecursively(srcDir: File, destDir: File) {
        srcDir.listFiles()?.forEach { child ->
            val target = File(destDir, child.name)
            if (child.isDirectory) {
                target.mkdirs()
                moveRecursively(child, target)
            } else {
                target.parentFile?.mkdirs()
                if (target.exists()) target.delete()
                if (!child.renameTo(target)) {
                    child.copyTo(target, overwrite = true)
                    child.delete()
                }
            }
        }
    }
}
