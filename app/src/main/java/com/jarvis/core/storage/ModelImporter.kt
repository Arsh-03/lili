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
 * loose Kokoro files, and Kokoro `.zip` bundles into app-private storage.
 * Protects against zip-slip path traversal attacks.
 */
object ModelImporter {
    private val KOKORO_EXACT_FILES = setOf("voices.bin", "tokens.txt")

    fun importFromStream(
        filesDir: File,
        displayName: String,
        inputStream: InputStream
    ): ModelImportResult {
        ModelPaths.ensureDirectories(filesDir)
        val cleanName = File(displayName.trim()).name
        val lower = cleanName.lowercase(Locale.US)

        return when {
            lower.endsWith(".cact") -> {
                val targetDir = if (ModelPaths.isFallbackCactName(cleanName)) {
                    ModelPaths.fallbackDir(filesDir)
                } else {
                    ModelPaths.modelsDir(filesDir)
                }
                copySingleFile(inputStream, File(targetDir, cleanName))
            }

            lower.endsWith(".zip") -> {
                extractKokoroZip(inputStream, ModelPaths.kokoroDir(filesDir))
            }

            lower.endsWith(".onnx") ||
                lower in KOKORO_EXACT_FILES ||
                (lower.startsWith("lexicon") && lower.endsWith(".txt")) -> {
                copySingleFile(inputStream, File(ModelPaths.kokoroDir(filesDir), cleanName), labelPrefix = "kokoro/")
            }

            else -> {
                ModelImportResult(
                    ok = false,
                    message = "Skipped '$cleanName' (pick .cact, kokoro .zip, .onnx, voices.bin, tokens.txt, or lexicon*.txt)"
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
     * Extracts a zip archive into [kokoroDir], automatically stripping a single top-level
     * wrapper folder (such as `kokoro-int8-en-v0_19/`) if all entries share one.
     */
    internal fun extractKokoroZip(inputStream: InputStream, kokoroDir: File): ModelImportResult {
        val tempDir = File(kokoroDir.parentFile, ".kokoro_extract_${System.nanoTime()}")
        return try {
            tempDir.mkdirs()
            val canonicalTemp = tempDir.canonicalFile
            var extractedCount = 0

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
                    }
                    zis.closeEntry()
                }
            }

            if (extractedCount == 0) {
                return ModelImportResult(ok = false, message = "Zip archive was empty.")
            }

            // If zip had a single top-level wrapper folder (e.g. kokoro-int8-en-v0_19/), unwrap it.
            val topEntries = tempDir.listFiles().orEmpty()
            val sourceRoot = if (topEntries.size == 1 && topEntries[0].isDirectory) {
                topEntries[0]
            } else {
                tempDir
            }

            kokoroDir.mkdirs()
            moveRecursively(sourceRoot, kokoroDir)

            val resolved = ModelPaths.resolveKokoroFiles(kokoroDir)
            val statusMsg = if (resolved.isReady) {
                "Imported Kokoro zip ($extractedCount files) — READY!"
            } else {
                "Imported zip ($extractedCount files). Still missing: ${resolved.missingItems().joinToString(", ")}"
            }
            ModelImportResult(ok = true, message = statusMsg, importedFiles = extractedCount)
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
