package com.noteit.app.pdf

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.effectivePdfFileName
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.ink.PageTemplateRenderer
import com.noteit.app.ink.StrokeCanvasRenderer
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream

class PdfExportManager(
    private val context: Context,
    private val repository: NoteRepository,
    private val pdfPageCache: PdfPageCache
) {
    suspend fun exportToStream(
        notebook: NotebookEntity,
        pages: List<PageEntity>,
        outputStream: OutputStream,
        canContinue: () -> Boolean = { true }
    ): Boolean = withContext(Dispatchers.IO) {
        val doc = PdfDocument()
        try {
            val sortedPages = pages.sortedBy { it.pageIndex }
            val targetWidthPx = exportTargetWidthPx(sortedPages.size)
            sortedPages.forEachIndexed { idx, page ->
                if (!canContinue()) return@withContext false
                val content = PageContentSerializer.decodeOrNull(page.contentJson) ?: return@withContext false
                // Standard PDF points at 72dpi scaled down from logical 1200w canvas for clean print size
                val pdfW = (page.widthPt * 0.5f).toInt().coerceAtLeast(300)
                val pdfH = (page.heightPt * 0.5f).toInt().coerceAtLeast(300)
                val pageInfo = PdfDocument.PageInfo.Builder(pdfW, pdfH, idx + 1).create()
                val pdfPage = doc.startPage(pageInfo)
                val canvas = pdfPage.canvas
                canvas.save()
                canvas.scale(pdfW / page.widthPt, pdfH / page.heightPt)

                val pagePdfName = page.effectivePdfFileName(notebook.pdfFileName)
                val pdfFile = pagePdfName?.let { repository.pdfFile(it) }?.takeIf { it.exists() }
                val pdfIdx = page.pdfPageIndex
                val bgBitmap = if (pdfFile != null && pdfIdx != null) {
                    pdfPageCache.renderPageUncached(pdfFile, pdfIdx, targetWidthPx = targetWidthPx)
                } else null

                if (bgBitmap != null && !bgBitmap.isRecycled) {
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(bgBitmap, null, RectF(0f, 0f, page.widthPt, page.heightPt), null)
                } else {
                    val template = runCatching { PaperTemplate.valueOf(page.template) }
                        .getOrDefault(PaperTemplate.RULED)
                    PageTemplateRenderer.drawTemplate(
                        canvas = canvas,
                        width = page.widthPt,
                        height = page.heightPt,
                        template = template,
                        paperColorHex = page.paperColorHex
                    )
                }

                val isDark = bgBitmap == null && PaperColorPalette.isDarkPaper(page.paperColorHex)
                // Always use vector Path rendering for PdfDocument canvases to avoid API 34+ drawMesh OOM blowups.
                StrokeCanvasRenderer.renderPageContent(canvas, content, repository.imageDir, isDark, useInkRenderer = false)

                canvas.restore()
                doc.finishPage(pdfPage)
            }
            doc.writeTo(outputStream)
            true
        } catch (_: Throwable) {
            false
        } finally {
            doc.close()
        }
    }

    suspend fun exportToCacheFile(notebook: NotebookEntity, pages: List<PageEntity>): File? =
        withContext(Dispatchers.IO) {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val outFile = File(exportDir, suggestedPdfFileName(notebook.title, fallback = "note"))
            val ok = BufferedOutputStream(outFile.outputStream()).use { exportToStream(notebook, pages, it) }
            if (ok && outFile.exists()) outFile else null
        }

    suspend fun exportToUri(notebook: NotebookEntity, pages: List<PageEntity>, uri: Uri): Boolean =
        writeToUri(context, uri) { exportToStream(notebook, pages, it) }

    suspend fun exportToTempFile(notebook: NotebookEntity, pages: List<PageEntity>, canContinue: () -> Boolean = { true }): File? =
        withContext(Dispatchers.IO) {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val outFile = File(exportDir, "sync_${notebook.id}_${System.currentTimeMillis()}.pdf")
            val ok = try {
                BufferedOutputStream(outFile.outputStream()).use { exportToStream(notebook, pages, it, canContinue) }
            } catch (_: Throwable) {
                false
            }
            if (ok && outFile.exists() && outFile.length() > 0L) {
                outFile
            } else {
                outFile.delete()
                null
            }
        }

    companion object {
        internal fun exportTargetWidthPx(pageCount: Int): Int = when {
            pageCount <= 25 -> 1200
            pageCount <= 60 -> 960
            else -> 768
        }

        fun suggestedPdfFileName(rawTitle: String, fallback: String = "note"): String {
            val trimmed = rawTitle.trim()
            val withoutExt = if (trimmed.endsWith(".pdf", ignoreCase = true)) {
                trimmed.dropLast(4)
            } else {
                trimmed
            }
            val sanitized = withoutExt
                .replace(Regex("[^a-zA-Z0-9._ -]"), "_")
                .trim()
                .trimEnd('.')
                .trim()
            val base = sanitized.ifEmpty { fallback }
            return "$base.pdf"
        }

        suspend fun writeToUri(
            context: Context,
            uri: Uri,
            writer: suspend (OutputStream) -> Boolean
        ): Boolean = withContext(Dispatchers.IO) {
            val rawStream = runCatching { context.contentResolver.openOutputStream(uri, "w") }.getOrNull()
                ?: runCatching { context.contentResolver.openOutputStream(uri) }.getOrNull()
                ?: return@withContext false
            val ok = try {
                BufferedOutputStream(rawStream).use { out ->
                    val written = writer(out)
                    if (written) out.flush()
                    written
                }
            } catch (_: Throwable) {
                false
            }
            if (!ok) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            }
            ok
        }

        fun sharePdfFile(context: Context, file: File) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Export PDF"))
        }
    }
}
