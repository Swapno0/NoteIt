package com.noteit.app.documents

import java.util.UUID

sealed interface EditorSegment {
    val key: String

    data class TextRun(val runKey: String, val blocks: List<TextBlock>) : EditorSegment {
        override val key: String get() = "run-$runKey"
    }

    data class CardBlock(val block: TextBlock) : EditorSegment {
        override val key: String get() = "card-${block.id}"
    }
}

data class JoinedRun(
    val text: String,
    val ranges: List<IntRange>
) {
    fun blockIndexForOffset(offset: Int): Int {
        if (ranges.isEmpty()) return 0
        val clamped = offset.coerceIn(0, text.length)
        for (i in ranges.indices) {
            val r = ranges[i]
            if (clamped <= r.last) return i
        }
        return ranges.lastIndex
    }

    fun localOffset(blockIndex: Int, globalOffset: Int): Int {
        val r = ranges.getOrNull(blockIndex) ?: return 0
        return (globalOffset - r.first).coerceIn(0, (r.last - r.first).coerceAtLeast(0))
    }

    fun globalOffset(blockIndex: Int, localOffset: Int): Int {
        val r = ranges.getOrNull(blockIndex) ?: return 0
        val maxLen = (r.last - r.first).coerceAtLeast(0)
        return r.first + localOffset.coerceIn(0, maxLen)
    }
}

sealed interface RunSpecialAction {
    data object None : RunSpecialAction
    data object OpenProperties : RunSpecialAction
    data class ConvertBlockKind(val blockId: String, val kind: TextBlockKind) : RunSpecialAction
    data class InsertAfter(val afterBlockId: String, val kind: TextBlockKind) : RunSpecialAction
}

data class RunEditResult(
    val blocks: List<TextBlock>,
    val newSelection: IntRange? = null,
    val specialAction: RunSpecialAction = RunSpecialAction.None,
    val resetTypingStyle: Boolean = false
)

data class WikilinkTrigger(
    val blockId: String,
    val globalStart: Int,
    val globalEnd: Int,
    val query: String
)

enum class RunFormatOp {
    BOLD, ITALIC, UNDERLINE, STRIKETHROUGH, CODE,
    COLOR, HIGHLIGHT, LINK,
    ALIGN_LEFT, ALIGN_CENTER, ALIGN_RIGHT
}

/**
 * Pure Kotlin codec that groups consecutive text-like blocks into a single continuous string
 * for native Android EditText editing while keeping block IDs, rich-text spans, and collapsed
 * hidden descendants intact.
 */
object ContinuousRunCodec {

    fun partition(visibleBlocks: List<TextBlock>): List<EditorSegment> {
        if (visibleBlocks.isEmpty()) return emptyList()
        val segments = ArrayList<EditorSegment>()
        val currentRun = ArrayList<TextBlock>()
        var currentAnchorKey = "start"
        fun flushRun() {
            if (currentRun.isNotEmpty()) {
                val copy = currentRun.toList()
                segments.add(EditorSegment.TextRun(runKey = currentAnchorKey, blocks = copy))
                currentRun.clear()
            }
        }
        for (block in visibleBlocks) {
            if (TextEditing.isContinuousTextKind(block.kind)) {
                currentRun.add(block)
            } else {
                flushRun()
                segments.add(EditorSegment.CardBlock(block))
                currentAnchorKey = "after-${block.id}"
            }
        }
        flushRun()
        return segments
    }

    fun join(blocks: List<TextBlock>): JoinedRun {
        if (blocks.isEmpty()) return JoinedRun("", emptyList())
        val sb = StringBuilder()
        val ranges = ArrayList<IntRange>(blocks.size)
        for (i in blocks.indices) {
            if (i > 0) sb.append('\n')
            val start = sb.length
            sb.append(blocks[i].text)
            val end = sb.length
            ranges.add(start..end)
        }
        return JoinedRun(sb.toString(), ranges)
    }

    fun applyTextChange(
        oldBlocks: List<TextBlock>,
        oldText: String,
        newText: String,
        newCursor: Int,
        activeStyle: InlineStyle,
        isFirstBlockInDoc: Boolean,
        hasExistingProperties: Boolean,
        precomputedJoined: JoinedRun? = null
    ): RunEditResult {
        if (oldBlocks.isEmpty()) return RunEditResult(oldBlocks)
        if (oldText == newText) return RunEditResult(oldBlocks)

        val joined = if (precomputedJoined != null && precomputedJoined.text == oldText && precomputedJoined.ranges.size == oldBlocks.size) {
            precomputedJoined
        } else {
            join(oldBlocks)
        }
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

        // Cursor-aware disambiguation for repeated characters / newlines (e.g. pressing Enter on an empty list line above or below other empty lines).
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

        val removedStart = prefix
        val removedEnd = oldLen - suffix
        val insertedText = newText.substring(prefix, newLen - suffix)
        val removedText = oldText.substring(removedStart, removedEnd)

        val firstIdx = joined.blockIndexForOffset(removedStart)
        val lastIdx = joined.blockIndexForOffset(removedEnd)

        // Fast path: edit stays within a single paragraph and adds/removes no newlines.
        if (firstIdx == lastIdx && !insertedText.contains('\n') && !removedText.contains('\n')) {
            val block = oldBlocks[firstIdx]
            val r = joined.ranges[firstIdx]
            val localStart = (removedStart - r.first).coerceIn(0, block.text.length)
            val localEnd = (removedEnd - r.first).coerceIn(localStart, block.text.length)
            val updatedLocalText = block.text.substring(0, localStart) + insertedText + block.text.substring(localEnd)
            val localCursor = (newCursor - r.first).coerceIn(0, updatedLocalText.length)
            val updatedSpans = RichText.applyEdit(block.text, block.spans, updatedLocalText, activeStyle, newCursor = localCursor)

            // 1. Check `---` on first block of document -> open Properties card.
            if (isFirstBlockInDoc && firstIdx == 0 && !hasExistingProperties && updatedLocalText == "---") {
                val cleared = block.copy(text = "", spans = emptyList())
                val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, cleared) }
                return RunEditResult(
                    blocks = nextBlocks,
                    newSelection = r.first..r.first,
                    specialAction = RunSpecialAction.OpenProperties
                )
            }

            // 2. Check leading Markdown block prefix shortcut (only when typing one character, skip in CODE).
            if (block.kind != TextBlockKind.CODE && insertedText.length == 1 && removedText.isEmpty() && localEnd == block.text.length) {
                val mdKind = TextEditing.markdown(updatedLocalText)
                if (mdKind != null) {
                    if (TextEditing.isContinuousTextKind(mdKind)) {
                        val converted = block.copy(kind = mdKind, text = "", spans = emptyList(), collapsed = false)
                        val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, converted) }
                        return RunEditResult(
                            blocks = nextBlocks,
                            newSelection = r.first..r.first
                        )
                    } else {
                        val cleared = block.copy(text = "", spans = emptyList())
                        val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, cleared) }
                        return RunEditResult(
                            blocks = nextBlocks,
                            newSelection = r.first..r.first,
                            specialAction = RunSpecialAction.ConvertBlockKind(block.id, mdKind)
                        )
                    }
                }
            }

            // 3. Check live inline Markdown conversion when cursor is at closing token (skip in CODE).
            if (block.kind != TextBlockKind.CODE && insertedText.isNotEmpty() && insertedText.length <= 2 && removedText.isEmpty()) {
                val converted = RichText.convertInlineMarkdown(updatedLocalText, updatedSpans, localCursor)
                if (converted != null) {
                    val updatedBlock = block.copy(text = converted.text, spans = converted.spans)
                    val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, updatedBlock) }
                    val globalCursor = r.first + converted.cursor
                    return RunEditResult(
                        blocks = nextBlocks,
                        newSelection = globalCursor..globalCursor,
                        resetTypingStyle = true
                    )
                }
            }

            val updatedBlock = block.copy(text = updatedLocalText, spans = updatedSpans)
            val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, updatedBlock) }
            return RunEditResult(blocks = nextBlocks)
        }

        // Single newline Enter inside one paragraph.
        if (firstIdx == lastIdx && insertedText == "\n" && removedText.isEmpty()) {
            val block = oldBlocks[firstIdx]
            val r = joined.ranges[firstIdx]
            val splitAt = (removedStart - r.first).coerceIn(0, block.text.length)
            val before = block.text.substring(0, splitAt)
            val after = block.text.substring(splitAt)

            // Slash command on Enter.
            if (after.isEmpty()) {
                val matched = TextEditing.matchCommand(before)
                if (matched != null) {
                    if (TextEditing.isContinuousTextKind(matched)) {
                        val converted = block.copy(kind = matched, text = "", spans = emptyList(), collapsed = false)
                        val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, converted) }
                        return RunEditResult(nextBlocks, newSelection = r.first..r.first)
                    } else {
                        val cleared = block.copy(text = "", spans = emptyList())
                        val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, cleared) }
                        return RunEditResult(
                            nextBlocks,
                            newSelection = r.first..r.first,
                            specialAction = RunSpecialAction.ConvertBlockKind(block.id, matched)
                        )
                    }
                }
            }

            // Enter on empty list/quote/toggle/callout/code line exits back to plain paragraph.
            if (before.isBlank() && after.isEmpty() &&
                block.kind in listOf(
                    TextBlockKind.BULLET,
                    TextBlockKind.NUMBER,
                    TextBlockKind.TODO,
                    TextBlockKind.TOGGLE,
                    TextBlockKind.QUOTE,
                    TextBlockKind.CALLOUT,
                    TextBlockKind.CODE
                )
            ) {
                val plain = block.copy(
                    kind = TextBlockKind.TEXT,
                    text = "",
                    spans = emptyList(),
                    depth = 0,
                    checked = false,
                    collapsed = false,
                    language = ""
                )
                val nextBlocks = oldBlocks.toMutableList().apply { set(firstIdx, plain) }
                return RunEditResult(nextBlocks, newSelection = r.first..r.first)
            }

            val (beforeSpans, afterSpans) = RichText.split(block.spans, splitAt, after.length)
            val nextKind = when (block.kind) {
                TextBlockKind.BULLET, TextBlockKind.NUMBER, TextBlockKind.TODO, TextBlockKind.CODE -> block.kind
                else -> TextBlockKind.TEXT
            }
            val nextDepth = (block.depth + if (block.kind == TextBlockKind.TOGGLE) 1 else 0).coerceAtMost(6)
            val updatedCurrent = block.copy(
                text = before,
                spans = beforeSpans,
                collapsed = if (block.kind == TextBlockKind.TOGGLE) false else block.collapsed
            )
            val newBlock = TextBlock(
                id = UUID.randomUUID().toString(),
                kind = nextKind,
                text = after,
                depth = nextDepth,
                textColor = block.textColor,
                alignment = block.alignment,
                spans = afterSpans,
                language = if (nextKind == TextBlockKind.CODE) block.language else ""
            )
            val nextBlocks = oldBlocks.toMutableList().apply {
                set(firstIdx, updatedCurrent)
                add(firstIdx + 1, newBlock)
            }
            val nextCursor = r.first + before.length + 1
            return RunEditResult(nextBlocks, newSelection = nextCursor..nextCursor)
        }

        // General multi-block deletion, backspace merge, or multi-line paste.
        val firstBlock = oldBlocks[firstIdx]
        val lastBlock = oldBlocks[lastIdx]
        val firstRange = joined.ranges[firstIdx]
        val lastRange = joined.ranges[lastIdx]
        val prefixInFirst = (removedStart - firstRange.first).coerceIn(0, firstBlock.text.length)
        val suffixStartInLast = (removedEnd - lastRange.first).coerceIn(0, lastBlock.text.length)

        val headText = firstBlock.text.substring(0, prefixInFirst)
        val tailText = lastBlock.text.substring(suffixStartInLast)
        val (headSpans, _) = RichText.split(firstBlock.spans, prefixInFirst, (firstBlock.text.length - prefixInFirst).coerceAtLeast(0))
        val (_, tailSpans) = RichText.split(lastBlock.spans, suffixStartInLast, tailText.length)

        val insertedLines = insertedText.split('\n')
        val replacement = ArrayList<TextBlock>(insertedLines.size)
        if (insertedLines.size == 1) {
            val mid = insertedLines[0]
            val mergedText = headText + mid + tailText
            val shiftedTail = tailSpans.map {
                it.copy(start = it.start + headText.length + mid.length, end = it.end + headText.length + mid.length)
            }
            val midSpans = if (mid.isNotEmpty() && !activeStyle.isEmpty) {
                listOf(
                    InlineSpan(
                        start = headText.length,
                        end = headText.length + mid.length,
                        bold = activeStyle.bold,
                        italic = activeStyle.italic,
                        color = activeStyle.color,
                        underline = activeStyle.underline,
                        strikethrough = activeStyle.strikethrough,
                        code = activeStyle.code,
                        highlight = activeStyle.highlight,
                        linkUrl = activeStyle.linkUrl,
                        linkedDocId = activeStyle.linkedDocId
                    )
                )
            } else emptyList()
            val mergedSpans = RichText.normalize(headSpans + midSpans + shiftedTail, mergedText.length)
            replacement.add(firstBlock.copy(text = mergedText, spans = mergedSpans))
        } else {
            // First segment stays on firstBlock.
            val firstMid = insertedLines.first()
            val firstMergedText = headText + firstMid
            val firstMidSpans = if (firstMid.isNotEmpty() && !activeStyle.isEmpty) {
                listOf(
                    InlineSpan(
                        start = headText.length,
                        end = firstMergedText.length,
                        bold = activeStyle.bold,
                        italic = activeStyle.italic,
                        color = activeStyle.color,
                        underline = activeStyle.underline,
                        strikethrough = activeStyle.strikethrough,
                        code = activeStyle.code,
                        highlight = activeStyle.highlight,
                        linkUrl = activeStyle.linkUrl,
                        linkedDocId = activeStyle.linkedDocId
                    )
                )
            } else emptyList()
            replacement.add(
                firstBlock.copy(
                    text = firstMergedText,
                    spans = RichText.normalize(headSpans + firstMidSpans, firstMergedText.length)
                )
            )
            // Middle lines inherit CODE/CALLOUT when pasting inside one, otherwise plain paragraphs.
            val preserveBlockKind = firstIdx == lastIdx &&
                (firstBlock.kind == TextBlockKind.CODE || firstBlock.kind == TextBlockKind.CALLOUT)
            val midKind = if (preserveBlockKind) firstBlock.kind else TextBlockKind.TEXT
            val midLang = if (preserveBlockKind) firstBlock.language else ""
            for (k in 1 until insertedLines.lastIndex) {
                val line = insertedLines[k]
                val spans = if (line.isNotEmpty() && !activeStyle.isEmpty) {
                    RichText.normalize(
                        listOf(
                            InlineSpan(
                                start = 0,
                                end = line.length,
                                bold = activeStyle.bold,
                                italic = activeStyle.italic,
                                color = activeStyle.color,
                                underline = activeStyle.underline,
                                strikethrough = activeStyle.strikethrough,
                                code = activeStyle.code,
                                highlight = activeStyle.highlight,
                                linkUrl = activeStyle.linkUrl,
                                linkedDocId = activeStyle.linkedDocId
                            )
                        ),
                        line.length
                    )
                } else emptyList()
                replacement.add(
                    TextBlock(
                        id = UUID.randomUUID().toString(),
                        kind = midKind,
                        text = line,
                        depth = firstBlock.depth,
                        alignment = firstBlock.alignment,
                        spans = spans,
                        language = midLang
                    )
                )
            }
            // Last segment merges with tailText; keep lastBlock's ID when crossing blocks.
            val lastMid = insertedLines.last()
            val lastMergedText = lastMid + tailText
            val shiftedTail = tailSpans.map {
                it.copy(start = it.start + lastMid.length, end = it.end + lastMid.length)
            }
            val lastMidSpans = if (lastMid.isNotEmpty() && !activeStyle.isEmpty) {
                listOf(
                    InlineSpan(
                        start = 0,
                        end = lastMid.length,
                        bold = activeStyle.bold,
                        italic = activeStyle.italic,
                        color = activeStyle.color,
                        underline = activeStyle.underline,
                        strikethrough = activeStyle.strikethrough,
                        code = activeStyle.code,
                        highlight = activeStyle.highlight,
                        linkUrl = activeStyle.linkUrl,
                        linkedDocId = activeStyle.linkedDocId
                    )
                )
            } else emptyList()
            val normalizedLast = RichText.normalize(lastMidSpans + shiftedTail, lastMergedText.length)
            replacement.add(
                if (firstIdx != lastIdx) {
                    lastBlock.copy(text = lastMergedText, spans = normalizedLast)
                } else {
                    TextBlock(
                        id = UUID.randomUUID().toString(),
                        kind = midKind,
                        text = lastMergedText,
                        depth = firstBlock.depth,
                        alignment = firstBlock.alignment,
                        spans = normalizedLast,
                        language = midLang
                    )
                }
            )
        }

        val nextBlocks = ArrayList<TextBlock>(oldBlocks.size - (lastIdx - firstIdx) + replacement.size)
        for (i in 0 until firstIdx) nextBlocks.add(oldBlocks[i])
        nextBlocks.addAll(replacement)
        for (i in lastIdx + 1 until oldBlocks.size) nextBlocks.add(oldBlocks[i])
        return RunEditResult(blocks = nextBlocks)
    }

    fun styleForGlobalRange(
        blocks: List<TextBlock>,
        selStart: Int,
        selEnd: Int,
        precomputedJoined: JoinedRun? = null
    ): InlineStyle {
        if (blocks.isEmpty()) return InlineStyle()
        val joined = precomputedJoined?.takeIf { it.ranges.size == blocks.size } ?: join(blocks)
        val s = minOf(selStart, selEnd).coerceIn(0, joined.text.length)
        val e = maxOf(selStart, selEnd).coerceIn(s, joined.text.length)
        if (s == e) {
            val idx = joined.blockIndexForOffset(s)
            val local = joined.localOffset(idx, s)
            return RichText.typingStyleAtCursor(blocks[idx].spans, local)
        }
        val firstIdx = joined.blockIndexForOffset(s)
        val lastIdx = joined.blockIndexForOffset(e)
        if (firstIdx == lastIdx) {
            val ls = joined.localOffset(firstIdx, s)
            val le = joined.localOffset(firstIdx, e)
            return RichText.styleForRange(blocks[firstIdx].spans, ls, le)
        }
        val sliceStyles = ArrayList<InlineStyle>()
        for (i in firstIdx..lastIdx) {
            val b = blocks[i]
            val r = joined.ranges[i]
            val ls = (s - r.first).coerceIn(0, b.text.length)
            val le = (e - r.first).coerceIn(ls, b.text.length)
            if (le > ls) {
                sliceStyles.add(RichText.styleForRange(b.spans, ls, le))
            }
        }
        if (sliceStyles.isEmpty()) return InlineStyle()
        val first = sliceStyles.first()
        return InlineStyle(
            bold = sliceStyles.all { it.bold },
            italic = sliceStyles.all { it.italic },
            underline = sliceStyles.all { it.underline },
            strikethrough = sliceStyles.all { it.strikethrough },
            code = sliceStyles.all { it.code },
            color = first.color?.takeIf { c -> sliceStyles.all { it.color == c } },
            highlight = first.highlight?.takeIf { h -> sliceStyles.all { it.highlight == h } },
            linkUrl = first.linkUrl?.takeIf { u -> sliceStyles.all { it.linkUrl == u } },
            linkedDocId = first.linkedDocId?.takeIf { id -> sliceStyles.all { it.linkedDocId == id } }
        )
    }

    fun linkAtOffset(
        blocks: List<TextBlock>,
        offset: Int,
        precomputedJoined: JoinedRun? = null
    ): Pair<IntRange, String>? {
        if (blocks.isEmpty()) return null
        val joined = precomputedJoined?.takeIf { it.ranges.size == blocks.size } ?: join(blocks)
        val idx = joined.blockIndexForOffset(offset)
        val block = blocks[idx]
        val r = joined.ranges[idx]
        val local = (offset - r.first).coerceIn(0, block.text.length)
        val probe = if (local > 0 && block.spans.none { local in it.start until it.end }) local - 1 else local
        val match = block.spans.firstOrNull { !it.linkUrl.isNullOrBlank() && probe in it.start until it.end }
            ?: return null
        val url = match.linkUrl ?: return null
        return (r.first + match.start)..(r.first + match.end) to url
    }

    fun wikilinkAtOffset(
        blocks: List<TextBlock>,
        offset: Int,
        precomputedJoined: JoinedRun? = null
    ): Pair<IntRange, String>? {
        if (blocks.isEmpty()) return null
        val joined = precomputedJoined?.takeIf { it.ranges.size == blocks.size } ?: join(blocks)
        val idx = joined.blockIndexForOffset(offset)
        val block = blocks[idx]
        val r = joined.ranges[idx]
        val local = (offset - r.first).coerceIn(0, block.text.length)
        val probe = if (local > 0 && block.spans.none { !it.linkedDocId.isNullOrBlank() && local in it.start until it.end }) local - 1 else local
        val match = block.spans.firstOrNull { !it.linkedDocId.isNullOrBlank() && probe in it.start until it.end }
            ?: return null
        val docId = match.linkedDocId ?: return null
        return (r.first + match.start)..(r.first + match.end) to docId
    }

    fun detectWikilinkQuery(
        blocks: List<TextBlock>,
        cursor: Int,
        precomputedJoined: JoinedRun? = null
    ): WikilinkTrigger? {
        if (blocks.isEmpty()) return null
        val joined = precomputedJoined?.takeIf { it.ranges.size == blocks.size } ?: join(blocks)
        val safeCursor = cursor.coerceIn(0, joined.text.length)
        val idx = joined.blockIndexForOffset(safeCursor)
        val block = blocks[idx]
        if (block.kind == TextBlockKind.CODE) return null
        val r = joined.ranges[idx]
        val localCursor = (safeCursor - r.first).coerceIn(0, block.text.length)
        if (localCursor < 2) return null
        val prefix = block.text.substring(0, localCursor)
        val openIdx = prefix.lastIndexOf("[[")
        if (openIdx < 0) return null
        val query = prefix.substring(openIdx + 2)
        if (query.length > 60 || query.contains('\n') || query.contains(']') || query.contains('[')) return null
        return WikilinkTrigger(
            blockId = block.id,
            globalStart = r.first + openIdx,
            globalEnd = r.first + localCursor,
            query = query
        )
    }

    fun insertWikilink(
        blocks: List<TextBlock>,
        globalStart: Int,
        globalEnd: Int,
        targetDocId: String,
        targetTitle: String
    ): RunEditResult {
        if (blocks.isEmpty()) return RunEditResult(blocks)
        val joined = join(blocks)
        val safeStart = globalStart.coerceIn(0, joined.text.length)
        val safeEnd = globalEnd.coerceIn(safeStart, joined.text.length)
        val idx = joined.blockIndexForOffset(safeStart)
        if (idx != joined.blockIndexForOffset(safeEnd)) return RunEditResult(blocks)
        val block = blocks[idx]
        val r = joined.ranges[idx]
        val ls = (safeStart - r.first).coerceIn(0, block.text.length)
        val le = (safeEnd - r.first).coerceIn(ls, block.text.length)
        val display = targetTitle.ifBlank { "Untitled document" }
        val newText = block.text.substring(0, ls) + display + block.text.substring(le)
        val shiftedSpans = ArrayList<InlineSpan>(block.spans.size + 1)
        val delta = display.length - (le - ls)
        for (sp in block.spans) {
            when {
                sp.end <= ls -> shiftedSpans.add(sp)
                sp.start >= le -> shiftedSpans.add(sp.copy(start = sp.start + delta, end = sp.end + delta))
                else -> {
                    if (sp.start < ls) shiftedSpans.add(sp.copy(start = sp.start, end = ls))
                    if (sp.end > le) shiftedSpans.add(sp.copy(start = ls + display.length, end = sp.end + delta))
                }
            }
        }
        shiftedSpans.add(InlineSpan(start = ls, end = ls + display.length, linkedDocId = targetDocId))
        val normalized = RichText.normalize(shiftedSpans, newText.length)
        val updated = blocks.toMutableList().apply { set(idx, block.copy(text = newText, spans = normalized)) }
        val nextCursor = r.first + ls + display.length
        return RunEditResult(
            blocks = updated,
            newSelection = nextCursor..nextCursor,
            resetTypingStyle = true
        )
    }

    fun applyFormatToRange(
        blocks: List<TextBlock>,
        selStart: Int,
        selEnd: Int,
        op: RunFormatOp,
        arg: String? = null
    ): List<TextBlock> {
        if (blocks.isEmpty()) return blocks
        val joined = join(blocks)
        val s = minOf(selStart, selEnd).coerceIn(0, joined.text.length)
        val e = maxOf(selStart, selEnd).coerceIn(s, joined.text.length)
        val firstIdx = joined.blockIndexForOffset(s)
        val lastIdx = joined.blockIndexForOffset(e)

        if (op == RunFormatOp.ALIGN_LEFT || op == RunFormatOp.ALIGN_CENTER || op == RunFormatOp.ALIGN_RIGHT) {
            val alignment = when (op) {
                RunFormatOp.ALIGN_CENTER -> "center"
                RunFormatOp.ALIGN_RIGHT -> "right"
                else -> "left"
            }
            return blocks.mapIndexed { idx, block ->
                if (idx in firstIdx..lastIdx) block.copy(alignment = alignment) else block
            }
        }

        if (s == e) {
            if (op == RunFormatOp.COLOR) {
                val color = arg.takeUnless { it.isNullOrBlank() } ?: "default"
                return blocks.mapIndexed { idx, block ->
                    if (idx == firstIdx) block.copy(textColor = color) else block
                }
            }
            return blocks
        }

        val currentStyle = styleForGlobalRange(blocks, s, e)
        val toggleBold = !currentStyle.bold
        val toggleItalic = !currentStyle.italic
        val toggleUnderline = !currentStyle.underline
        val toggleStrike = !currentStyle.strikethrough
        val toggleCode = !currentStyle.code

        return blocks.mapIndexed { idx, block ->
            if (idx !in firstIdx..lastIdx) return@mapIndexed block
            val r = joined.ranges[idx]
            val ls = (s - r.first).coerceIn(0, block.text.length)
            val le = (e - r.first).coerceIn(ls, block.text.length)
            if (le <= ls) return@mapIndexed block
            val updatedSpans = when (op) {
                RunFormatOp.BOLD -> RichText.transformRange(block.spans, ls, le, block.text.length) {
                    it.copy(bold = toggleBold)
                }
                RunFormatOp.ITALIC -> RichText.transformRange(block.spans, ls, le, block.text.length) {
                    it.copy(italic = toggleItalic)
                }
                RunFormatOp.UNDERLINE -> RichText.transformRange(block.spans, ls, le, block.text.length) {
                    it.copy(underline = toggleUnderline)
                }
                RunFormatOp.STRIKETHROUGH -> RichText.transformRange(block.spans, ls, le, block.text.length) {
                    it.copy(strikethrough = toggleStrike)
                }
                RunFormatOp.CODE -> RichText.transformRange(block.spans, ls, le, block.text.length) {
                    it.copy(code = toggleCode)
                }
                RunFormatOp.COLOR -> RichText.applyColor(block.spans, ls, le, arg, block.text.length)
                RunFormatOp.HIGHLIGHT -> RichText.applyHighlight(block.spans, ls, le, arg, block.text.length)
                RunFormatOp.LINK -> RichText.applyLink(block.spans, ls, le, arg, block.text.length)
                else -> block.spans
            }
            block.copy(spans = updatedSpans)
        }
    }

    /**
     * Splices [newRunBlocks] back into [allBlocks] in place of [oldRunBlocks] while keeping any
     * collapsed/hidden descendant blocks attached to their owning heading or toggle block.
     */
    fun replaceRunBlocks(
        allBlocks: List<TextBlock>,
        oldRunBlocks: List<TextBlock>,
        newRunBlocks: List<TextBlock>
    ): List<TextBlock> {
        if (oldRunBlocks.isEmpty()) return allBlocks
        val startIdx = allBlocks.indexOfFirst { it.id == oldRunBlocks.first().id }
        val endIdx = allBlocks.indexOfLast { it.id == oldRunBlocks.last().id }
        if (startIdx < 0 || endIdx < startIdx) return allBlocks

        val oldIds = oldRunBlocks.mapTo(HashSet()) { it.id }
        // Collect hidden blocks sitting between oldRunBlocks[i] and oldRunBlocks[i+1] in allBlocks.
        val hiddenAfter = LinkedHashMap<String, MutableList<TextBlock>>()
        var currentOwnerId: String? = null
        for (idx in startIdx..endIdx) {
            val b = allBlocks[idx]
            if (b.id in oldIds) {
                currentOwnerId = b.id
            } else if (currentOwnerId != null) {
                hiddenAfter.getOrPut(currentOwnerId) { mutableListOf() }.add(b)
            }
        }
        // Only collapsed TOGGLE blocks hide trailing descendants (headings do not collapse children).
        val lastOld = oldRunBlocks.last()
        var trailingEnd = endIdx + 1
        if (lastOld.kind == TextBlockKind.TOGGLE && lastOld.collapsed) {
            while (trailingEnd < allBlocks.size) {
                val candidate = allBlocks[trailingEnd]
                if (candidate.depth <= lastOld.depth) break
                hiddenAfter.getOrPut(lastOld.id) { mutableListOf() }.add(candidate)
                trailingEnd++
            }
        }

        val newIds = newRunBlocks.mapTo(HashSet()) { it.id }
        // Group hidden children of any removed owner onto the nearest preceding surviving owner (or leading list).
        val leadingRescued = ArrayList<TextBlock>()
        val rescuedAfter = HashMap<String, MutableList<TextBlock>>()
        var lastSurvivingId: String? = null
        for (oldBlock in oldRunBlocks) {
            val children = hiddenAfter[oldBlock.id]
            if (oldBlock.id in newIds) {
                lastSurvivingId = oldBlock.id
            } else if (!children.isNullOrEmpty()) {
                val anchor = lastSurvivingId
                if (anchor != null) {
                    rescuedAfter.getOrPut(anchor) { mutableListOf() }.addAll(children)
                } else {
                    leadingRescued.addAll(children)
                }
            }
        }

        val spliced = ArrayList<TextBlock>(newRunBlocks.size + hiddenAfter.values.sumOf { it.size })
        spliced.addAll(leadingRescued)
        for (b in newRunBlocks) {
            spliced.add(b)
            hiddenAfter[b.id]?.let { spliced.addAll(it) }
            rescuedAfter[b.id]?.let { spliced.addAll(it) }
        }

        val result = ArrayList<TextBlock>(allBlocks.size + spliced.size)
        for (i in 0 until startIdx) result.add(allBlocks[i])
        result.addAll(spliced)
        for (i in trailingEnd until allBlocks.size) result.add(allBlocks[i])
        return result
    }
}
