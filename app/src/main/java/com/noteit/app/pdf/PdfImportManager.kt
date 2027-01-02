package com.noteit.app.pdf

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.room.withTransaction
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.SyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed class PdfImportResult<out T> {
    data class Success<T>(val value: T) : PdfImportResult<T>()
    data class Failure(val errorMessage: String) : PdfImportResult<Nothing>()
}

internal inline fun <T> runWithStagedFileCleanup(
    destFile: File,
    fallbackError: String = "Could not import PDF file",
    block: () -> PdfImportResult<T>
): PdfImportResult<T> {
    var result: PdfImportResult<T>? = null
    try {
        result = block()
        return result
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        val failure = PdfImportResult.Failure(t.message?.takeIf { it.isNotBlank() } ?: fallbackError)
        result = failure
        return failure
    } finally {
        if (result !is PdfImportResult.Success) {
            runCatching { if (destFile.exists()) destFile.delete() }
        }
    }
}

class PdfImportManager(
    private val context: Context,
    private val db: NoteItDatabase,
    private val repository: NoteRepository,
    private val pdfPageCache: PdfPageCache,
    private val prefsRepo: UserPreferencesRepository
) {
    private fun copyUriToFileAtomically(uri: Uri, destFile: File): Boolean {
        return runCatching {
            val input = context.contentResolver.openInputStream(uri) ?: return@runCatching false
            input.use { stream ->
                PageContentStorage.writeAtomically(destFile) { out ->
                    stream.copyTo(out)
                }
            }
            destFile.exists() && destFile.length() > 0L
        }.getOrDefault(false)
    }

    private fun inspectPdf(destFile: File): PdfImportResult<Pair<Int, List<Pair<Float, Float>>>> {
        try {
            ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { /* check openability / encryption */ }
            }
        } catch (_: SecurityException) {
            return PdfImportResult.Failure("This PDF is password-protected and cannot be imported")
        } catch (_: Throwable) {
            return PdfImportResult.Failure("Could not read PDF file")
        }
        val info = pdfPageCache.getPdfInfo(destFile)
        if (info == null || info.first <= 0) {
            return PdfImportResult.Failure("Could not read PDF file")
        }
        return PdfImportResult.Success(info)
    }

    suspend fun importPdf(uri: Uri, folderId: String?): PdfImportResult<NotebookEntity> = withContext(Dispatchers.IO) {
        val notebookId = UUID.randomUUID().toString()
        val pdfFileName = "$notebookId.pdf"
        val destFile = File(repository.pdfDir, pdfFileName)

        val result = runWithStagedFileCleanup(destFile, fallbackError = "Could not import PDF file") {
            if (!copyUriToFileAtomically(uri, destFile)) {
                return@runWithStagedFileCleanup PdfImportResult.Failure("Could not copy PDF file")
            }

            val info = when (val inspected = inspectPdf(destFile)) {
                is PdfImportResult.Failure -> return@runWithStagedFileCleanup inspected
                is PdfImportResult.Success -> inspected.value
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
            PdfImportResult.Success(notebook)
        }
        if (result is PdfImportResult.Success) {
            repository.notifyChanged()
        }
        result
    }

    /**
     * Inserts all pages of [uri] directly into an existing [notebookId] right after [afterIndex].
     * Supports inserting multiple distinct PDFs into the same note with zero duplication of files per page.
     */
    suspend fun insertPdfIntoNotebook(
        notebookId: String,
        uri: Uri,
        afterIndex: Int
    ): PdfImportResult<List<PageEntity>> = withContext(Dispatchers.IO) {
        val pdfFileName = "${notebookId}_pdf_${UUID.randomUUID()}.pdf"
        val destFile = File(repository.pdfDir, pdfFileName)

        val result = runWithStagedFileCleanup(destFile, fallbackError = "Could not import PDF") {
            if (!copyUriToFileAtomically(uri, destFile)) {
                return@runWithStagedFileCleanup PdfImportResult.Failure("Could not copy PDF file")
            }

            val info = when (val inspected = inspectPdf(destFile)) {
                is PdfImportResult.Failure -> return@runWithStagedFileCleanup inspected
                is PdfImportResult.Success -> inspected.value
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
                return@runWithStagedFileCleanup PdfImportResult.Failure("Notebook no longer exists")
            }
            PdfImportResult.Success(insertedPages)
        }
        if (result is PdfImportResult.Success) {
            repository.notifyChanged()
        }
        result
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
