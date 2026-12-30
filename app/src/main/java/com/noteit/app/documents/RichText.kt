package com.noteit.app.documents

data class InlineStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val color: String? = null,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val code: Boolean = false,
    val highlight: String? = null,
    val linkUrl: String? = null,
    val linkedDocId: String? = null
) {
    val isEmpty: Boolean
        get() = !bold && !italic && !underline && !strikethrough && !code &&
            (color == null || color == "default") &&
            (highlight == null || highlight == "default") &&
            linkUrl.isNullOrBlank() &&
            linkedDocId.isNullOrBlank()
}

data class InlineMarkdownResult(
    val text: String,
    val spans: List<InlineSpan>,
    val cursor: Int
)

/** Pure, minimal-allocation inline rich-text span operations using identity text offsets. */
object RichText {
    private fun String?.cleanColor(): String? = this?.takeIf { it.isNotBlank() && it != "default" }
    private fun String?.cleanMeta(): String? = this?.takeIf { it.isNotBlank() }

    private fun hasAnyStyle(
        bold: Boolean,
        italic: Boolean,
        color: String?,
        underline: Boolean,
        strikethrough: Boolean,
        code: Boolean,
        highlight: String?,
        linkUrl: String?,
        linkedDocId: String?
    ): Boolean = bold || italic || underline || strikethrough || code ||
        color != null || highlight != null || linkUrl != null || linkedDocId != null

    fun normalize(spans: List<InlineSpan>, textLength: Int): List<InlineSpan> {
        if (textLength <= 0 || spans.isEmpty()) return emptyList()
        val clamped = ArrayList<InlineSpan>(spans.size)
        for (sp in spans) {
            val s = sp.start.coerceIn(0, textLength)
            val e = sp.end.coerceIn(s, textLength)
            val c = sp.color.cleanColor()
            val hl = sp.highlight.cleanColor()
            val url = sp.linkUrl.cleanMeta()
            val docId = sp.linkedDocId.cleanMeta()
            if (s < e && hasAnyStyle(sp.bold, sp.italic, c, sp.underline, sp.strikethrough, sp.code, hl, url, docId)) {
                clamped.add(
                    InlineSpan(
                        start = s,
                        end = e,
                        bold = sp.bold,
                        italic = sp.italic,
                        color = c,
                        underline = sp.underline,
                        strikethrough = sp.strikethrough,
                        code = sp.code,
                        highlight = hl,
                        linkUrl = url,
                        linkedDocId = docId
                    )
                )
            }
        }
        if (clamped.isEmpty()) return emptyList()
        // Sweep-line O(S log S): encode each endpoint event as ((pos << 32) | ...) isn't needed;
        // simple sorted IntArray of (pos, delta, spanIdx) objects or parallel arrays.
        val n = clamped.size
        val eventCount = n * 2
        val events = ArrayList<Long>(eventCount)
        // Pack: bits [63..32] = position (non-negative), bit 31 = isStart (1) vs isEnd (0), bits [30..0] = spanIdx
        for (idx in 0 until n) {
            val sp = clamped[idx]
            events.add((sp.start.toLong() shl 32) or (1L shl 31) or idx.toLong())
            events.add((sp.end.toLong() shl 32) or idx.toLong())
        }
        events.sort()

        var boldCount = 0
        var italicCount = 0
        var underlineCount = 0
        var strikeCount = 0
        var codeCount = 0
        val activeColors = java.util.TreeMap<Int, String>()
        val activeHighlights = java.util.TreeMap<Int, String>()
        val activeLinks = java.util.TreeMap<Int, String>()
        val activeDocIds = java.util.TreeMap<Int, String>()

        val result = ArrayList<InlineSpan>(n)
        var ei = 0
        var prevPos = -1
        while (ei < eventCount) {
            val pos = (events[ei] ushr 32).toInt()
            if (prevPos >= 0 && pos > prevPos) {
                val bold = boldCount > 0
                val italic = italicCount > 0
                val underline = underlineCount > 0
                val strikethrough = strikeCount > 0
                val code = codeCount > 0
                val color = activeColors.lastEntry()?.value
                val highlight = activeHighlights.lastEntry()?.value
                val linkUrl = activeLinks.lastEntry()?.value
                val linkedDocId = activeDocIds.lastEntry()?.value
                if (hasAnyStyle(bold, italic, color, underline, strikethrough, code, highlight, linkUrl, linkedDocId)) {
                    val prev = result.lastOrNull()
                    if (prev != null && prev.end == prevPos &&
                        prev.bold == bold && prev.italic == italic && prev.color == color &&
                        prev.underline == underline && prev.strikethrough == strikethrough &&
                        prev.code == code && prev.highlight == highlight &&
                        prev.linkUrl == linkUrl && prev.linkedDocId == linkedDocId
                    ) {
                        result[result.lastIndex] = prev.copy(end = pos)
                    } else {
                        result.add(
                            InlineSpan(
                                start = prevPos,
                                end = pos,
                                bold = bold,
                                italic = italic,
                                color = color,
                                underline = underline,
                                strikethrough = strikethrough,
                                code = code,
                                highlight = highlight,
                                linkUrl = linkUrl,
                                linkedDocId = linkedDocId
                            )
                        )
                    }
                }
            }
            while (ei < eventCount && (events[ei] ushr 32).toInt() == pos) {
                val ev = events[ei++]
                val isStart = (ev and (1L shl 31)) != 0L
                val idx = (ev and 0x7FFFFFFFL).toInt()
                val sp = clamped[idx]
                if (isStart) {
                    if (sp.bold) boldCount++
                    if (sp.italic) italicCount++
                    if (sp.underline) underlineCount++
                    if (sp.strikethrough) strikeCount++
                    if (sp.code) codeCount++
                    sp.color?.let { activeColors[idx] = it }
                    sp.highlight?.let { activeHighlights[idx] = it }
                    sp.linkUrl?.let { activeLinks[idx] = it }
                    sp.linkedDocId?.let { activeDocIds[idx] = it }
                } else {
                    if (sp.bold) boldCount--
                    if (sp.italic) italicCount--
                    if (sp.underline) underlineCount--
                    if (sp.strikethrough) strikeCount--
                    if (sp.code) codeCount--
                    if (sp.color != null) activeColors.remove(idx)
                    if (sp.highlight != null) activeHighlights.remove(idx)
                    if (sp.linkUrl != null) activeLinks.remove(idx)
                    if (sp.linkedDocId != null) activeDocIds.remove(idx)
                }
            }
            prevPos = pos
        }
        return result
    }

    fun styleAt(spans: List<InlineSpan>, cursor: Int): InlineStyle {
        if (spans.isEmpty()) return InlineStyle()
        val probe = if (cursor > 0) cursor - 1 else 0
        val match = spans.firstOrNull { probe in it.start until it.end } ?: return InlineStyle()
        return InlineStyle(
            bold = match.bold,
            italic = match.italic,
            color = match.color.cleanColor(),
            underline = match.underline,
            strikethrough = match.strikethrough,
            code = match.code,
            highlight = match.highlight.cleanColor(),
            linkUrl = match.linkUrl.cleanMeta(),
            linkedDocId = match.linkedDocId.cleanMeta()
        )
    }

    /**
     * Typing style when the caret is collapsed.
     * Inherits a span's style ONLY when the caret sits strictly inside that span,
     * so placing or landing the caret right after `**bold**` or `*italic*` returns normal text.
     */
    fun typingStyleAtCursor(spans: List<InlineSpan>, cursor: Int): InlineStyle {
        if (spans.isEmpty() || cursor <= 0) return InlineStyle()
        val match = spans.firstOrNull { cursor > it.start && cursor < it.end } ?: return InlineStyle()
        return InlineStyle(
            bold = match.bold,
            italic = match.italic,
            color = match.color.cleanColor(),
            underline = match.underline,
            strikethrough = match.strikethrough,
            code = match.code,
            highlight = match.highlight.cleanColor(),
            linkUrl = match.linkUrl.cleanMeta(),
            linkedDocId = match.linkedDocId.cleanMeta()
        )
    }

    fun styleForRange(spans: List<InlineSpan>, start: Int, end: Int): InlineStyle {
        val s = minOf(start, end)
        val e = maxOf(start, end)
        if (s == e) return styleAt(spans, s)
        val maxSpanEnd = spans.maxOfOrNull { it.end } ?: 0
        val base = normalize(spans, maxOf(e, maxSpanEnd))
        val overlapping = base.filter { it.end > s && it.start < e }.sortedBy { it.start }
        if (overlapping.isEmpty()) return InlineStyle()
        var pos = s
        var allBold = true
        var allItalic = true
        var allUnderline = true
        var allStrike = true
        var allCode = true
        var commonColor: String? = null
        var commonHighlight: String? = null
        var commonLink: String? = null
        var commonDocId: String? = null
        var metaSeen = false
        for (sp in overlapping) {
            if (sp.end <= pos) continue
            if (sp.start > pos) return InlineStyle()
            val segEnd = minOf(sp.end, e)
            if (!sp.bold) allBold = false
            if (!sp.italic) allItalic = false
            if (!sp.underline) allUnderline = false
            if (!sp.strikethrough) allStrike = false
            if (!sp.code) allCode = false
            val c = sp.color.cleanColor()
            val hl = sp.highlight.cleanColor()
            val url = sp.linkUrl.cleanMeta()
            val docId = sp.linkedDocId.cleanMeta()
            if (!metaSeen) {
                commonColor = c
                commonHighlight = hl
                commonLink = url
                commonDocId = docId
                metaSeen = true
            } else {
                if (commonColor != c) commonColor = null
                if (commonHighlight != hl) commonHighlight = null
                if (commonLink != url) commonLink = null
                if (commonDocId != docId) commonDocId = null
            }
            pos = maxOf(pos, segEnd)
            if (pos >= e) break
        }
        if (pos < e) return InlineStyle()
        return InlineStyle(
            bold = allBold,
            italic = allItalic,
            color = commonColor,
            underline = allUnderline,
            strikethrough = allStrike,
            code = allCode,
            highlight = commonHighlight,
            linkUrl = commonLink,
            linkedDocId = commonDocId
        )
    }

    internal fun transformRange(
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
        val out = ArrayList<InlineSpan>(base.size + 3)
        var pos = 0
        var idx = 0
        val emptyStyle = InlineStyle()

        fun emit(segStart: Int, segEnd: Int, style: InlineStyle) {
            if (segStart >= segEnd) return
            val c = style.color.cleanColor()
            val hl = style.highlight.cleanColor()
            val url = style.linkUrl.cleanMeta()
            val docId = style.linkedDocId.cleanMeta()
            if (!hasAnyStyle(style.bold, style.italic, c, style.underline, style.strikethrough, style.code, hl, url, docId)) return
            val prev = out.lastOrNull()
            if (prev != null && prev.end == segStart &&
                prev.bold == style.bold && prev.italic == style.italic && prev.color == c &&
                prev.underline == style.underline && prev.strikethrough == style.strikethrough &&
                prev.code == style.code && prev.highlight == hl &&
                prev.linkUrl == url && prev.linkedDocId == docId
            ) {
                out[out.lastIndex] = prev.copy(end = segEnd)
            } else {
                out.add(
                    InlineSpan(
                        start = segStart,
                        end = segEnd,
                        bold = style.bold,
                        italic = style.italic,
                        color = c,
                        underline = style.underline,
                        strikethrough = style.strikethrough,
                        code = style.code,
                        highlight = hl,
                        linkUrl = url,
                        linkedDocId = docId
                    )
                )
            }
        }

        val transformedEmpty by lazy(LazyThreadSafetyMode.NONE) { transform(emptyStyle) }

        while (idx < base.size) {
            val sp = base[idx++]
            if (sp.start > pos) {
                val gStart = pos
                val gEnd = sp.start
                if (gEnd <= s || gStart >= e) {
                    // Gap outside transform range stays empty.
                } else {
                    val oStart = maxOf(gStart, s)
                    val oEnd = minOf(gEnd, e)
                    emit(oStart, oEnd, transformedEmpty)
                }
                pos = gEnd
            }
            val spStyle = InlineStyle(
                bold = sp.bold,
                italic = sp.italic,
                color = sp.color,
                underline = sp.underline,
                strikethrough = sp.strikethrough,
                code = sp.code,
                highlight = sp.highlight,
                linkUrl = sp.linkUrl,
                linkedDocId = sp.linkedDocId
            )
            if (sp.end <= s || sp.start >= e) {
                emit(sp.start, sp.end, spStyle)
            } else {
                if (sp.start < s) emit(sp.start, s, spStyle)
                val oStart = maxOf(sp.start, s)
                val oEnd = minOf(sp.end, e)
                emit(oStart, oEnd, transform(spStyle))
                if (sp.end > e) emit(e, sp.end, spStyle)
            }
            pos = sp.end
        }
        if (pos < e) {
            val oStart = maxOf(pos, s)
            emit(oStart, e, transformedEmpty)
        }
        return out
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

    fun toggleUnderline(spans: List<InlineSpan>, start: Int, end: Int, textLength: Int): List<InlineSpan> {
        val s = minOf(start, end).coerceIn(0, textLength)
        val e = maxOf(start, end).coerceIn(s, textLength)
        val base = normalize(spans, textLength)
        val target = !styleForRange(base, s, e).underline
        return transformRange(base, s, e, textLength) { it.copy(underline = target) }
    }

    fun toggleStrikethrough(spans: List<InlineSpan>, start: Int, end: Int, textLength: Int): List<InlineSpan> {
        val s = minOf(start, end).coerceIn(0, textLength)
        val e = maxOf(start, end).coerceIn(s, textLength)
        val base = normalize(spans, textLength)
        val target = !styleForRange(base, s, e).strikethrough
        return transformRange(base, s, e, textLength) { it.copy(strikethrough = target) }
    }

    fun toggleCode(spans: List<InlineSpan>, start: Int, end: Int, textLength: Int): List<InlineSpan> {
        val s = minOf(start, end).coerceIn(0, textLength)
        val e = maxOf(start, end).coerceIn(s, textLength)
        val base = normalize(spans, textLength)
        val target = !styleForRange(base, s, e).code
        return transformRange(base, s, e, textLength) { it.copy(code = target) }
    }

    fun applyColor(spans: List<InlineSpan>, start: Int, end: Int, color: String?, textLength: Int): List<InlineSpan> {
        val clean = color.cleanColor()
        return transformRange(spans, start, end, textLength) { it.copy(color = clean) }
    }

    fun applyHighlight(spans: List<InlineSpan>, start: Int, end: Int, highlight: String?, textLength: Int): List<InlineSpan> {
        val clean = highlight.cleanColor()
        return transformRange(spans, start, end, textLength) { it.copy(highlight = clean) }
    }

    fun applyLink(spans: List<InlineSpan>, start: Int, end: Int, linkUrl: String?, textLength: Int): List<InlineSpan> {
        val clean = linkUrl.cleanMeta()
        return transformRange(spans, start, end, textLength) { it.copy(linkUrl = clean) }
    }

    fun applyWikilink(spans: List<InlineSpan>, start: Int, end: Int, linkedDocId: String?, textLength: Int): List<InlineSpan> {
        val clean = linkedDocId.cleanMeta()
        return transformRange(spans, start, end, textLength) { it.copy(linkedDocId = clean) }
    }

    fun applyEdit(
        oldText: String,
        oldSpans: List<InlineSpan>,
        newText: String,
        activeStyle: InlineStyle,
        newCursor: Int = -1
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
        if (newCursor >= 0) {
            if (prefix + suffix == oldLen && newLen > oldLen) {
                val insertedLen = newLen - oldLen
                val expectedStart = newCursor - insertedLen
                if (expectedStart in 0 until prefix &&
                    oldText.substring(expectedStart, prefix) == newText.substring(expectedStart + insertedLen, prefix + insertedLen)
                ) {
                    prefix = expectedStart
                    suffix = oldLen - prefix
                }
            } else if (prefix + suffix == newLen && oldLen > newLen) {
                val deletedLen = oldLen - newLen
                if (newCursor in 0 until prefix &&
                    oldText.substring(newCursor + deletedLen, prefix + deletedLen) == newText.substring(newCursor, prefix)
                ) {
                    prefix = newCursor
                    suffix = newLen - prefix
                }
            }
        }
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
        val cleanHighlight = activeStyle.highlight.cleanColor()
        val cleanLink = activeStyle.linkUrl.cleanMeta()
        val cleanDocId = activeStyle.linkedDocId.cleanMeta()
        if (insertedEnd > removedStart &&
            hasAnyStyle(
                activeStyle.bold, activeStyle.italic, cleanColor,
                activeStyle.underline, activeStyle.strikethrough, activeStyle.code,
                cleanHighlight, cleanLink, cleanDocId
            )
        ) {
            out.add(
                InlineSpan(
                    start = removedStart,
                    end = insertedEnd,
                    bold = activeStyle.bold,
                    italic = activeStyle.italic,
                    color = cleanColor,
                    underline = activeStyle.underline,
                    strikethrough = activeStyle.strikethrough,
                    code = activeStyle.code,
                    highlight = cleanHighlight,
                    linkUrl = cleanLink,
                    linkedDocId = cleanDocId
                )
            )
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

    private val INLINE_BOLD_END = Regex("""\*\*([^*\n]+?)\*\*$""")
    private val INLINE_ITALIC_END = Regex("""(?<!\*)\*([^*\s][^*\n]*?)(?<!\s)\*$|(?<!\*)\*([^*\s])\*$""")
    private val INLINE_STRIKE_END = Regex("""~~([^~\n]+?)~~$""")
    private val INLINE_CODE_END = Regex("""`([^`\n]+?)`$""")
    private val INLINE_HIGHLIGHT_END = Regex("""==([^=\n]+?)==$""")
    private val INLINE_LINK_END = Regex("""\[([^\]\n]+)\]\((https?://[^\s)]+)\)$""")

    /**
     * Checks if the text ending immediately at [cursorPos] completes an inline Markdown token
     * (`**bold**`, `*italic*`, `~~strike~~`, `` `code` ``, `==highlight==`, `[label](url)`).
     */
    fun convertInlineMarkdown(
        text: String,
        spans: List<InlineSpan>,
        cursorPos: Int
    ): InlineMarkdownResult? {
        if (cursorPos < 3 || cursorPos > text.length) return null
        val prefix = text.substring(0, cursorPos)
        val suffix = text.substring(cursorPos)

        fun applyReplacement(
            matchStart: Int,
            matchEnd: Int,
            innerStart: Int,
            inner: String,
            styleApply: (InlineStyle) -> InlineStyle
        ): InlineMarkdownResult {
            val newText = text.substring(0, matchStart) + inner + suffix
            val innerLen = inner.length
            val innerEnd = (innerStart + innerLen).coerceIn(innerStart, matchEnd)
            val delta = innerLen - (matchEnd - matchStart)
            val adjusted = ArrayList<InlineSpan>(spans.size + 1)
            for (sp in spans) {
                // Before matched token
                if (sp.start < matchStart) {
                    adjusted.add(sp.copy(start = sp.start, end = minOf(sp.end, matchStart)))
                }
                // Overlapping inner content — shift into [matchStart, matchStart + innerLen)
                val ovStart = maxOf(sp.start, innerStart)
                val ovEnd = minOf(sp.end, innerEnd)
                if (ovStart < ovEnd) {
                    val shift = matchStart - innerStart
                    adjusted.add(sp.copy(start = ovStart + shift, end = ovEnd + shift))
                }
                // After matched token
                if (sp.end > matchEnd) {
                    adjusted.add(sp.copy(start = maxOf(sp.start, matchEnd) + delta, end = sp.end + delta))
                }
            }
            val normalized = transformRange(
                adjusted,
                matchStart,
                matchStart + innerLen,
                newText.length,
                styleApply
            )
            return InlineMarkdownResult(newText, normalized, matchStart + innerLen)
        }

        // Order matters: check ** before *, and links / code / strike / highlight independently.
        INLINE_LINK_END.find(prefix)?.let { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            if (label.isNotEmpty() && url.isNotEmpty()) {
                return applyReplacement(m.range.first, cursorPos, m.range.first + 1, label) { it.copy(linkUrl = url) }
            }
        }
        INLINE_BOLD_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotBlank()) {
                return applyReplacement(m.range.first, cursorPos, m.range.first + 2, inner) { it.copy(bold = true) }
            }
        }
        INLINE_STRIKE_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotBlank()) {
                return applyReplacement(m.range.first, cursorPos, m.range.first + 2, inner) { it.copy(strikethrough = true) }
            }
        }
        INLINE_HIGHLIGHT_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotBlank()) {
                return applyReplacement(m.range.first, cursorPos, m.range.first + 2, inner) { it.copy(highlight = "yellow") }
            }
        }
        INLINE_CODE_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotEmpty()) {
                return applyReplacement(m.range.first, cursorPos, m.range.first + 1, inner) { it.copy(code = true) }
            }
        }
        INLINE_ITALIC_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1].ifEmpty { m.groupValues[2] }
            if (inner.isNotEmpty()) {
                return applyReplacement(m.range.first, cursorPos, m.range.first + 1, inner) { it.copy(italic = true) }
            }
        }
        return null
    }
}
