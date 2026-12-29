package com.noteit.app.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.ui.theme.ThemeTypefaces

object PageTemplateRenderer {

    private class PalettePaints(isDark: Boolean) {
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(48, 203, 213, 225) else Color.argb(65, 100, 116, 139)
            strokeWidth = 1.6f
            style = Paint.Style.STROKE
        }
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(72, 248, 113, 113) else Color.argb(90, 239, 68, 68)
            strokeWidth = 2.2f
            style = Paint.Style.STROKE
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(82, 203, 213, 225) else Color.argb(96, 100, 116, 139)
            strokeWidth = 5.2f
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.FILL_AND_STROKE
        }
        val thickLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(90, 148, 163, 184) else Color.argb(120, 71, 85, 105)
            strokeWidth = 2.8f
            style = Paint.Style.STROKE
        }
        val labelColor = if (isDark) Color.argb(110, 148, 163, 184) else Color.argb(120, 100, 116, 139)
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(110, 148, 163, 184) else Color.argb(135, 71, 85, 105)
            strokeWidth = 2.6f
            style = Paint.Style.STROKE
        }
    }

    private val lightPaints by lazy { PalettePaints(isDark = false) }
    private val darkPaints by lazy { PalettePaints(isDark = true) }

    // Per-thread scratch objects avoid both heap churn on the Main thread and race conditions during PDF export.
    private val scratchBgPaint = ThreadLocal.withInitial {
        Paint().apply { style = Paint.Style.FILL }
    }
    private val scratchLabelPaint = ThreadLocal.withInitial {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f }
    }
    private val scratchTitlePaint = ThreadLocal.withInitial {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f }
    }
    private val scratchRect = ThreadLocal.withInitial { RectF() }

    private val dotGridLock = Any()
    private var cachedDotW = -1
    private var cachedDotH = -1
    private var cachedDotPoints: FloatArray = FloatArray(0)

    private fun getOrBuildDotGrid(width: Float, height: Float): FloatArray {
        val wKey = width.toInt()
        val hKey = height.toInt()
        synchronized(dotGridLock) {
            if (cachedDotW == wKey && cachedDotH == hKey && cachedDotPoints.isNotEmpty()) {
                return cachedDotPoints
            }
            val step = 48f
            val cols = ((width - step) / step).toInt().coerceAtLeast(0) + if (step < width) 1 else 0
            val rows = ((height - step) / step).toInt().coerceAtLeast(0) + if (step < height) 1 else 0
            val pts = FloatArray((cols * rows * 2).coerceAtLeast(0))
            var idx = 0
            var y = step
            while (y < height && idx + 1 < pts.size) {
                var x = step
                while (x < width && idx + 1 < pts.size) {
                    pts[idx++] = x
                    pts[idx++] = y
                    x += step
                }
                y += step
            }
            val exact = if (idx == pts.size) pts else pts.copyOf(idx)
            cachedDotW = wKey
            cachedDotH = hKey
            cachedDotPoints = exact
            return exact
        }
    }

    fun drawTemplate(
        canvas: Canvas,
        width: Float,
        height: Float,
        template: PaperTemplate,
        paperColorHex: String,
        fontTag: String = ThemeTypefaces.currentFontTag
    ) {
        val resolvedHex = PaperColorPalette.normalizePaperColorHex(paperColorHex)
        val bgColor = runCatching { Color.parseColor(resolvedHex) }.getOrDefault(Color.WHITE)
        val isDark = PaperColorPalette.isDarkPaper(resolvedHex)
        val paints = if (isDark) darkPaints else lightPaints

        val bgPaint = scratchBgPaint.get()!!
        bgPaint.color = bgColor
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        when (template) {
            PaperTemplate.BLANK -> Unit

            PaperTemplate.RULED -> {
                val topMargin = PaperRuling.RULED.first
                val bottomMargin = PaperRuling.RULED.bottom
                val spacing = PaperRuling.RULED.step
                var y = topMargin
                while (y <= height - bottomMargin) {
                    canvas.drawLine(0f, y, width, y, paints.linePaint)
                    y += spacing
                }
                // Classic red left margin
                canvas.drawLine(118f, 0f, 118f, height, paints.accentPaint)
            }

            PaperTemplate.GRID -> {
                val step = PaperRuling.GRID.step
                var x = step
                while (x < width) {
                    canvas.drawLine(x, 0f, x, height, paints.linePaint)
                    x += step
                }
                var y = step
                while (y < height) {
                    canvas.drawLine(0f, y, width, y, paints.linePaint)
                    y += step
                }
            }

            PaperTemplate.DOTTED -> {
                val pts = getOrBuildDotGrid(width, height)
                if (pts.isNotEmpty()) {
                    canvas.drawPoints(pts, paints.dotPaint)
                }
            }

            PaperTemplate.CORNELL -> {
                val headerY = 155f
                val cueX = width * 0.24f
                val summaryY = height - 255f

                canvas.drawLine(40f, headerY, width - 40f, headerY, paints.thickLinePaint)
                canvas.drawLine(cueX, headerY, cueX, summaryY, paints.thickLinePaint)
                canvas.drawLine(40f, summaryY, width - 40f, summaryY, paints.thickLinePaint)

                // Ruled lines inside notes area
                var y = headerY + 52f
                while (y < summaryY - 12f) {
                    canvas.drawLine(cueX + 18f, y, width - 48f, y, paints.linePaint)
                    y += 52f
                }

                // Subtle labels
                val labelPaint = scratchLabelPaint.get()!!.apply {
                    color = paints.labelColor
                    typeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
                }
                canvas.drawText("TITLE / DATE", 56f, headerY - 26f, labelPaint)
                canvas.drawText("CUES", 56f, headerY + 38f, labelPaint)
                canvas.drawText("SUMMARY", 56f, summaryY + 38f, labelPaint)
            }

            PaperTemplate.TODO_LIST -> {
                val topMargin = 140f
                val spacing = 68f
                val boxSize = 28f
                val boxX = 72f

                val titlePaint = scratchTitlePaint.get()!!.apply {
                    color = paints.labelColor
                    typeface = ThemeTypefaces.resolve(Typeface.BOLD, fontTag)
                }
                canvas.drawText("TO-DO", 72f, 92f, titlePaint)

                val rect = scratchRect.get()!!
                var y = topMargin
                while (y < height - 80f) {
                    rect.set(boxX, y - boxSize - 6f, boxX + boxSize, y - 6f)
                    canvas.drawRoundRect(rect, 6f, 6f, paints.boxPaint)
                    canvas.drawLine(boxX + boxSize + 24f, y, width - 64f, y, paints.linePaint)
                    y += spacing
                }
            }
        }
    }
}
