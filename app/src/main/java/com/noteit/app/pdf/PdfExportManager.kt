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
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.LayerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

class PdfExportManager(
    private val context: Context,
    private val repository: NoteRepository,
    private val pdfPageCache: PdfPageCache
) {
    private val pdfBoxInitialized = AtomicBoolean(false)

    private fun ensurePdfBoxInitialized() {
        if (pdfBoxInitialized.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
    }

    suspend fun exportToStream(
        notebook: NotebookEntity,
        pages: List<PageEntity>,
        outputStream: OutputStream,
        canContinue: () -> Boolean = { true }
    ): Boolean = withContext(Dispatchers.IO) {
        val sortedPages = pages.sortedBy { it.pageIndex }
        val hasVectorPdfSource = sortedPages.any { page ->
            val pdfIdx = page.pdfPageIndex ?: return@any false
            val pdfName = page.effectivePdfFileName(notebook.pdfFileName) ?: return@any false
            pdfIdx >= 0 && repository.pdfFile(pdfName).exists()
        }
        if (!hasVectorPdfSource) {
            return@withContext exportWithAndroidPdfDocument(notebook, sortedPages, outputStream, canContinue)
        }

        val saveStarted = AtomicBoolean(false)
        try {
            return@withContext exportVectorPreserving(notebook, sortedPages, outputStream, canContinue, saveStarted)
        } catch (_: Throwable) {
            if (saveStarted.get() || !canContinue()) {
                return@withContext false
            }
            // Seamless fallback to legacy raster export if a source PDF uses unsupported encryption/syntax.
            return@withContext exportWithAndroidPdfDocument(notebook, sortedPages, outputStream, canContinue)
        }
    }

    private fun exportVectorPreserving(
        notebook: NotebookEntity,
        sortedPages: List<PageEntity>,
        outputStream: OutputStream,
        canContinue: () -> Boolean,
        saveStarted: AtomicBoolean
    ): Boolean {
        ensurePdfBoxInitialized()
        val tempDir = File(context.cacheDir, "pdfbox_tmp").apply { mkdirs() }
        val memSetting = MemoryUsageSetting.setupTempFileOnly().setTempDir(tempDir)
        val sourceDocs = LinkedHashMap<File, PDDocument>()
        val overlayDocs = ArrayList<PDDocument>()
        val outDoc = PDDocument(memSetting)
        try {
            val layerUtility = LayerUtility(outDoc)
            for (page in sortedPages) {
                if (!canContinue()) return false
                val content = PageContentSerializer.decodeOrNull(page.contentJson) ?: return false
                val pagePdfName = page.effectivePdfFileName(notebook.pdfFileName)
                val pdfFile = pagePdfName?.let { repository.pdfFile(it) }?.takeIf { it.exists() }
                val pdfIdx = page.pdfPageIndex

                if (pdfFile != null && pdfIdx != null) {
                    val srcDoc = sourceDocs.getOrPut(pdfFile) { PDDocument.load(pdfFile, memSetting) }
                    if (pdfIdx !in 0 until srcDoc.numberOfPages) {
                        error("PDF page index $pdfIdx out of bounds for ${pdfFile.name}")
                    }
                    val importedPage = outDoc.importPage(srcDoc.getPage(pdfIdx))
                    if (!content.isEmpty) {
                        val crop = importedPage.cropBox ?: importedPage.mediaBox
                        val visual = PdfOverlayTransform.computeVisualSize(
                            cropLeft = crop.lowerLeftX,
                            cropBottom = crop.lowerLeftY,
                            cropRight = crop.upperRightX,
                            cropTop = crop.upperRightY,
                            rotationDeg = importedPage.rotation
                        )
                        val overlayBytes = renderAnnotationOverlayPdf(
                            content = content,
                            pageWidthPt = page.widthPt,
                            pageHeightPt = page.heightPt,
                            targetWidthPt = visual.widthPt,
                            targetHeightPt = visual.heightPt
                        )
                        val overlayDoc = PDDocument.load(ByteArrayInputStream(overlayBytes), memSetting)
                        overlayDocs.add(overlayDoc)
                        val form = layerUtility.importPageAsForm(overlayDoc, 0)
                        val m = PdfOverlayTransform.computeOverlayMatrix(
                            cropLeft = crop.lowerLeftX,
                            cropBottom = crop.lowerLeftY,
                            cropRight = crop.upperRightX,
                            cropTop = crop.upperRightY,
                            rotationDeg = importedPage.rotation
                        )
                        PDPageContentStream(
                            outDoc,
                            importedPage,
                            PDPageContentStream.AppendMode.APPEND,
                            true,
                            true
                        ).use { cs ->
                            cs.saveGraphicsState()
                            cs.transform(Matrix(m.a, m.b, m.c, m.d, m.e, m.f))
                            cs.drawForm(form)
                            cs.restoreGraphicsState()
                        }
                    }
                } else {
                    // Mixed notebook: render inserted non-PDF NoteIt page cleanly as a standalone vector page
                    val standaloneBytes = renderNotePagePdf(page, content)
                    val standaloneDoc = PDDocument.load(ByteArrayInputStream(standaloneBytes), memSetting)
                    overlayDocs.add(standaloneDoc)
                    outDoc.importPage(standaloneDoc.getPage(0))
                }
            }
            if (!canContinue()) return false
            saveStarted.set(true)
            outDoc.save(outputStream)
            return true
        } finally {
            runCatching { outDoc.close() }
            overlayDocs.forEach { doc -> runCatching { doc.close() } }
            sourceDocs.values.forEach { doc -> runCatching { doc.close() } }
        }
    }

    private fun renderAnnotationOverlayPdf(
        content: PageContent,
        pageWidthPt: Float,
        pageHeightPt: Float,
        targetWidthPt: Float,
        targetHeightPt: Float
    ): ByteArray {
        val outW = ceil(targetWidthPt).toInt().coerceAtLeast(1)
        val outH = ceil(targetHeightPt).toInt().coerceAtLeast(1)
        val doc = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(outW, outH, 1).create()
            val pdfPage = doc.startPage(pageInfo)
            val canvas = pdfPage.canvas
            canvas.save()
            canvas.scale(targetWidthPt / pageWidthPt.coerceAtLeast(1f), targetHeightPt / pageHeightPt.coerceAtLeast(1f))
            // Transparent overlay with vector Path strokes (avoids API 34+ drawMesh OOM blowups).
            StrokeCanvasRenderer.renderPageContent(
                canvas = canvas,
                content = content,
                imageDir = repository.imageDir,
                isDarkPaper = false,
                useInkRenderer = false
            )
            canvas.restore()
            doc.finishPage(pdfPage)
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }

    private fun renderNotePagePdf(page: PageEntity, content: PageContent): ByteArray {
        val pdfW = (page.widthPt * 0.5f).toInt().coerceAtLeast(300)
        val pdfH = (page.heightPt * 0.5f).toInt().coerceAtLeast(300)
        val doc = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(pdfW, pdfH, 1).create()
            val pdfPage = doc.startPage(pageInfo)
            val canvas = pdfPage.canvas
            canvas.save()
            canvas.scale(pdfW / page.widthPt.coerceAtLeast(1f), pdfH / page.heightPt.coerceAtLeast(1f))
            val template = runCatching { PaperTemplate.valueOf(page.template) }
                .getOrDefault(PaperTemplate.RULED)
            PageTemplateRenderer.drawTemplate(
                canvas = canvas,
                width = page.widthPt,
                height = page.heightPt,
                template = template,
                paperColorHex = page.paperColorHex
            )
            val isDark = PaperColorPalette.isDarkPaper(page.paperColorHex)
            StrokeCanvasRenderer.renderPageContent(
                canvas = canvas,
                content = content,
                imageDir = repository.imageDir,
                isDarkPaper = isDark,
                useInkRenderer = false
            )
            canvas.restore()
            doc.finishPage(pdfPage)
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }

    private suspend fun exportWithAndroidPdfDocument(
        notebook: NotebookEntity,
        sortedPages: List<PageEntity>,
        outputStream: OutputStream,
        canContinue: () -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val doc = PdfDocument()
        try {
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
