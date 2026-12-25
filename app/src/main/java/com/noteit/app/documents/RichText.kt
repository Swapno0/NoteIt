package com.noteit.app.documents

data class InlineStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val color: String? = null
) {
    val isEmpty: Boolean get() = !bold && !italic && (color == null || color == "default")
}

/** Pure, minimal-allocation inline rich-text span operations using identity text offsets. */
object RichText {
    private fun String?.cleanColor(): String? = this?.takeIf { it.isNotBlank() && it != "default" }

    fun normalize(spans: List<InlineSpan>, textLength: Int): List<InlineSpan> {
        if (textLength <= 0 || spans.isEmpty()) return emptyList()
        val clamped = spans.mapNotNull { sp ->
            val s = sp.start.coerceIn(0, textLength)
            val e = sp.end.coerceIn(s, textLength)
            val c = sp.color.cleanColor()
            if (s < e && (sp.bold || sp.italic || c != null)) {
                InlineSpan(s, e, sp.bold, sp.italic, c)
            } else null
        }
        if (clamped.isEmpty()) return emptyList()
        val points = sortedSetOf<Int>()
        for (sp in clamped) {
            points.add(sp.start)
            points.add(sp.end)
        }
        val pts = points.toIntArray()
        val result = ArrayList<InlineSpan>(pts.size)
        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            if (a >= b) continue
            var bold = false
            var italic = false
            var color: String? = null
            for (sp in clamped) {
                if (sp.start <= a && sp.end >= b) {
                    if (sp.bold) bold = true
                    if (sp.italic) italic = true
                    if (sp.color != null) color = sp.color
                }
            }
            if (!bold && !italic && color == null) continue
            val prev = result.lastOrNull()
            if (prev != null && prev.end == a && prev.bold == bold && prev.italic == italic && prev.color == color) {
                result[result.lastIndex] = prev.copy(end = b)
            } else {
                result.add(InlineSpan(a, b, bold, italic, color))
            }
        }
        return result
    }

    fun styleAt(spans: List<InlineSpan>, cursor: Int): InlineStyle {
        if (spans.isEmpty()) return InlineStyle()
        val probe = if (cursor > 0) cursor - 1 else 0
        val match = spans.firstOrNull { probe in it.start until it.end } ?: return InlineStyle()
        return InlineStyle(match.bold, match.italic, match.color.cleanColor())
    }

    fun styleForRange(spans: List<InlineSpan>, start: Int, end: Int): InlineStyle {
        val s = minOf(start, end)
        val e = maxOf(start, end)
        if (s == e) return styleAt(spans, s)
        val overlapping = spans.filter { it.end > s && it.start < e }.sortedBy { it.start }
        if (overlapping.isEmpty()) return InlineStyle()
        var pos = s
        var allBold = true
        var allItalic = true
        var commonColor: String? = null
        var colorSeen = false
        for (sp in overlapping) {
            if (sp.start > pos) return InlineStyle()
            val segEnd = minOf(sp.end, e)
            if (!sp.bold) allBold = false
            if (!sp.italic) allItalic = false
            val c = sp.color.cleanColor()
            if (!colorSeen) {
                commonColor = c
                colorSeen = true
            } else if (commonColor != c) {
                commonColor = null
            }
            pos = segEnd
            if (pos >= e) break
        }
        if (pos < e) return InlineStyle()
        return InlineStyle(allBold, allItalic, commonColor)
    }

    private fun transformRange(
        spans: List<InlineSpan>,
        start: Int,
        end: Int,
        textLength: Int,
        transform: (InlineStyle) -> InlineStyle
    ): List<InlineSpan> {
        val s = minOf(start, end).coerceIn(0, textLength)
        val e = maxOf(start, end).coerceIn(s, textLength)
        val base = normalize(spans, textLength)
        if (s == e) return base
        val points = sortedSetOf(s, e)
        for (sp in base) {
            points.add(sp.start)
            points.add(sp.end)
        }
        val pts = points.toIntArray()
        val out = ArrayList<InlineSpan>(pts.size)
        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            if (a >= b) continue
            val existing = styleAt(base, a + 1)
            val updated = if (a >= s && b <= e) transform(existing) else existing
            val c = updated.color.cleanColor()
            if (updated.bold || updated.italic || c != null) {
                out.add(InlineSpan(a, b, updated.bold, updated.italic, c))
            }
        }
        return normalize(out, textLength)
    }

    fun toggleBold(spans: List<InlineSpan>, start: Int, end: Int, textLength: Int): List<InlineSpan> {
        val s = minOf(start, end).coerceIn(0, textLength)
        val e = maxOf(start, end).coerceIn(s, textLength)
        val base = normalize(spans, textLength)
        val target = !styleForRange(base, s, e).bold
        return transformRange(base, s, e, textLength) { it.copy(bold = target) }
    }

    fun toggleItalic(spans: List<InlineSpan>, start: Int, end: Int, textLength: Int): List<InlineSpan> {
        val s = minOf(start, end).coerceIn(0, textLength)
        val e = maxOf(start, end).coerceIn(s, textLength)
        val base = normalize(spans, textLength)
        val target = !styleForRange(base, s, e).italic
        return transformRange(base, s, e, textLength) { it.copy(italic = target) }
    }

    fun applyColor(spans: List<InlineSpan>, start: Int, end: Int, color: String?, textLength: Int): List<InlineSpan> {
        val clean = color.cleanColor()
        return transformRange(spans, start, end, textLength) { it.copy(color = clean) }
    }

    fun applyEdit(
        oldText: String,
        oldSpans: List<InlineSpan>,
        newText: String,
        activeStyle: InlineStyle
    ): List<InlineSpan> {
        if (oldText == newText) return normalize(oldSpans, newText.length)
        val oldLen = oldText.length
        val newLen = newText.length
        var prefix = 0
        while (prefix < oldLen && prefix < newLen && oldText[prefix] == newText[prefix]) prefix++
        var suffix = 0
        while (
            suffix < oldLen - prefix &&
            suffix < newLen - prefix &&
            oldText[oldLen - 1 - suffix] == newText[newLen - 1 - suffix]
        ) suffix++
        val removedStart = prefix
        val removedEnd = oldLen - suffix
        val insertedEnd = newLen - suffix
        val delta = newLen - oldLen
        val out = ArrayList<InlineSpan>(oldSpans.size + 2)
        for (sp in oldSpans) {
            when {
                sp.end <= removedStart -> out.add(sp)
                sp.start >= removedEnd -> out.add(sp.copy(start = sp.start + delta, end = sp.end + delta))
                else -> {
                    if (sp.start < removedStart) out.add(sp.copy(start = sp.start, end = removedStart))
                    if (sp.end > removedEnd) out.add(sp.copy(start = insertedEnd, end = sp.end + delta))
                }
            }
        }
        val cleanColor = activeStyle.color.cleanColor()
        if (insertedEnd > removedStart && (activeStyle.bold || activeStyle.italic || cleanColor != null)) {
            out.add(InlineSpan(removedStart, insertedEnd, activeStyle.bold, activeStyle.italic, cleanColor))
        }
        return normalize(out, newLen)
    }

    fun split(spans: List<InlineSpan>, splitAt: Int, afterLength: Int): Pair<List<InlineSpan>, List<InlineSpan>> {
        if (spans.isEmpty()) return emptyList<InlineSpan>() to emptyList()
        val before = normalize(spans, splitAt.coerceAtLeast(0))
        val after = spans.mapNotNull { sp ->
            val s = (sp.start - splitAt).coerceAtLeast(0)
            val e = (sp.end - splitAt).coerceAtMost(afterLength)
            if (s < e) sp.copy(start = s, end = e) else null
        }
        return before to normalize(after, afterLength.coerceAtLeast(0))
    }
}
