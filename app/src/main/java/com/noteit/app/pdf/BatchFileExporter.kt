package com.noteit.app.pdf

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.OutputStream

data class BatchExportProgress(
    val completed: Int,
    val total: Int,
    val currentTitle: String,
    val formatLabel: String
)

enum class BatchExportDestination {
    DOWNLOADS,
    FOLDER
}

object BatchExportNaming {
    fun uniqueFileName(
        suggestedFileName: String,
        usedLowerNames: MutableSet<String>
    ): String {
        val candidateKey = suggestedFileName.lowercase()
        if (usedLowerNames.add(candidateKey)) {
            return suggestedFileName
        }
        val dotIndex = suggestedFileName.lastIndexOf('.')
        val base: String
        val ext: String
        if (dotIndex > 0) {
            base = suggestedFileName.substring(0, dotIndex)
            ext = suggestedFileName.substring(dotIndex)
        } else {
            base = suggestedFileName
            ext = ""
        }
        var suffix = 2
        while (true) {
            val next = "$base ($suffix)$ext"
            if (usedLowerNames.add(next.lowercase())) {
                return next
            }
            suffix += 1
        }
    }

    fun formatSummary(
        succeeded: Int,
        total: Int,
        formatLabel: String,
        destination: BatchExportDestination,
        cancelled: Boolean
    ): String {
        val isPdf = formatLabel.equals("PDF", ignoreCase = true)
        val unit = if (isPdf) {
            if (succeeded == 1) "PDF" else "PDFs"
        } else {
            if (succeeded == 1) "Markdown file" else "Markdown files"
        }
        val pluralAll = if (isPdf) "PDFs" else "Markdown files"
        if (cancelled) {
            return if (succeeded > 0) {
                "Export cancelled ($succeeded of $total saved)"
            } else {
                "Export cancelled"
            }
        }
        if (succeeded <= 0) {
            return "Could not download $pluralAll"
        }
        return if (succeeded == total) {
            when (destination) {
                BatchExportDestination.DOWNLOADS -> "Saved $succeeded $unit to Downloads/NoteIt"
                BatchExportDestination.FOLDER -> "Saved $succeeded $unit"
            }
        } else {
            val failed = total - succeeded
            when (destination) {
                BatchExportDestination.DOWNLOADS ->
                    "Saved $succeeded of $total $unit to Downloads/NoteIt ($failed failed)"
                BatchExportDestination.FOLDER ->
                    "Saved $succeeded of $total $unit ($failed failed)"
            }
        }
    }
}

object BatchFileExporter {
    const val DOWNLOADS_SUBFOLDER = "NoteIt"

    fun canSaveDirectlyToDownloads(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    fun resolveSafeMimeType(fileName: String, preferredMime: String): String {
        return when {
            fileName.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
            fileName.endsWith(".md", ignoreCase = true) -> "text/markdown"
            else -> preferredMime
        }
    }

    suspend fun writeToDownloadsSubfolder(
        context: Context,
        fileName: String,
        mimeType: String,
        subfolder: String = DOWNLOADS_SUBFOLDER,
        writer: suspend (OutputStream) -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
        val resolver = context.contentResolver
        val safeMime = resolveSafeMimeType(fileName, mimeType)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, safeMime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subfolder")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val itemUri = runCatching {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return@withContext false

        val ok = try {
            val raw = resolver.openOutputStream(itemUri, "w")
                ?: resolver.openOutputStream(itemUri)
            if (raw == null) {
                false
            } else {
                BufferedOutputStream(raw).use { out ->
                    val written = writer(out)
                    if (written) out.flush()
                    written
                }
            }
        } catch (ce: CancellationException) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw ce
        } catch (_: Throwable) {
            false
        }

        if (ok) {
            val doneValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            val updated = runCatching { resolver.update(itemUri, doneValues, null, null) }.getOrDefault(0)
            if (updated <= 0) {
                runCatching { resolver.delete(itemUri, null, null) }
                false
            } else {
                true
            }
        } else {
            runCatching { resolver.delete(itemUri, null, null) }
            false
        }
    }

    suspend fun writeToTreeUri(
        context: Context,
        treeUri: Uri,
        fileName: String,
        mimeType: String,
        writer: suspend (OutputStream) -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return@withContext false
        val parentDocUri = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        }.getOrNull() ?: return@withContext false
        val safeMime = resolveSafeMimeType(fileName, mimeType)
        val createdUri = runCatching {
            DocumentsContract.createDocument(resolver, parentDocUri, safeMime, fileName)
        }.getOrNull() ?: return@withContext false
        PdfExportManager.writeToUri(context, createdUri, writer)
    }
}
