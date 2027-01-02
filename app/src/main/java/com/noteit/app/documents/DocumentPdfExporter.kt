package com.noteit.app.documents

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.min

/**
 * RAM-safe paginated PDF exporter for typed [TextDocument]s.
 *
 * Uses Android's vector [PdfDocument] canvas, decodes image attachments bounded to 1200px in
 * RGB_565, and always recycles each bitmap immediately after drawing it.
 */
class DocumentPdfExporter(
    private val context: Context,
    private val store: DocumentStore
) {
    suspend fun exportToStream(
        document: TextDocument,
        outputStream: OutputStream,
        fontTag: String = ThemeTypefaces.currentFontTag
    ): Boolean =
        withContext(Dispatchers.IO) {
            val pdfDoc = PdfDocument()
            try {
                Renderer(pdfDoc, document, store, fontTag).render()
                pdfDoc.writeTo(outputStream)
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            } finally {
                pdfDoc.close()
            }
        }

    suspend fun exportToCacheFile(
        document: TextDocument,
        fontTag: String = ThemeTypefaces.currentFontTag
    ): File? = withContext(Dispatchers.IO) {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val fileName = PdfExportManager.suggestedPdfFileName(document.title, fallback = "document")
        val outFile = File(exportDir, fileName)
        val ok = try {
            BufferedOutputStream(outFile.outputStream()).use { exportToStream(document, it, fontTag) }
        } catch (ce: CancellationException) {
            outFile.delete()
            throw ce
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

    suspend fun exportToUri(
        document: TextDocument,
        uri: Uri,
        fontTag: String = ThemeTypefaces.currentFontTag
    ): Boolean =
        PdfExportManager.writeToUri(context, uri) { exportToStream(document, it, fontTag) }

    private class Renderer(
        private val pdfDoc: PdfDocument,
        private val document: TextDocument,
        private val store: DocumentStore,
        fontTag: String
    ) {
        private var pageNumber = 0
        private var currentPage: PdfDocument.Page? = null
        private var canvas: Canvas = Canvas()
        private var cursorY = MARGIN_TOP

        private val pageBgColor =
            colorArgb(document.background)?.let { tintOverWhite(it, 0.10f) } ?: WHITE
        private val coverColor = colorArgb(document.coverColor) ?: DEFAULT_BLUE
        private val sansTypeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
        private val sansBoldTypeface = ThemeTypefaces.resolve(Typeface.BOLD, fontTag)
        private val sansItalicTypeface = ThemeTypefaces.resolve(Typeface.ITALIC, fontTag)
        private var exportedBlocks: List<TextBlock> = emptyList()

        private val rectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = DIVIDER_COLOR
            strokeWidth = 0.75f
        }
        private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sansTypeface
            color = TEXT_PRIMARY
            textSize = BODY_TEXT_SIZE
        }
        private val checkPath = Path()
        private val trianglePath = Path()
        private val tempRect = RectF()
        private val drawBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        fun render() {
            startNewPage()
            drawHeader()

            val blocks = prepareBlocksForExport(document.blocks)
            exportedBlocks = blocks
            for (block in blocks) {
                renderBlock(block)
            }

            finishCurrentPage()
        }

        private fun startNewPage() {
            finishCurrentPage()
            pageNumber += 1
            val info = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            val page = pdfDoc.startPage(info)
            currentPage = page
            canvas = page.canvas
            rectPaint.color = pageBgColor
            canvas.drawRect(0f, 0f, PAGE_WIDTH.toFloat(), PAGE_HEIGHT.toFloat(), rectPaint)
            cursorY = MARGIN_TOP
        }

        private fun finishCurrentPage() {
            val page = currentPage ?: return
            pdfDoc.finishPage(page)
            currentPage = null
        }

        private fun ensureSpace(height: Float) {
            if (cursorY > MARGIN_TOP && cursorY + height > MAX_Y) {
                startNewPage()
            }
        }

        private fun drawHeader() {
            rectPaint.color = coverColor
            tempRect.set(MARGIN_X, cursorY, MARGIN_X + CONTENT_WIDTH, cursorY + COVER_HEIGHT)
            canvas.drawRoundRect(tempRect, COVER_RADIUS, COVER_RADIUS, rectPaint)
            cursorY += COVER_HEIGHT + 14f

            val title = document.title.ifBlank { "Untitled document" }
            val titlePaint = makeTextPaint(
                size = TITLE_TEXT_SIZE,
                color = TEXT_PRIMARY,
                bold = true
            )
            val titleLayout = buildStaticLayout(title, titlePaint, CONTENT_WIDTH.toInt())
            drawPaginatedLayout(
                layout = titleLayout,
                x = MARGIN_X,
                width = CONTENT_WIDTH,
                blockBgColor = null,
                leadingTopMargin = 0f,
                trailingBottomMargin = 10f
            )
            if (document.properties.isNotEmpty()) {
                val propText = document.properties.filter { it.key.isNotBlank() }
                    .joinToString("\n") { "${it.key}: ${it.value.ifBlank { "—" }}" }
                if (propText.isNotEmpty()) {
                    val propPaint = makeTextPaint(size = 9.5f, color = TEXT_MUTED, bold = false)
                    val propLayout = buildStaticLayout(propText, propPaint, (CONTENT_WIDTH - 16f).toInt(), lineSpacingMult = 1.3f)
                    drawPaginatedLayout(
                        layout = propLayout,
                        x = MARGIN_X + 8f,
                        width = CONTENT_WIDTH - 16f,
                        blockBgColor = CARD_BG,
                        blockBorderColor = CARD_BORDER,
                        bgLeft = MARGIN_X,
                        bgRight = MARGIN_X + CONTENT_WIDTH,
                        bgPadY = 6f,
                        leadingTopMargin = 0f,
                        trailingBottomMargin = 12f
                    )
                }
            }
        }

        private fun renderBlock(block: TextBlock) {
            val blockBg = colorArgb(block.background)?.let { tintOverWhite(it, 0.14f) }
            val blockBorder = if (blockBg != null) {
                colorArgb(block.background)?.let { tintOverWhite(it, 0.30f) } ?: CARD_BORDER
            } else null

            when (block.kind) {
                TextBlockKind.H1 -> renderTextBlock(block, 20f, bold = true, topGap = 12f, bottomGap = 6f, blockBg = blockBg, blockBorder = blockBorder)
                TextBlockKind.H2 -> renderTextBlock(block, 16.5f, bold = true, topGap = 10f, bottomGap = 5f, blockBg = blockBg, blockBorder = blockBorder)
                TextBlockKind.H3 -> renderTextBlock(block, 13.5f, bold = true, topGap = 8f, bottomGap = 4f, blockBg = blockBg, blockBorder = blockBorder)
                TextBlockKind.TEXT -> renderTextBlock(block, BODY_TEXT_SIZE, bold = false, topGap = 2f, bottomGap = 5f, blockBg = blockBg, blockBorder = blockBorder)
                TextBlockKind.BULLET -> renderListBlock(
                    block = block,
                    prefixWidth = 14f,
                    blockBg = blockBg,
                    blockBorder = blockBorder
                ) { x, y ->
                    markerPaint.textSize = BODY_TEXT_SIZE
                    markerPaint.color = colorArgb(block.textColor) ?: TEXT_PRIMARY
                    canvas.drawText(TextEditing.bulletSymbol(block.depth), x + 3f, y + BODY_TEXT_SIZE * 0.95f, markerPaint)
                }
                TextBlockKind.NUMBER -> renderListBlock(
                    block = block,
                    prefixWidth = 22f,
                    blockBg = blockBg,
                    blockBorder = blockBorder
                ) { x, y ->
                    markerPaint.textSize = BODY_TEXT_SIZE
                    markerPaint.color = colorArgb(block.textColor) ?: TEXT_PRIMARY
                    val label = "${TextEditing.number(exportedBlocks, block.id)}."
                    canvas.drawText(label, x, y + BODY_TEXT_SIZE * 0.95f, markerPaint)
                }
                TextBlockKind.TODO -> renderListBlock(
                    block = block,
                    prefixWidth = 16f,
                    strikeThrough = block.checked,
                    overrideTextColor = if (block.checked) TEXT_MUTED else null,
                    blockBg = blockBg,
                    blockBorder = blockBorder
                ) { x, y ->
                    drawCheckbox(x, y + 2.5f, block.checked)
                }
                TextBlockKind.TOGGLE -> renderListBlock(
                    block = block,
                    prefixWidth = 14f,
                    blockBg = blockBg,
                    blockBorder = blockBorder
                ) { x, y ->
                    drawToggleTriangle(x + 2f, y + 4f, collapsed = false)
                }
                TextBlockKind.DIVIDER -> {
                    ensureSpace(16f)
                    val lineY = cursorY + 8f
                    canvas.drawLine(MARGIN_X, lineY, MARGIN_X + CONTENT_WIDTH, lineY, linePaint)
                    cursorY += 16f
                }
                TextBlockKind.TOC -> renderTocBlock(block)
                TextBlockKind.IMAGE -> renderImageBlock(block, blockBg, blockBorder)
                TextBlockKind.AUDIO -> renderAudioBlock(block)
                TextBlockKind.QUOTE -> renderQuoteBlock(block)
                TextBlockKind.CALLOUT -> renderCalloutBlock(block)
                TextBlockKind.CODE -> renderCodeBlock(block)
                TextBlockKind.TABLE -> Unit
                TextBlockKind.PDF -> renderPdfCardBlock(block)
                TextBlockKind.COLUMNS_2, TextBlockKind.COLUMNS_3 -> renderColumnsBlock(block)
            }
        }

        private fun renderTextBlock(
            block: TextBlock,
            fontSize: Float,
            bold: Boolean,
            topGap: Float,
            bottomGap: Float,
            blockBg: Int?,
            blockBorder: Int?
        ) {
            if (block.text.isEmpty() && block.kind == TextBlockKind.TEXT) {
                if (cursorY > MARGIN_TOP && cursorY + 10f <= MAX_Y) {
                    cursorY += 10f
                }
                return
            }
            val indent = computeIndent(block.depth)
            val padX = if (blockBg != null) 7f else 0f
            val textWidth = (CONTENT_WIDTH - indent - padX * 2f).coerceAtLeast(MIN_USABLE_WIDTH)
            val textColor = colorArgb(block.textColor) ?: TEXT_PRIMARY
            val paint = makeTextPaint(size = fontSize, color = textColor, bold = bold)
            val spanned = buildSpannedText(block.text, block.spans)
            val align = when (block.alignment) {
                "center" -> Layout.Alignment.ALIGN_CENTER
                "right" -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            val layout = buildStaticLayout(spanned, paint, textWidth.toInt(), alignment = align, lineSpacingMult = 1.28f)
            drawPaginatedLayout(
                layout = layout,
                x = MARGIN_X + indent + padX,
                width = textWidth,
                blockBgColor = blockBg,
                blockBorderColor = blockBorder,
                bgPadX = padX,
                bgPadY = if (blockBg != null) 4f else 0f,
                leadingTopMargin = topGap,
                trailingBottomMargin = bottomGap
            )
        }

        private fun renderListBlock(
            block: TextBlock,
            prefixWidth: Float,
            strikeThrough: Boolean = false,
            overrideTextColor: Int? = null,
            blockBg: Int?,
            blockBorder: Int?,
            drawMarker: (x: Float, y: Float) -> Unit
        ) {
            val indent = computeIndent(block.depth)
            val padX = if (blockBg != null) 7f else 0f
            val markerX = MARGIN_X + indent + padX
            val textX = markerX + prefixWidth
            val textWidth = (CONTENT_WIDTH - indent - padX * 2f - prefixWidth).coerceAtLeast(140f)
            val textColor = overrideTextColor ?: colorArgb(block.textColor) ?: TEXT_PRIMARY
            val paint = makeTextPaint(size = BODY_TEXT_SIZE, color = textColor, bold = false).apply {
                isStrikeThruText = strikeThrough
            }
            val spanned = buildSpannedText(block.text, block.spans)
            val align = when (block.alignment) {
                "center" -> Layout.Alignment.ALIGN_CENTER
                "right" -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            val layout = buildStaticLayout(spanned, paint, textWidth.toInt(), alignment = align, lineSpacingMult = 1.28f)
            drawPaginatedLayout(
                layout = layout,
                x = textX,
                width = textWidth,
                blockBgColor = blockBg,
                blockBorderColor = blockBorder,
                bgLeft = MARGIN_X + indent,
                bgRight = MARGIN_X + CONTENT_WIDTH,
                bgPadY = if (blockBg != null) 3f else 0f,
                leadingTopMargin = 2f,
                trailingBottomMargin = 4f,
                firstSlicePrefix = { y -> drawMarker(markerX, y) }
            )
        }

        private fun drawCheckbox(x: Float, y: Float, checked: Boolean) {
            tempRect.set(x, y, x + 10f, y + 10f)
            if (checked) {
                rectPaint.color = DEFAULT_BLUE
                canvas.drawRoundRect(tempRect, 2f, 2f, rectPaint)
                strokePaint.color = WHITE
                strokePaint.strokeWidth = 1.4f
                strokePaint.strokeCap = Paint.Cap.ROUND
                strokePaint.strokeJoin = Paint.Join.ROUND
                checkPath.reset()
                checkPath.moveTo(x + 2.2f, y + 5.2f)
                checkPath.lineTo(x + 4.3f, y + 7.4f)
                checkPath.lineTo(x + 7.8f, y + 2.8f)
                canvas.drawPath(checkPath, strokePaint)
            } else {
                strokePaint.color = CHECKBOX_BORDER
                strokePaint.strokeWidth = 1f
                canvas.drawRoundRect(tempRect, 2f, 2f, strokePaint)
            }
        }

        private fun drawToggleTriangle(x: Float, y: Float, collapsed: Boolean) {
            rectPaint.color = TEXT_MUTED
            trianglePath.reset()
            if (collapsed) {
                trianglePath.moveTo(x + 1f, y)
                trianglePath.lineTo(x + 7f, y + 3.5f)
                trianglePath.lineTo(x + 1f, y + 7f)
            } else {
                trianglePath.moveTo(x, y + 1.5f)
                trianglePath.lineTo(x + 7f, y + 1.5f)
                trianglePath.lineTo(x + 3.5f, y + 7f)
            }
            trianglePath.close()
            canvas.drawPath(trianglePath, rectPaint)
        }

        private fun renderTocBlock(block: TextBlock) {
            val headings = document.blocks.filter {
                it.kind == TextBlockKind.H1 || it.kind == TextBlockKind.H2 || it.kind == TextBlockKind.H3
            }
            val indent = computeIndent(block.depth)
            val cardLeft = MARGIN_X + indent
            val cardRight = MARGIN_X + CONTENT_WIDTH
            val innerWidth = (cardRight - cardLeft - 20f).coerceAtLeast(140f)
            val sb = SpannableStringBuilder()
            val header = "Table of contents"
            sb.append(header)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, header.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (headings.isEmpty()) {
                sb.append("\nNo headings")
            } else {
                for (heading in headings) {
                    val prefix = when (heading.kind) {
                        TextBlockKind.H1 -> ""
                        TextBlockKind.H2 -> "    "
                        else -> "        "
                    }
                    sb.append("\n").append(prefix).append(heading.text.ifBlank { "Untitled heading" })
                }
            }
            val paint = makeTextPaint(size = 10.5f, color = TEXT_PRIMARY, bold = false)
            val layout = buildStaticLayout(sb, paint, innerWidth.toInt(), lineSpacingMult = 1.35f)
            drawPaginatedLayout(
                layout = layout,
                x = cardLeft + 10f,
                width = innerWidth,
                blockBgColor = CARD_BG,
                blockBorderColor = CARD_BORDER,
                bgLeft = cardLeft,
                bgRight = cardRight,
                bgPadY = 8f,
                leadingTopMargin = 6f,
                trailingBottomMargin = 8f
            )
        }

        private fun renderImageBlock(block: TextBlock, blockBg: Int?, blockBorder: Int?) {
            val indent = computeIndent(block.depth)
            val usableWidth = (CONTENT_WIDTH - indent).coerceAtLeast(MIN_USABLE_WIDTH)
            val attachmentName = block.attachment
            if (attachmentName != null) {
                val imgFile = runCatching { store.attachment(attachmentName) }.getOrNull()
                if (imgFile != null && imgFile.exists()) {
                    var bitmap: Bitmap? = null
                    try {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(imgFile.absolutePath, bounds)
                        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                            var sample = 1
                            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_IMAGE_DECODE_PX) {
                                sample *= 2
                            }
                            val decodeOpts = BitmapFactory.Options().apply {
                                inSampleSize = sample
                                inPreferredConfig = Bitmap.Config.ARGB_8888
                            }
                            val decoded = BitmapFactory.decodeFile(imgFile.absolutePath, decodeOpts)
                            bitmap = decoded?.let { applyExifOrientation(imgFile, it) }
                            val bmp = bitmap
                            if (bmp != null && !bmp.isRecycled) {
                                val (drawW, drawH) = computeImageDrawSize(
                                    bmp.width,
                                    bmp.height,
                                    (usableWidth - 16f).coerceAtLeast(1f),
                                    MAX_IMAGE_DRAW_HEIGHT
                                )
                                if (drawW > 0f && drawH > 0f) {
                                    ensureSpace(drawH + 14f)
                                    val left = MARGIN_X + indent + (usableWidth - drawW) * 0.5f
                                    if (blockBg != null) {
                                        drawCard(
                                            left - 6f,
                                            cursorY,
                                            left + drawW + 6f,
                                            cursorY + drawH + 8f,
                                            blockBg,
                                            blockBorder ?: CARD_BORDER
                                        )
                                    }
                                    tempRect.set(left, cursorY + 4f, left + drawW, cursorY + 4f + drawH)
                                    canvas.drawBitmap(bmp, null, tempRect, drawBitmapPaint)
                                    cursorY += drawH + 10f
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        // Skip unreadable/corrupt image without failing the whole document export.
                    } finally {
                        bitmap?.recycle()
                    }
                }
            }
            if (block.text.isNotBlank()) {
                val captionPaint = makeTextPaint(size = 10f, color = TEXT_MUTED, bold = false)
                val captionLayout = buildStaticLayout(
                    block.text,
                    captionPaint,
                    usableWidth.toInt(),
                    alignment = Layout.Alignment.ALIGN_CENTER,
                    lineSpacingMult = 1.25f
                )
                drawPaginatedLayout(
                    layout = captionLayout,
                    x = MARGIN_X + indent,
                    width = usableWidth,
                    blockBgColor = null,
                    leadingTopMargin = 0f,
                    trailingBottomMargin = 8f
                )
            }
        }

        private fun applyExifOrientation(file: File, source: Bitmap): Bitmap {
            val orientation = runCatching {
                android.media.ExifInterface(file.absolutePath).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
            val matrix = android.graphics.Matrix()
            when (orientation) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f); matrix.postScale(-1f, 1f)
                }
                android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f); matrix.postScale(-1f, 1f)
                }
                else -> return source
            }
            return try {
                val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
                if (rotated !== source) source.recycle()
                rotated
            } catch (_: Throwable) {
                source
            }
        }

        private fun renderQuoteBlock(block: TextBlock) {
            val indent = computeIndent(block.depth)
            val left = MARGIN_X + indent
            val textWidth = (CONTENT_WIDTH - indent - 12f).coerceAtLeast(140f)
            val paint = makeTextPaint(size = BODY_TEXT_SIZE, color = TEXT_MUTED, bold = false).apply {
                typeface = sansItalicTypeface
            }
            val layout = buildStaticLayout(buildSpannedText(block.text, block.spans), paint, textWidth.toInt(), lineSpacingMult = 1.3f)
            drawPaginatedLayout(
                layout = layout,
                x = left + 10f,
                width = textWidth,
                blockBgColor = null,
                leadingTopMargin = 2f,
                trailingBottomMargin = 6f,
                onSliceDrawn = { top, bottom ->
                    rectPaint.color = DEFAULT_BLUE
                    canvas.drawRect(left, top, left + 2.5f, bottom, rectPaint)
                }
            )
        }

        private fun renderCalloutBlock(block: TextBlock) {
            val indent = computeIndent(block.depth)
            val cardLeft = MARGIN_X + indent
            val cardRight = MARGIN_X + CONTENT_WIDTH
            val innerWidth = (cardRight - cardLeft - 20f).coerceAtLeast(140f)
            val paint = makeTextPaint(size = BODY_TEXT_SIZE, color = TEXT_PRIMARY, bold = false)
            val layout = buildStaticLayout(buildSpannedText(block.text, block.spans), paint, innerWidth.toInt(), lineSpacingMult = 1.3f)
            drawPaginatedLayout(
                layout = layout,
                x = cardLeft + 10f,
                width = innerWidth,
                blockBgColor = tintOverWhite(DEFAULT_BLUE, 0.08f),
                blockBorderColor = tintOverWhite(DEFAULT_BLUE, 0.35f),
                bgLeft = cardLeft,
                bgRight = cardRight,
                bgPadY = 7f,
                leadingTopMargin = 4f,
                trailingBottomMargin = 7f
            )
        }

        private fun renderCodeBlock(block: TextBlock) {
            val indent = computeIndent(block.depth)
            val cardLeft = MARGIN_X + indent
            val cardRight = MARGIN_X + CONTENT_WIDTH
            val innerWidth = (cardRight - cardLeft - 18f).coerceAtLeast(140f)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 9.5f
                color = TEXT_PRIMARY
                typeface = Typeface.MONOSPACE
            }
            val layout = buildStaticLayout(block.text, paint, innerWidth.toInt(), lineSpacingMult = 1.35f)
            drawPaginatedLayout(
                layout = layout,
                x = cardLeft + 9f,
                width = innerWidth,
                blockBgColor = AUDIO_BG,
                blockBorderColor = CARD_BORDER,
                bgLeft = cardLeft,
                bgRight = cardRight,
                bgPadY = 7f,
                leadingTopMargin = 4f,
                trailingBottomMargin = 7f
            )
        }

        private fun renderPdfCardBlock(block: TextBlock) {
            val cardLeft = MARGIN_X + computeIndent(block.depth)
            val cardRight = MARGIN_X + CONTENT_WIDTH
            val label = block.text.ifBlank { block.attachment ?: "PDF attachment" }
            val pageInfo = if (block.pdfPageCount == 1) "1 page" else "${block.pdfPageCount} pages"
            val summary = "PDF • $label ($pageInfo)"
            val paint = makeTextPaint(size = 10.5f, color = TEXT_PRIMARY, bold = true)
            val layout = buildStaticLayout(summary, paint, (cardRight - cardLeft - 20f).toInt().coerceAtLeast(100), lineSpacingMult = 1.25f)
            drawPaginatedLayout(
                layout = layout,
                x = cardLeft + 10f,
                width = cardRight - cardLeft - 20f,
                blockBgColor = CARD_BG,
                blockBorderColor = CARD_BORDER,
                bgLeft = cardLeft,
                bgRight = cardRight,
                bgPadY = 8f,
                leadingTopMargin = 4f,
                trailingBottomMargin = 7f
            )
        }

        private fun renderAudioBlock(block: TextBlock) {
            val indent = computeIndent(block.depth)
            val cardLeft = MARGIN_X + indent
            val cardRight = MARGIN_X + CONTENT_WIDTH
            val innerWidth = (cardRight - cardLeft - 20f).coerceAtLeast(140f)
            val label = if (block.attachment != null) {
                "Audio recording • ${formatDuration(block.durationMs)}"
            } else {
                "Audio recording"
            }
            val fullText = if (block.text.isNotBlank()) "$label\n${block.text}" else label
            val sb = SpannableStringBuilder(fullText)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (block.text.isNotBlank()) {
                sb.setSpan(
                    ForegroundColorSpan(TEXT_MUTED),
                    label.length + 1,
                    fullText.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val paint = makeTextPaint(size = 10.5f, color = TEXT_PRIMARY, bold = false)
            val layout = buildStaticLayout(sb, paint, innerWidth.toInt(), lineSpacingMult = 1.3f)
            drawPaginatedLayout(
                layout = layout,
                x = cardLeft + 10f,
                width = innerWidth,
                blockBgColor = AUDIO_BG,
                blockBorderColor = AUDIO_BORDER,
                bgLeft = cardLeft,
                bgRight = cardRight,
                bgPadY = 7f,
                leadingTopMargin = 4f,
                trailingBottomMargin = 7f
            )
        }

        private fun renderColumnsBlock(block: TextBlock) {
            val count = TextEditing.columnCount(block.kind)
            if (count <= 0) return
            val weights = TextEditing.normalizeColumnWeights(block.columnWeights, count)
            val texts = TextEditing.normalizeColumnTexts(block.columns, count)
            val indent = computeIndent(block.depth)
            val totalWidth = (CONTENT_WIDTH - indent).coerceAtLeast(MIN_USABLE_WIDTH)
            val gutter = 10f
            val cellPadX = 7f
            val cellPadY = 7f
            val available = (totalWidth - gutter * (count - 1)).coerceAtLeast(count * 40f)

            val colLefts = FloatArray(count)
            val colWidths = FloatArray(count)
            val layouts = arrayOfNulls<StaticLayout>(count)
            var xCursor = MARGIN_X + indent
            for (i in 0 until count) {
                val w = available * weights[i]
                colLefts[i] = xCursor
                colWidths[i] = w
                val innerW = (w - cellPadX * 2f).coerceAtLeast(24f).toInt()
                val text = texts[i]
                val spans = block.columnSpans.getOrElse(i) { emptyList() }
                val paint = makeTextPaint(
                    size = 10.5f,
                    color = colorArgb(block.textColor) ?: TEXT_PRIMARY,
                    bold = false
                )
                layouts[i] = buildStaticLayout(buildSpannedText(text, spans), paint, innerW, lineSpacingMult = 1.28f)
                xCursor += w + gutter
            }

            cursorY += 4f
            val lineOffsets = IntArray(count)
            var hasMore = layouts.any { it != null && it.lineCount > 0 }
            if (!hasMore) {
                ensureSpace(cellPadY * 2f + 16f)
                for (i in 0 until count) {
                    drawCard(colLefts[i], cursorY, colLefts[i] + colWidths[i], cursorY + cellPadY * 2f + 16f, CARD_BG, CARD_BORDER)
                }
                cursorY += cellPadY * 2f + 22f
                return
            }

            while (hasMore) {
                var remainingSpace = MAX_Y - cursorY - cellPadY * 2f
                if (remainingSpace < 20f && cursorY > MARGIN_TOP) {
                    startNewPage()
                    remainingSpace = MAX_Y - cursorY - cellPadY * 2f
                }

                val sliceEnds = IntArray(count)
                var sliceHeight = 0f
                var advancedAny = false
                for (i in 0 until count) {
                    val layout = layouts[i] ?: continue
                    val startLine = lineOffsets[i]
                    if (startLine >= layout.lineCount) {
                        sliceEnds[i] = startLine
                        continue
                    }
                    val sliceTopPx = layout.getLineTop(startLine).toFloat()
                    var endLine = startLine
                    while (endLine < layout.lineCount) {
                        val bottomPx = layout.getLineBottom(endLine).toFloat()
                        if (endLine > startLine && bottomPx - sliceTopPx > remainingSpace) break
                        endLine++
                    }
                    if (endLine == startLine) endLine = startLine + 1
                    sliceEnds[i] = endLine
                    val h = (layout.getLineBottom(endLine - 1) - sliceTopPx).coerceAtLeast(0f)
                    if (h > sliceHeight) sliceHeight = h
                    advancedAny = true
                }
                if (!advancedAny) break

                val cardBottom = cursorY + sliceHeight + cellPadY * 2f
                for (i in 0 until count) {
                    drawCard(colLefts[i], cursorY, colLefts[i] + colWidths[i], cardBottom, CARD_BG, CARD_BORDER)
                    val layout = layouts[i] ?: continue
                    val startLine = lineOffsets[i]
                    val endLine = sliceEnds[i]
                    if (startLine < endLine) {
                        val sliceTopPx = layout.getLineTop(startLine).toFloat()
                        val sliceBottomPx = layout.getLineBottom(endLine - 1).toFloat()
                        canvas.save()
                        canvas.clipRect(
                            colLefts[i] + cellPadX,
                            cursorY + cellPadY,
                            colLefts[i] + colWidths[i] - cellPadX,
                            cursorY + cellPadY + (sliceBottomPx - sliceTopPx)
                        )
                        canvas.translate(colLefts[i] + cellPadX, cursorY + cellPadY - sliceTopPx)
                        layout.draw(canvas)
                        canvas.restore()
                        lineOffsets[i] = endLine
                    }
                }

                cursorY = cardBottom + 4f
                hasMore = (0 until count).any { i ->
                    val layout = layouts[i]
                    layout != null && lineOffsets[i] < layout.lineCount
                }
                if (hasMore) {
                    startNewPage()
                }
            }
            cursorY += 4f
        }

        private fun drawPaginatedLayout(
            layout: StaticLayout,
            x: Float,
            width: Float,
            blockBgColor: Int?,
            blockBorderColor: Int? = CARD_BORDER,
            bgLeft: Float = x,
            bgRight: Float = x + width,
            bgPadX: Float = 0f,
            bgPadY: Float = 0f,
            leadingTopMargin: Float = 0f,
            trailingBottomMargin: Float = 0f,
            firstSlicePrefix: ((y: Float) -> Unit)? = null,
            onSliceDrawn: ((sliceTop: Float, sliceBottom: Float) -> Unit)? = null
        ) {
            if (layout.lineCount == 0) return
            cursorY += leadingTopMargin
            var startLine = 0
            var isFirstSlice = true
            while (startLine < layout.lineCount) {
                var available = MAX_Y - cursorY - bgPadY * 2f
                val firstLineHeight = (layout.getLineBottom(startLine) - layout.getLineTop(startLine)).toFloat()
                if (available < firstLineHeight && cursorY > MARGIN_TOP) {
                    startNewPage()
                    available = MAX_Y - cursorY - bgPadY * 2f
                }

                val sliceTopPx = layout.getLineTop(startLine).toFloat()
                var endLine = startLine
                while (endLine < layout.lineCount) {
                    val bottomPx = layout.getLineBottom(endLine).toFloat()
                    if (endLine > startLine && bottomPx - sliceTopPx > available) break
                    endLine++
                }
                if (endLine == startLine) endLine = startLine + 1
                val sliceHeight = (layout.getLineBottom(endLine - 1) - sliceTopPx).coerceAtLeast(0f)

                if (blockBgColor != null) {
                    drawCard(
                        bgLeft - bgPadX,
                        cursorY,
                        bgRight + bgPadX,
                        cursorY + sliceHeight + bgPadY * 2f,
                        blockBgColor,
                        blockBorderColor ?: CARD_BORDER
                    )
                }

                val contentTop = cursorY + bgPadY
                if (isFirstSlice && firstSlicePrefix != null) {
                    firstSlicePrefix(contentTop)
                }
                onSliceDrawn?.invoke(contentTop, contentTop + sliceHeight)

                canvas.save()
                canvas.clipRect(x - 1f, contentTop, x + width + 1f, contentTop + sliceHeight)
                canvas.translate(x, contentTop - sliceTopPx)
                layout.draw(canvas)
                canvas.restore()

                cursorY += sliceHeight + bgPadY * 2f
                startLine = endLine
                isFirstSlice = false
                if (startLine < layout.lineCount) {
                    startNewPage()
                }
            }
            cursorY += trailingBottomMargin
        }

        private fun drawCard(left: Float, top: Float, right: Float, bottom: Float, fillColor: Int, borderColor: Int) {
            tempRect.set(left, top, right, bottom)
            rectPaint.color = fillColor
            canvas.drawRoundRect(tempRect, CARD_RADIUS, CARD_RADIUS, rectPaint)
            strokePaint.color = borderColor
            strokePaint.strokeWidth = 0.75f
            canvas.drawRoundRect(tempRect, CARD_RADIUS, CARD_RADIUS, strokePaint)
        }

        private fun makeTextPaint(size: Float, color: Int, bold: Boolean): TextPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                this.color = color
                typeface = if (bold) sansBoldTypeface else sansTypeface
            }

        private fun buildSpannedText(text: String, spans: List<InlineSpan>): CharSequence {
            if (text.isEmpty() || spans.isEmpty()) return text
            val normalized = RichText.normalize(spans, text.length)
            if (normalized.isEmpty()) return text
            val builder = SpannableStringBuilder(text)
            for (span in normalized) {
                val style = when {
                    span.bold && span.italic -> Typeface.BOLD_ITALIC
                    span.bold -> Typeface.BOLD
                    span.italic -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                }
                if (style != Typeface.NORMAL) {
                    builder.setSpan(StyleSpan(style), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val isLink = !span.linkUrl.isNullOrBlank() || !span.linkedDocId.isNullOrBlank()
                val fg = colorArgb(span.color)
                if (fg != null || isLink) {
                    builder.setSpan(ForegroundColorSpan(fg ?: DEFAULT_BLUE), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (span.underline || isLink) {
                    builder.setSpan(UnderlineSpan(), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (span.strikethrough) {
                    builder.setSpan(StrikethroughSpan(), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (span.code) {
                    builder.setSpan(TypefaceSpan("monospace"), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (span.highlight == null) {
                        builder.setSpan(BackgroundColorSpan(AUDIO_BG), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                colorArgb(span.highlight)?.let { hlArgb ->
                    builder.setSpan(BackgroundColorSpan(tintOverWhite(hlArgb, 0.25f)), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            return builder
        }

        private fun buildStaticLayout(
            text: CharSequence,
            paint: TextPaint,
            width: Int,
            alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
            lineSpacingMult: Float = 1.2f
        ): StaticLayout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .setAlignment(alignment)
            .setLineSpacing(0f, lineSpacingMult)
            .setIncludePad(false)
            .build()

        private fun computeIndent(depth: Int): Float {
            val raw = depth.coerceAtLeast(0) * INDENT_STEP
            return raw.coerceAtMost((CONTENT_WIDTH - MIN_USABLE_WIDTH).coerceAtLeast(0f))
        }
    }

    companion object {
        const val PAGE_WIDTH = 595
        const val PAGE_HEIGHT = 842
        const val MARGIN_X = 44f
        const val MARGIN_TOP = 48f
        const val MARGIN_BOTTOM = 48f
        const val CONTENT_WIDTH = PAGE_WIDTH - MARGIN_X * 2f
        const val MAX_Y = PAGE_HEIGHT - MARGIN_BOTTOM

        private const val COVER_HEIGHT = 52f
        private const val COVER_RADIUS = 10f
        private const val CARD_RADIUS = 6f
        private const val TITLE_TEXT_SIZE = 24f
        private const val BODY_TEXT_SIZE = 11.5f
        private const val INDENT_STEP = 14f
        private const val MIN_USABLE_WIDTH = 160f
        private const val MAX_IMAGE_DECODE_PX = 1200
        private const val MAX_IMAGE_DRAW_HEIGHT = 320f

        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val DEFAULT_BLUE = 0xFF397BC4.toInt()
        private const val TEXT_PRIMARY = 0xFF1E293B.toInt()
        private const val TEXT_MUTED = 0xFF64748B.toInt()
        private const val DIVIDER_COLOR = 0xFFCBD5E1.toInt()
        private const val CHECKBOX_BORDER = 0xFF94A3B8.toInt()
        private const val CARD_BG = 0xFFF8FAFC.toInt()
        private const val CARD_BORDER = 0xFFE2E8F0.toInt()
        private const val AUDIO_BG = 0xFFF1F5F9.toInt()
        private const val AUDIO_BORDER = 0xFFCBD5E1.toInt()

        fun prepareBlocksForExport(blocks: List<TextBlock>): List<TextBlock> {
            val exportable = blocks.filterNot { it.kind == TextBlockKind.TABLE }
            return if (exportable.size > 1 && TextEditing.isTrailingBlankTextBlock(exportable.last())) {
                exportable.dropLast(1)
            } else {
                exportable
            }
        }

        fun colorArgb(name: String?): Int? = when (name) {
            "gray" -> 0xFF64748B.toInt()
            "brown" -> 0xFF966B4B.toInt()
            "orange" -> 0xFFD66B19.toInt()
            "yellow" -> 0xFFC39511.toInt()
            "green" -> 0xFF31845B.toInt()
            "blue" -> 0xFF397BC4.toInt()
            "purple" -> 0xFF9062BC.toInt()
            "pink" -> 0xFFC65E95.toInt()
            "red" -> 0xFFCA5454.toInt()
            else -> null
        }

        fun tintOverWhite(argb: Int, alpha: Float): Int {
            val a = alpha.coerceIn(0f, 1f)
            val inv = 1f - a
            val r = ((((argb ushr 16) and 0xFF) * a) + (255f * inv)).toInt().coerceIn(0, 255)
            val g = ((((argb ushr 8) and 0xFF) * a) + (255f * inv)).toInt().coerceIn(0, 255)
            val b = (((argb and 0xFF) * a) + (255f * inv)).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        fun formatDuration(durationMs: Long): String {
            val sec = durationMs.coerceAtLeast(0L) / 1000L
            return "${sec / 60L}:${(sec % 60L).toString().padStart(2, '0')}"
        }

        fun computeImageDrawSize(srcW: Int, srcH: Int, maxW: Float, maxH: Float): Pair<Float, Float> {
            if (srcW <= 0 || srcH <= 0 || maxW <= 0f || maxH <= 0f) return 0f to 0f
            val scale = min(1f, min(maxW / srcW.toFloat(), maxH / srcH.toFloat()))
            return (srcW * scale).coerceAtMost(maxW) to (srcH * scale).coerceAtMost(maxH)
        }
    }
}
