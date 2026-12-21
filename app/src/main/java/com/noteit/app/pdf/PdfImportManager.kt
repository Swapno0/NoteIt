package com.noteit.app.pdf

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.SyncStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class PdfImportManager(
    private val context: Context,
    private val db: NoteItDatabase,
    private val repository: NoteRepository,
    private val pdfPageCache: PdfPageCache
) {
    suspend fun importPdf(uri: Uri, folderId: String?): NotebookEntity? = withContext(Dispatchers.IO) {
        val notebookId = UUID.randomUUID().toString()
        val pdfFileName = "$notebookId.pdf"
        val destFile = File(repository.pdfDir, pdfFileName)

        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return@runCatching false
            true
        }.getOrDefault(false)

        if (!copied || !destFile.exists() || destFile.length() == 0L) {
            destFile.delete()
            return@withContext null
        }

        val info = pdfPageCache.getPdfInfo(destFile)
        if (info == null || info.first <= 0) {
            destFile.delete()
            return@withContext null
        }

        val (pageCount, dims) = info
        val displayTitle = queryDisplayName(uri)
            ?.removeSuffix(".pdf")
            ?.removeSuffix(".PDF")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "Imported PDF"

        val now = System.currentTimeMillis()
        val notebook = NotebookEntity(
            id = notebookId,
            title = displayTitle,
            folderId = folderId,
            coverColorHex = "#DC2626",
            coverStyle = CoverStyle.MINIMAL.name,
            defaultTemplate = PaperTemplate.BLANK.name,
            defaultPaperColorHex = "#FFFFFF",
            pdfFileName = pdfFileName,
            pageCount = pageCount,
            syncStatus = SyncStatus.DIRTY.name,
            createdAt = now,
            updatedAt = now,
            lastOpenedAt = now
        )

        val pages = dims.mapIndexed { idx, (w, h) ->
            PageEntity(
                id = UUID.randomUUID().toString(),
                notebookId = notebookId,
                pageIndex = idx,
                widthPt = w,
                heightPt = h,
                template = PaperTemplate.BLANK.name,
                paperColorHex = "#FFFFFF",
                pdfPageIndex = idx,
                contentJson = "",
                updatedAt = now
            )
        }

        db.notebookDao().upsert(notebook)
        db.pageDao().upsertAll(pages)
        notebook
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
