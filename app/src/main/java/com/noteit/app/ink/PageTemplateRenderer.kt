package com.noteit.app.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate

object PageTemplateRenderer {

    fun drawTemplate(
        canvas: Canvas,
        width: Float,
        height: Float,
        template: PaperTemplate,
        paperColorHex: String
    ) {
        val bgColor = runCatching { Color.parseColor(paperColorHex) }.getOrDefault(Color.WHITE)
        val isDark = PaperColorPalette.isDarkPaper(paperColorHex)

        val bgPaint = Paint().apply {
            style = Paint.Style.FILL
            color = bgColor
        }
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val lineColor = if (isDark) Color.argb(48, 203, 213, 225) else Color.argb(65, 100, 116, 139)
        val marginColor = if (isDark) Color.argb(72, 248, 113, 113) else Color.argb(90, 239, 68, 68)
        val subtleTextColor = if (isDark) Color.argb(110, 148, 163, 184) else Color.argb(120, 100, 116, 139)

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = lineColor
            strokeWidth = 1.6f
            style = Paint.Style.STROKE
        }

        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = marginColor
            strokeWidth = 2.2f
            style = Paint.Style.STROKE
        }

        when (template) {
            PaperTemplate.BLANK -> Unit

            PaperTemplate.RULED -> {
                val topMargin = PaperRuling.RULED.first
                val bottomMargin = PaperRuling.RULED.bottom
                val spacing = PaperRuling.RULED.step
                var y = topMargin
                while (y <= height - bottomMargin) {
                    canvas.drawLine(0f, y, width, y, linePaint)
                    y += spacing
                }
                // Classic red left margin
                canvas.drawLine(118f, 0f, 118f, height, accentPaint)
            }

            PaperTemplate.GRID -> {
                val step = PaperRuling.GRID.step
                var x = step
                while (x < width) {
                    canvas.drawLine(x, 0f, x, height, linePaint)
                    x += step
                }
                var y = step
                while (y < height) {
                    canvas.drawLine(0f, y, width, y, linePaint)
                    y += step
                }
            }

            PaperTemplate.DOTTED -> {
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isDark) Color.argb(82, 203, 213, 225) else Color.argb(96, 100, 116, 139)
                    style = Paint.Style.FILL
                }
                val step = 48f
                val radius = 2.6f
                var y = step
                while (y < height) {
                    var x = step
                    while (x < width) {
                        canvas.drawCircle(x, y, radius, dotPaint)
                        x += step
                    }
                    y += step
                }
            }

            PaperTemplate.CORNELL -> {
                val headerY = 155f
                val cueX = width * 0.24f
                val summaryY = height - 255f

                // Outer frame dividers
                val thickLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isDark) Color.argb(90, 148, 163, 184) else Color.argb(120, 71, 85, 105)
                    strokeWidth = 2.8f
                    style = Paint.Style.STROKE
                }
                canvas.drawLine(40f, headerY, width - 40f, headerY, thickLine)
                canvas.drawLine(cueX, headerY, cueX, summaryY, thickLine)
                canvas.drawLine(40f, summaryY, width - 40f, summaryY, thickLine)

                // Ruled lines inside notes area
                var y = headerY + 52f
                while (y < summaryY - 12f) {
                    canvas.drawLine(cueX + 18f, y, width - 48f, y, linePaint)
                    y += 52f
                }

                // Subtle labels
                val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = subtleTextColor
                    textSize = 24f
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

                val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = subtleTextColor
                    textSize = 36f
                    isFakeBoldText = true
                }
                canvas.drawText("TO-DO", 72f, 92f, titlePaint)

                val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isDark) Color.argb(110, 148, 163, 184) else Color.argb(135, 71, 85, 105)
                    strokeWidth = 2.6f
                    style = Paint.Style.STROKE
                }

                var y = topMargin
                while (y < height - 80f) {
                    val rect = RectF(boxX, y - boxSize - 6f, boxX + boxSize, y - 6f)
                    canvas.drawRoundRect(rect, 6f, 6f, boxPaint)
                    canvas.drawLine(boxX + boxSize + 24f, y, width - 64f, y, linePaint)
                    y += spacing
                }
            }
        }
    }
}
