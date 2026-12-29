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
        val clamped = spans.mapNotNull { sp ->
            val s = sp.start.coerceIn(0, textLength)
            val e = sp.end.coerceIn(s, textLength)
            val c = sp.color.cleanColor()
            val hl = sp.highlight.cleanColor()
            val url = sp.linkUrl.cleanMeta()
            val docId = sp.linkedDocId.cleanMeta()
            if (s < e && hasAnyStyle(sp.bold, sp.italic, c, sp.underline, sp.strikethrough, sp.code, hl, url, docId)) {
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
            var underline = false
            var strikethrough = false
            var code = false
            var highlight: String? = null
            var linkUrl: String? = null
            var linkedDocId: String? = null
            for (sp in clamped) {
                if (sp.start <= a && sp.end >= b) {
                    if (sp.bold) bold = true
                    if (sp.italic) italic = true
                    if (sp.color != null) color = sp.color
                    if (sp.underline) underline = true
                    if (sp.strikethrough) strikethrough = true
                    if (sp.code) code = true
                    if (sp.highlight != null) highlight = sp.highlight
                    if (sp.linkUrl != null) linkUrl = sp.linkUrl
                    if (sp.linkedDocId != null) linkedDocId = sp.linkedDocId
                }
            }
            if (!hasAnyStyle(bold, italic, color, underline, strikethrough, code, highlight, linkUrl, linkedDocId)) continue
            val prev = result.lastOrNull()
            if (prev != null && prev.end == a &&
                prev.bold == bold && prev.italic == italic && prev.color == color &&
                prev.underline == underline && prev.strikethrough == strikethrough &&
                prev.code == code && prev.highlight == highlight &&
                prev.linkUrl == linkUrl && prev.linkedDocId == linkedDocId
            ) {
                result[result.lastIndex] = prev.copy(end = b)
            } else {
                result.add(
                    InlineSpan(
                        start = a,
                        end = b,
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
        val overlapping = spans.filter { it.end > s && it.start < e }.sortedBy { it.start }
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
            pos = segEnd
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
            val hl = updated.highlight.cleanColor()
            val url = updated.linkUrl.cleanMeta()
            val docId = updated.linkedDocId.cleanMeta()
            if (hasAnyStyle(updated.bold, updated.italic, c, updated.underline, updated.strikethrough, updated.code, hl, url, docId)) {
                out.add(
                    InlineSpan(
                        start = a,
                        end = b,
                        bold = updated.bold,
                        italic = updated.italic,
                        color = c,
                        underline = updated.underline,
                        strikethrough = updated.strikethrough,
                        code = updated.code,
                        highlight = hl,
                        linkUrl = url,
                        linkedDocId = docId
                    )
                )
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
            inner: String,
            styleApply: (InlineStyle) -> InlineStyle
        ): InlineMarkdownResult {
            val newText = text.substring(0, matchStart) + inner + suffix
            val innerLen = inner.length
            val delta = innerLen - (matchEnd - matchStart)
            val adjusted = ArrayList<InlineSpan>(spans.size + 1)
            for (sp in spans) {
                when {
                    sp.end <= matchStart -> adjusted.add(sp)
                    sp.start >= matchEnd -> adjusted.add(sp.copy(start = sp.start + delta, end = sp.end + delta))
                    else -> {
                        if (sp.start < matchStart) adjusted.add(sp.copy(start = sp.start, end = matchStart))
                        if (sp.end > matchEnd) adjusted.add(sp.copy(start = matchStart + innerLen, end = sp.end + delta))
                    }
                }
            }
            val addedStyle = styleApply(InlineStyle())
            val normalized = transformRange(
                adjusted + InlineSpan(
                    start = matchStart,
                    end = matchStart + innerLen,
                    bold = addedStyle.bold,
                    italic = addedStyle.italic,
                    color = addedStyle.color,
                    underline = addedStyle.underline,
                    strikethrough = addedStyle.strikethrough,
                    code = addedStyle.code,
                    highlight = addedStyle.highlight,
                    linkUrl = addedStyle.linkUrl,
                    linkedDocId = addedStyle.linkedDocId
                ),
                matchStart,
                matchStart + innerLen,
                newText.length
            ) { it }
            return InlineMarkdownResult(newText, normalized, matchStart + innerLen)
        }

        // Order matters: check ** before *, and links / code / strike / highlight independently.
        INLINE_LINK_END.find(prefix)?.let { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            if (label.isNotEmpty() && url.isNotEmpty()) {
                return applyReplacement(m.range.first, cursorPos, label) { it.copy(linkUrl = url) }
            }
        }
        INLINE_BOLD_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotBlank()) {
                return applyReplacement(m.range.first, cursorPos, inner) { it.copy(bold = true) }
            }
        }
        INLINE_STRIKE_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotBlank()) {
                return applyReplacement(m.range.first, cursorPos, inner) { it.copy(strikethrough = true) }
            }
        }
        INLINE_HIGHLIGHT_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotBlank()) {
                return applyReplacement(m.range.first, cursorPos, inner) { it.copy(highlight = "yellow") }
            }
        }
        INLINE_CODE_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1]
            if (inner.isNotEmpty()) {
                return applyReplacement(m.range.first, cursorPos, inner) { it.copy(code = true) }
            }
        }
        INLINE_ITALIC_END.find(prefix)?.let { m ->
            val inner = m.groupValues[1].ifEmpty { m.groupValues[2] }
            if (inner.isNotEmpty()) {
                return applyReplacement(m.range.first, cursorPos, inner) { it.copy(italic = true) }
            }
        }
        return null
    }
}
