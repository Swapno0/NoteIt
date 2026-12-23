package com.noteit.app.ink

import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PaperTemplate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class AlignmentOptions(
    val straighten: Boolean = true,
    val alignLetters: Boolean = false,
    val wordSpacing: Boolean = false,
    val lineSpacing: Boolean = false,
    val snap: Boolean = false,
    val strength: Float = 1f,
    val joinedGaps: Set<String> = emptySet()
) {
    fun toggleGap(gap: WordGap) = copy(
        joinedGaps = if (gap.rightId in joinedGaps) joinedGaps - gap.rightId else joinedGaps + gap.rightId
    )
}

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

/** Use the same translation for every point of a connected group. Never rotate or resample ink. */
internal data class InkTransform(val tx: Float, val ty: Float)

/** A preview-only divider, keyed by the first stroke to its right across slider changes. */
internal data class WordGap(
    val leftId: String, val rightId: String, val x: Float, val y: Float, val joined: Boolean
) {
    fun projected(transforms: Map<String, InkTransform>): WordGap {
        val left = transforms[leftId]
        val right = transforms[rightId]
        return copy(
            x = x + ((left?.tx ?: 0f) + (right?.tx ?: 0f)) * .5f,
            y = y + ((left?.ty ?: 0f) + (right?.ty ?: 0f)) * .5f
        )
    }
}

internal data class AlignmentPlan(
    val transforms: Map<String, InkTransform>, val lines: Int, val wordGaps: List<WordGap> = emptyList()
) {
    fun nearestGap(x: Float, y: Float, radius: Float): WordGap? {
        fun distanceSquared(g: WordGap) = (x - g.x) * (x - g.x) + (y - g.y) * (y - g.y)
        return wordGaps.minByOrNull(::distanceSquared)?.takeIf { distanceSquared(it) <= radius * radius }
    }

    fun apply(content: PageContent): PageContent {
        if (transforms.isEmpty()) return content
        return content.copy(strokes = content.strokes.map { stroke ->
            val t = transforms[stroke.id] ?: return@map stroke
            stroke.copy(
                points = stroke.points.map { p -> p.copy(x = p.x + t.tx, y = p.y + t.ty) },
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
        var left = body.left
        var right = body.right
        var bottom = body.bottom
        val x get() = (left + right) / 2
        fun join(mark: Mark, contributesToBaseline: Boolean = true) {
            left = min(left, mark.left)
            right = max(right, mark.right)
            if (contributesToBaseline) bottom = max(bottom, mark.bottom)
            marks.add(mark)
        }
    }

    private class Line(val letters: MutableList<Letter>, val slope: Float, val baseline: Float, val height: Float) {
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

    /** Unlike a move/resize lasso, grazing a neighboring stroke must not pull it into the edit. */
    fun enclosedIds(content: PageContent, polygon: List<Pair<Float, Float>>): Set<String> {
        if (polygon.size < 3) return emptySet()
        val left = polygon.minOf { it.first }
        val right = polygon.maxOf { it.first }
        val top = polygon.minOf { it.second }
        val bottom = polygon.maxOf { it.second }
        return content.strokes.asSequence().filter { ink ->
            ink.toolType.isInkPen && ink.points.isNotEmpty() && ink.points.all { p ->
                p.x in left..right && p.y in top..bottom && LassoGeometry.isPointInPolygon(p.x, p.y, polygon)
            }
        }.map { it.id }.toSet()
    }

    // A full page is serialized on save, even when just a few strokes move.
    // Allow for JSON buffers, copied points, and native rendering headroom.
    fun fitsBudget(content: PageContent, ids: Set<String>, available: Long): Boolean {
        var points = 0L
        var moving = 0L
        var count = 0
        for (stroke in content.strokes) {
            points += stroke.points.size
            if (stroke.toolType.isInkPen && stroke.id in ids) {
                moving += stroke.points.size
                count++
            }
        }
        val reserve = 16L * 1024 * 1024 + points * 640L + moving * 96L + content.strokes.size * 2048L
        return count <= 6000 && moving <= 400_000 && reserve < available
    }

    fun plan(
        content: PageContent, ids: Set<String>, width: Float, height: Float,
        ruling: PaperRuling?, options: AlignmentOptions
    ): AlignmentPlan {
        if (ids.isEmpty()) return AlignmentPlan(emptyMap(), 0)
        val marks = content.strokes.asSequence()
            .filter { it.toolType.isInkPen && it.id in ids }
            .mapNotNull(::bounds).toList()
        val heights = marks.filter { it.height >= 3f && it.height < height * .15f && it.width < 8 * it.height }
            .map { it.height }
        if (heights.isEmpty()) return AlignmentPlan(emptyMap(), 0)
        val h = heights.median()
        val lines = findLines(marks, h)
        attachRemainingInk(marks, lines, h)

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
        val owners = mutableMapOf<String, Int>()
        val wordGaps = mutableListOf<WordGap>()
        for ((i, line) in lines.withIndex()) {
            val words = words(line)
            val shifts = if (options.wordSpacing && words.size >= 3) {
                horizontalShifts(line, words, options.joinedGaps, wordGaps)
            } else null
            val changes = mutableMapOf<String, InkTransform>()
            var fits = true
            for ((j, word) in words.withIndex()) {
                val dx = (shifts?.get(j) ?: 0f) * strength
                val center = (word.first().left + word.last().right) * .5f
                // Estimate a word's baseline from its regular letters, ignoring descenders.
                // Correct local drift as one unit rather than flattening the word internally.
                val offsets = word.map { line.at(it.x) - it.bottom }.filter { abs(it) < .4f * h }
                val drift = when {
                    !options.straighten || options.alignLetters || words.size == 1 -> 0f
                    offsets.size >= 2 -> offsets.median()
                    word.size == 1 && word.first().marks.any { it.height > 2.8f * h && it.top < line.at(it.x) - 1.6f * h } ->
                        (line.at(center) - word.first().bottom).coerceIn(-h, h)
                    else -> 0f
                }
                for (letter in word) {
                    // Preserve the relative placement of letters within words by default. In a
                    // single word, level only distinct, unconnected groups of pen strokes.
                    val anchor = if (words.size == 1 || options.alignLetters) letter.x else center
                    val level = if (options.straighten) -line.slope * (anchor - line.center) else 0f
                    val residual = line.at(letter.x) - letter.bottom
                    val correction = if (options.alignLetters && abs(residual) <= line.height * .25f) residual else 0f
                    val dy = (targets[i] - line.baseline + level + correction + drift) * strength
                    val t = InkTransform(dx, dy)
                    for (m in letter.marks) {
                        owners[m.ink.id] = i
                        if (abs(dx) < .01f && abs(dy) < .01f) continue
                        if (m.left + dx < 0f || m.right + dx > width ||
                            m.top + dy < 0f || m.bottom + dy > height) fits = false
                        changes[m.ink.id] = t
                    }
                }
            }
            if (fits) transforms.putAll(changes)
        }
        if (transforms.isNotEmpty()) avoidCollisions(content, owners, transforms)
        return AlignmentPlan(transforms, lines.size, wordGaps.map { it.projected(transforms) })
    }

    /**
     * A tall capital and a lowercase letter can share a baseline while their centers are
     * a full letter height apart. Fit rows from the lower edge of ordinary pen strokes.
     * Unmatched marks are attached after fitting, and cannot steer the line.
     */
    private fun findLines(marks: List<Mark>, h: Float): List<Line> {
        val rows = mutableListOf<MutableList<Mark>>()
        val bodies = marks.filter {
            it.height in h * .5f..h * 2.8f && it.width <= min(10 * h, it.height * 8)
        }.sortedBy { it.left }
        for (mark in bodies) {
            var best: MutableList<Mark>? = null
            var distance = .67f * h
            for (row in rows) {
                val last = row.last()
                if (mark.left - last.right > 4.5f * h) continue
                val span = last.x - row.first().x
                // Short runs have unreliable slopes. A few uneven letters can otherwise
                // send the prediction far above the next word across a wide space.
                val slope = if (span < 4 * h) 0f else
                    ((last.bottom - row.first().bottom) / span).coerceIn(-.35f, .35f)
                val delta = abs(mark.bottom - last.bottom - slope * (mark.x - last.x))
                if (delta < distance) {
                    best = row
                    distance = delta
                }
            }
            if (best == null) rows.add(mutableListOf(mark)) else best.add(mark)
        }
        return rows.mapNotNull { fit(it, h) }.sortedBy { it.baseline }
    }

    /** Reunite detached stems, dots, punctuation, tails and crossbars with their writing.
     * Keep the original baseline estimate even when a tail extends far below the row. */
    private fun attachRemainingInk(marks: List<Mark>, lines: List<Line>, h: Float) {
        val fitted = mutableSetOf<String>()
        for (line in lines) for (letter in line.letters) for (m in letter.marks) fitted.add(m.ink.id)
        for (mark in marks) {
            if (mark.ink.id in fitted || mark.width > 6 * h || mark.height > 4.5f * h) continue
            var best: Line? = null
            var bestScore = Float.MAX_VALUE
            for (line in lines) {
                val base = line.at(mark.x)
                // Tall letters must intersect the writing band. Do not attach an underline.
                if (mark.top > base + .35f * h || mark.bottom < base - 2f * h) continue
                if (mark.width > 1.3f * h && mark.height < .5f * h && mark.y > base - .15f * h) continue
                val gap = line.letters.minOf { max(0f, max(it.left - mark.right, mark.left - it.right)) }
                // A period can sit a full space beyond the last word. Only give a small
                // mark that extra reach at the end of a line and near its baseline.
                val terminal = mark.left > line.letters.last().right && abs(mark.y - base) <= .35f * h
                val maxGap = if (mark.height < .5f * h && !terminal) 1.5f * h else 2.1f * h
                if (gap > maxGap) continue
                val score = gap + .5f * abs(base - .65f * h - mark.y)
                if (score < bestScore) {
                    best = line
                    bestScore = score
                }
            }
            val line = best ?: continue
            val letters = line.letters
            val first = letters.indexOfFirst { it.right >= mark.left && it.left <= mark.right }
            if (first < 0) {
                val nearest = letters.minBy { max(it.left - mark.right, mark.left - it.right) }
                if (mark.height >= .5f * h && max(nearest.left - mark.right, mark.left - nearest.right) > .15f * h) {
                    // A separate capital or descender can be its own word, but its bottom
                    // does not represent the baseline.
                    val added = Letter(mark).apply {
                        if (mark.top >= line.at(x) - 1.6f * h) bottom = line.at(x)
                    }
                    val index = letters.indexOfFirst { it.left > mark.left }
                    letters.add(if (index < 0) letters.size else index, added)
                } else {
                    // Move the mark with the letter without shifting its alignment anchor.
                    nearest.marks.add(mark)
                }
                continue
            }
            // A single crossbar can bind multiple components into one inseparable group.
            val group = letters[first]
            val last = letters.indexOfLast { it.left <= mark.right && it.right >= mark.left }
            for (k in first + 1..last) {
                val next = letters[k]
                group.marks.addAll(next.marks)
                group.right = next.right
                group.bottom = max(group.bottom, next.bottom)
            }
            if (last > first) letters.subList(first + 1, last + 1).clear()
            group.join(mark, contributesToBaseline = false)
        }
    }

    // Initial groups for vertical leveling. Horizontal spacing can merge these groups,
    // but must never split one or change how straightening positions it vertically.
    private fun words(line: Line): List<List<Letter>> {
        val result = mutableListOf<List<Letter>>()
        val letters = line.letters
        var start = 0
        for (i in 1 until letters.size) {
            if (letters[i].left - letters[i - 1].right >= line.height * .70f) {
                result.add(letters.subList(start, i))
                start = i
            }
        }
        result.add(letters.subList(start, letters.size))
        return result
    }

    private class WordInk(letters: List<Letter>) {
        private val marks = letters.flatMap { it.marks }
        // Use visible ink edges, including dots, crossbars and punctuation, for actual spacing.
        val left = marks.minOf { it.left - it.ink.strokeWidth / 2 }
        val right = marks.maxOf { it.right + it.ink.strokeWidth / 2 }
        val first = letters.first().marks.first().ink
        val last = letters.last().marks.first().ink
    }

    private fun horizontalShifts(
        line: Line, words: List<List<Letter>>, joined: Set<String>, dividers: MutableList<WordGap>
    ): FloatArray {
        val ink = words.map(::WordInk)
        val shifts = FloatArray(words.size)
        val h = line.letters.map { it.marks.first().height }.median().coerceIn(.75f * line.height, 1.5f * line.height)
        val small = line.letters.zipWithNext { a, b -> b.left - a.right }.filter { it > 0 && it < .70f * h }
        val gaps = words.zipWithNext { a, b -> b.first().left - a.last().right }
        // A loose letter can look like a space. Require both a jump from this line's
        // letter gaps and a gap comparable to the clearly separated words on the line.
        val clear = gaps.filter { it >= h && it < 3.5f * h }
        val typicalSpace = if (clear.size >= 2) clear.median() else 0f
        val letterLimit = when {
            small.size >= 2 -> 2.1f * small.median()
            // Joined handwriting can have broad words with no internal pen lifts.
            words.count { it.last().right - it.first().left >= .8f * h } >= 2 -> .85f * h
            else -> 1.35f * h
        }
        val threshold = maxOf(.70f * h, letterLimit, .68f * typicalSpace)
        val breaks = mutableListOf<Int>()
        var dividerStart = dividers.size

        // A column break is not part of the spacing average. Each run keeps its endpoints.
        fun distribute() {
            // A single space cannot be evened out. Keep manually joined dividers available to undo.
            if (dividers.size == dividerStart + 1) dividers.removeAt(dividerStart)
            dividerStart = dividers.size
            if (breaks.size >= 2) {
                val average = breaks.map { ink[it + 1].left - ink[it].right }.average().toFloat()
                var shift = 0f
                for (k in 0 until breaks.lastIndex) {
                    val at = breaks[k]
                    shift += average - (ink[at + 1].left - ink[at].right)
                    for (index in at + 1..breaks[k + 1]) shifts[index] = shift
                }
            }
            breaks.clear()
        }
        for ((i, gap) in gaps.withIndex()) {
            if (gap >= 3.5f * h) {
                distribute()
                continue
            }
            val a = ink[i]
            val b = ink[i + 1]
            if (gap < threshold || b.left - a.right < .3f * h) continue
            // A rapid pen lift is evidence of continued writing, never a reason to split.
            // Old notes, reordered strokes and pasted ink may lack usable timestamps.
            val end = a.last.points.last().timestampMs
            val start = b.first.points.first().timestampMs
            if (end > 0 && start > end && start - end < 85L && gap < 1.35f * h) continue
            val x = (a.right + b.left) * .5f
            val keepTogether = b.first.id in joined
            dividers.add(WordGap(a.last.id, b.first.id, x, line.at(x) - .45f * h, keepTogether))
            if (!keepTogether) breaks.add(i)
        }
        distribute()
        return shifts
    }

    /** Compare final positions, so parallel rows can move together even on a long slope. */
    private fun avoidCollisions(
        content: PageContent, owners: Map<String, Int>, changes: MutableMap<String, InkTransform>
    ) {
        val ink = content.strokes.asSequence().filter { it.toolType.isInkPen }.mapNotNull(::bounds).toList()
        // A rejected row becomes stationary. Recheck its neighbors before accepting any edits.
        while (changes.isNotEmpty()) {
            val projected = ink.map { m ->
                val move = changes[m.ink.id]
                val after = if (move == null) m else m.copy(
                    left = m.left + move.tx, right = m.right + move.tx,
                    top = m.top + move.ty, bottom = m.bottom + move.ty
                )
                m to after
            }.sortedBy { it.second.left }
            val rejected = mutableSetOf<Int>()
            for (i in projected.indices) {
                val (a, nextA) = projected[i]
                for (j in i + 1 until projected.size) {
                    val (b, nextB) = projected[j]
                    if (nextB.left > nextA.right) break
                    if (a === nextA && b === nextB) continue
                    val crossed = when {
                        a.right < b.left || b.right < a.left -> nextA.bottom >= nextB.top && nextB.bottom >= nextA.top
                        a.bottom < b.top -> nextA.bottom >= nextB.top
                        b.bottom < a.top -> nextB.bottom >= nextA.top
                        else -> false // Existing overlaps within letters are intentional.
                    }
                    if (crossed) {
                        if (a !== nextA) rejected.add(owners.getValue(a.ink.id))
                        if (b !== nextB) rejected.add(owners.getValue(b.ink.id))
                    }
                }
            }
            if (rejected.isEmpty()) break
            changes.keys.removeAll { owners[it] in rejected }
        }
    }

    private fun fit(row: List<Mark>, h: Float): Line? {
        val letters = mutableListOf<Letter>()
        for (m in row) {
            val last = letters.lastOrNull()
            if (last != null && m.left <= last.right + .08f * h) last.join(m)
            else letters.add(Letter(m))
        }
        // Two complete cursive words can provide enough evidence even when each is a single stroke.
        val twoWords = letters.size == 2 && letters.all { it.right - it.left >= h } &&
            letters.last().left - letters.first().right >= .48f * h
        if ((!twoWords && letters.size < 3) || letters.last().right - letters.first().left < h * 1.3f) return null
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
}
