package com.jarvis.core.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.util.Locale

data class FolderImportResult(
    val imported: Int,
    val skipped: Int,
    val failed: Int,
    val summary: String
)

/**
 * Zero-permission recursive folder importer using Android SAF (`ACTION_OPEN_DOCUMENT_TREE`).
 * Lets the user pick one folder once (e.g. `Downloads/LiliModels/`) and bulk-imports all
 * `.cact`, `.litertlm`, `.onnx`, `.bin`, `.txt`, `.zip`, AND preserves `espeak-ng-data/`
 * subdirectories required by Kokoro TTS.
 */
object FolderModelImporter {
    private const val MAX_DEPTH = 6

    fun importTree(
        resolver: ContentResolver,
        treeUri: Uri,
        filesDir: File,
        onProgress: ((String) -> Unit)? = null
    ): FolderImportResult {
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (t: Throwable) {
            return FolderImportResult(0, 0, 1, "Could not open folder: ${t.message}")
        }

        var imported = 0
        var skipped = 0
        var failed = 0

        fun walk(parentDocId: String, relativeDir: String, depth: Int) {
            if (depth > MAX_DEPTH) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val cursor = try {
                resolver.query(childrenUri, projection, null, null, null)
            } catch (_: Throwable) {
                failed++
                return
            } ?: return

            cursor.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2).orEmpty()
                    val cleanName = File(name).name
                    val relPath = if (relativeDir.isEmpty()) cleanName else "$relativeDir/$cleanName"

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(docId, relPath, depth + 1)
                        continue
                    }

                    // Preserve espeak-ng-data/ directory structure verbatim for Kokoro TTS.
                    val espeakSubpath = extractEspeakSubpath(relPath)
                    if (espeakSubpath != null) {
                        onProgress?.invoke("Importing $espeakSubpath...")
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        try {
                            val stream = resolver.openInputStream(docUri)
                            if (stream == null) {
                                failed++
                                continue
                            }
                            val dest = File(ModelPaths.kokoroDir(filesDir), espeakSubpath)
                            dest.parentFile?.mkdirs()
                            stream.use { input ->
                                dest.outputStream().use { out -> input.copyTo(out) }
                            }
                            imported++
                        } catch (_: Throwable) {
                            failed++
                        }
                        continue
                    }

                    val lower = cleanName.lowercase(Locale.US)
                    val isCandidate = lower.endsWith(".cact") ||
                        lower.endsWith(".litertlm") ||
                        lower.endsWith(".onnx") ||
                        lower.endsWith(".zip") ||
                        lower == "voices.bin" ||
                        lower == "tokens.txt" ||
                        lower.endsWith("-tokens.txt") ||
                        (lower.startsWith("lexicon") && lower.endsWith(".txt"))
                    if (!isCandidate) {
                        skipped++
                        continue
                    }

                    onProgress?.invoke("Importing $cleanName...")
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    try {
                        val stream = resolver.openInputStream(docUri)
                        if (stream == null) {
                            failed++
                            continue
                        }
                        val res = stream.use { input ->
                            ModelImporter.importFromStream(filesDir, cleanName, input)
                        }
                        if (res.ok) imported += res.importedFiles.coerceAtLeast(1) else skipped++
                    } catch (_: Throwable) {
                        failed++
                    }
                }
            }
        }

        walk(rootDocId, "", 0)
        return FolderImportResult(
            imported = imported,
            skipped = skipped,
            failed = failed,
            summary = "Folder import done: $imported imported, $skipped skipped, $failed failed."
        )
    }

    internal fun extractEspeakSubpath(relPath: String): String? {
        val norm = relPath.replace('\\', '/').trim('/')
        val segments = norm.split('/').filter { it.isNotEmpty() && it != ".." && it != "." }
        val idx = segments.indexOfFirst { it.equals("espeak-ng-data", ignoreCase = true) }
        if (idx < 0 || idx >= segments.lastIndex) return null
        return (listOf("espeak-ng-data") + segments.drop(idx + 1)).joinToString("/")
    }
}
