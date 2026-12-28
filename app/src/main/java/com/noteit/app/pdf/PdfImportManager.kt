package com.noteit.app.pdf

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.preferences.UserPreferencesRepository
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
    private val pdfPageCache: PdfPageCache,
    private val prefsRepo: UserPreferencesRepository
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

        val prefs = prefsRepo.current()
        val now = System.currentTimeMillis()
        val notebook = NotebookEntity(
            id = notebookId,
            title = displayTitle,
            folderId = folderId,
            coverColorHex = "#DC2626",
            coverStyle = CoverStyle.MINIMAL.name,
            defaultTemplate = prefs.defaultTemplate.name,
            defaultPaperColorHex = prefs.defaultPaperColorHex,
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
                pdfFileName = pdfFileName,
                pdfPageIndex = idx,
                contentJson = "",
                updatedAt = now
            )
        }

        db.withTransaction {
            db.notebookDao().upsert(notebook)
            db.pageDao().upsertAll(pages)
        }
        repository.notifyChanged()
        notebook
    }

    /**
     * Inserts all pages of [uri] directly into an existing [notebookId] right after [afterIndex].
     * Supports inserting multiple distinct PDFs into the same note with zero duplication of files per page.
     */
    suspend fun insertPdfIntoNotebook(
        notebookId: String,
        uri: Uri,
        afterIndex: Int
    ): List<PageEntity> = withContext(Dispatchers.IO) {
        val pdfFileName = "${notebookId}_pdf_${UUID.randomUUID()}.pdf"
        val destFile = File(repository.pdfDir, pdfFileName)

        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return@runCatching false
            true
        }.getOrDefault(false)

        if (!copied || !destFile.exists() || destFile.length() == 0L) {
            destFile.delete()
            return@withContext emptyList()
        }

        val info = pdfPageCache.getPdfInfo(destFile)
        if (info == null || info.first <= 0) {
            destFile.delete()
            return@withContext emptyList()
        }

        val (pageCount, dims) = info
        val now = System.currentTimeMillis()
        var insertedPages: List<PageEntity> = emptyList()
        val ok = db.withTransaction {
            db.notebookDao().getById(notebookId) ?: return@withTransaction false
            val count = db.pageDao().countPages(notebookId)
            val insertAt = (afterIndex + 1).coerceIn(0, count)
            if (insertAt < count) {
                db.pageDao().shiftPageIndicesUpBy(notebookId, insertAt, pageCount)
            }
            insertedPages = dims.mapIndexed { idx, (w, h) ->
                PageEntity(
                    id = UUID.randomUUID().toString(),
                    notebookId = notebookId,
                    pageIndex = insertAt + idx,
                    widthPt = w,
                    heightPt = h,
                    template = PaperTemplate.BLANK.name,
                    paperColorHex = "#FFFFFF",
                    pdfFileName = pdfFileName,
                    pdfPageIndex = idx,
                    contentJson = "",
                    strokeCount = 0,
                    updatedAt = now
                )
            }
            db.pageDao().upsertAll(insertedPages)
            db.notebookDao().updatePageCountAndDirty(notebookId, count + pageCount, SyncStatus.DIRTY.name, now)
            true
        }
        if (!ok) {
            destFile.delete()
            return@withContext emptyList()
        }
        insertedPages
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
