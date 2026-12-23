package com.noteit.app.ink

import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperTemplate
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class AlignmentOptions(
    val straighten: Boolean = true,
    val alignLetters: Boolean = true,
    val wordSpacing: Boolean = false,
    val lineSpacing: Boolean = false,
    val snap: Boolean = false,
    val strength: Float = 1f
)

/** Shared with the paper renderer. PDF backgrounds have no known ruling. */
internal enum class PaperRuling(val first: Float, val step: Float, val bottom: Float) {
    RULED(110f, 54f, 80f),
    GRID(48f, 48f, 0f);

    fun nearest(y: Float, height: Float): Float {
        val row = ((y - first) / step).roundToInt().coerceAtLeast(0)
        val target = first + row * step
        return if (target <= height - bottom && target < height && abs(y - target) <= step / 2) target else y
    }

    companion object {
        fun forPage(template: String, pdf: Boolean): PaperRuling? = when {
            pdf -> null
            template == PaperTemplate.RULED.name -> RULED
            template == PaperTemplate.GRID.name -> GRID
            else -> null
        }
    }
}

internal class InkTransform(val angle: Float, x: Float, y: Float, dx: Float, dy: Float) {
    private val c = cos(angle)
    private val s = sin(angle)
    val tx = x * (1f - c) + y * s + dx
    val ty = y * (1f - c) - x * s + dy
    fun x(x: Float, y: Float) = c * x - s * y + tx
    fun y(x: Float, y: Float) = s * x + c * y + ty
}

internal data class AlignmentPlan(val transforms: Map<String, InkTransform>, val lines: Int) {
    fun apply(content: PageContent): PageContent {
        if (transforms.isEmpty()) return content
        return content.copy(strokes = content.strokes.map { stroke ->
            val t = transforms[stroke.id] ?: return@map stroke
            stroke.copy(
                points = stroke.points.map { p -> p.copy(x = t.x(p.x, p.y), y = t.y(p.x, p.y)) },
                inkInputBatchBase64 = null, inkMeshBase64 = null
            )
        })
    }
}

/**
 * Geometry only. A group of overlapping strokes moves as a unit, including its
 * dots and crossbars. Never split a continuous stroke or infer text from ink.
 */
internal object HandwritingAlignment {
    private data class Mark(val ink: InkStroke, val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val x get() = (left + right) / 2
        val y get() = (top + bottom) / 2
        val width get() = right - left
        val height get() = bottom - top
    }

    private class Letter(body: Mark) {
        val marks = mutableListOf(body)
        val left = body.left
        var right = body.right
        var bottom = body.bottom
        val x get() = (left + right) / 2
        fun join(mark: Mark) {
            right = max(right, mark.right)
            bottom = max(bottom, mark.bottom)
            marks.add(mark)
        }
    }

    private class Line(val letters: List<Letter>, val slope: Float, val baseline: Float, val height: Float) {
        val center = (letters.first().left + letters.last().right) / 2
        fun at(x: Float) = baseline + slope * (x - center)
    }

    private fun List<Float>.median(): Float {
        val sorted = sorted()
        return (sorted[(size - 1) / 2] + sorted[size / 2]) / 2
    }

    private fun bounds(ink: InkStroke): Mark? {
        if (ink.points.isEmpty()) return null
        var left = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (p in ink.points) {
            if (!p.x.isFinite() || !p.y.isFinite()) return null
            left = min(left, p.x)
            top = min(top, p.y)
            right = max(right, p.x)
            bottom = max(bottom, p.y)
        }
        return Mark(ink, left, top, right, bottom)
    }

    // A full page is serialized on save, even when just a few strokes move.
    // Allow for JSON buffers, copied points, and native rendering headroom.
    fun fitsBudget(content: PageContent, ids: Set<String>?, available: Long): Boolean {
        var points = 0L
        var moving = 0L
        var count = 0
        for (stroke in content.strokes) {
            points += stroke.points.size
            if (stroke.toolType.isInkPen && (ids == null || stroke.id in ids)) {
                moving += stroke.points.size
                count++
            }
        }
        val reserve = 16L * 1024 * 1024 + points * 640L + moving * 96L + content.strokes.size * 2048L
        return count <= 6000 && moving <= 400_000 && reserve < available
    }

    fun plan(
        content: PageContent, ids: Set<String>?, width: Float, height: Float,
        ruling: PaperRuling?, options: AlignmentOptions
    ): AlignmentPlan {
        val marks = content.strokes.asSequence()
            .filter { it.toolType.isInkPen && (ids == null || it.id in ids) }
            .mapNotNull(::bounds).toList()
        val heights = marks.filter { it.height >= 3f && it.height < height * .15f && it.width < 6 * it.height }
            .map { it.height }
        if (heights.isEmpty()) return AlignmentPlan(emptyMap(), 0)
        val h = heights.median()
        val bodies = marks.filter {
            it.height in h * .45f..h * 2.1f && it.width <= min(8 * h, it.height * 7)
        }.sortedBy { it.left }
        val rows = mutableListOf<MutableList<Mark>>()
        // Follow the local slope so two long, parallel tilted rows stay distinct.
        for (mark in bodies) {
            var best: MutableList<Mark>? = null
            var distance = .68f * h
            for (row in rows) {
                val last = row.last()
                if (mark.left - last.right > 4 * h) continue
                val span = last.x - row.first().x
                val slope = if (span < 2 * h) 0f else ((last.y - row.first().y) / span).coerceIn(-.35f, .35f)
                val delta = abs(mark.y - last.y - slope * (mark.x - last.x))
                if (delta < distance) {
                    best = row
                    distance = delta
                }
            }
            if (best == null) rows.add(mutableListOf(mark)) else best.add(mark)
        }
        val lines = rows.mapNotNull { fit(it, h) }.sortedBy { it.baseline }
        // Attach small strokes only to an unambiguous nearby letter, even when written later.
        for (dot in marks) {
            if (dot.height >= .45f * h || dot.width > h * 1.2f) continue
            var nearest: Letter? = null
            var distance = .6f * h
            for (line in lines) {
                val dy = (line.at(dot.x) - dot.y) / h
                if (dy !in -.3f..1.85f) continue
                for (letter in line.letters) {
                    val dx = max(0f, max(letter.left - dot.x, dot.x - letter.right))
                    val score = dx + abs(dy - .75f) * h * .15f
                    if (score < distance) {
                        nearest = letter
                        distance = score
                    }
                }
            }
            nearest?.marks?.add(dot)
        }

        val transforms = mutableMapOf<String, InkTransform>()
        val strength = options.strength.coerceIn(0f, 1f)
        if (strength == 0f) return AlignmentPlan(emptyMap(), lines.size)
        val targets = lines.map { it.baseline }.toMutableList()
        if (options.lineSpacing) spaceLines(lines, targets, h)
        if (options.snap && ruling != null) {
            val snapped = targets.map { ruling.nearest(it, height) }
            // Do not collapse two lines onto the same paper rule.
            for (i in lines.indices) {
                if (snapped.getOrNull(i - 1) == snapped[i] || snapped.getOrNull(i + 1) == snapped[i]) continue
                targets[i] = snapped[i]
            }
        }
        for ((i, line) in lines.withIndex()) {
            val angle = if (options.straighten) -atan(line.slope) * strength else 0f
            val shifts = if (options.wordSpacing) wordShifts(line) else null
            val changes = mutableMapOf<String, InkTransform>()
            var fits = true
            for ((j, letter) in line.letters.withIndex()) {
                val residual = line.at(letter.x) - letter.bottom
                // Do not force descenders and superscripts onto the baseline.
                val correction = if (options.alignLetters && abs(residual) <= line.height * .32f) residual else 0f
                val dx = (shifts?.get(j) ?: 0f) * strength
                val dy = (targets[i] - line.baseline + correction * cos(angle)) * strength
                if (abs(angle) < .0001f && abs(dx) < .01f && abs(dy) < .01f) continue
                val t = InkTransform(angle, line.center, line.baseline, dx, dy)
                for (m in letter.marks) {
                    if (m.ink.points.any { t.x(it.x, it.y) !in 0f..width || t.y(it.x, it.y) !in 0f..height }) {
                        fits = false
                        break
                    }
                    changes[m.ink.id] = t
                }
                if (!fits) break
            }
            if (fits) transforms.putAll(changes)
        }
        return AlignmentPlan(transforms, lines.size)
    }

    private fun fit(row: List<Mark>, h: Float): Line? {
        val letters = mutableListOf<Letter>()
        for (m in row) {
            val last = letters.lastOrNull()
            if (last != null && m.left < last.right - .04f * h) last.join(m)
            else letters.add(Letter(m))
        }
        if (letters.size < 3 || letters.last().right - letters.first().left < h * 1.3f) return null
        // Median slopes between separated pairs resist outlying letter bottoms.
        val slopes = mutableListOf<Float>()
        val stride = max(1, letters.size / 24)
        for (i in letters.indices step stride) {
            val a = letters[i]
            for (j in i + 1 until letters.size step stride) {
                val b = letters[j]
                if (b.x - a.x >= h) slopes.add((b.bottom - a.bottom) / (b.x - a.x))
            }
        }
        if (slopes.isEmpty()) return null
        val slope = slopes.median()
        if (abs(slope) > .35f) return null
        val center = (letters.first().left + letters.last().right) / 2
        val base = letters.map { it.bottom - slope * (it.x - center) }.median()
        val line = Line(letters, slope, base, h)
        if (letters.count { abs(it.bottom - line.at(it.x)) <= .35f * h } * 3 < letters.size * 2) return null
        return line
    }

    private fun spaceLines(lines: List<Line>, targets: MutableList<Float>, h: Float) {
        var start = 0
        for (end in 1..lines.size) {
            if (end < lines.size) {
                val a = lines[end - 1]
                val b = lines[end]
                val overlap = min(a.letters.last().right, b.letters.last().right) -
                    max(a.letters.first().left, b.letters.first().left)
                if (overlap > 0 && b.baseline - a.baseline in .8f * h..4f * h) continue
            }
            if (end - start >= 3) {
                val step = (targets[end - 1] - targets[start]) / (end - start - 1)
                for (i in start + 1 until end - 1) targets[i] = targets[start] + (i - start) * step
            }
            start = end
        }
    }

    private fun wordShifts(line: Line): FloatArray {
        val letters = line.letters
        val gaps = letters.zipWithNext { a, b -> b.left - a.right }
        val spaces = gaps.filter { it >= line.height * .48f }
        val offsets = FloatArray(letters.size)
        if (spaces.size < 2) return offsets
        val mean = spaces.average().toFloat()
        for (i in gaps.indices) {
            offsets[i + 1] = offsets[i] + if (gaps[i] >= line.height * .48f) mean - gaps[i] else 0f
        }
        return offsets
    }
}
