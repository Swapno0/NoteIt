package com.noteit.app.documents

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.AlignmentSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.noteit.app.ui.theme.DocumentThemeTokens
import com.noteit.app.ui.theme.LocalDocumentTheme
import com.noteit.app.ui.theme.ThemeTypefaces
import kotlin.math.abs

sealed interface RunKeyAction {
    data object Undo : RunKeyAction
    data object Redo : RunKeyAction
    data object Bold : RunKeyAction
    data object Italic : RunKeyAction
    data object Underline : RunKeyAction
    data object Link : RunKeyAction
    data object Find : RunKeyAction
    data object QuickSwitcher : RunKeyAction
    data class SetKind(val blockId: String, val kind: TextBlockKind) : RunKeyAction
}

data class ContinuousFormatRequest(
    val runKey: String,
    val op: RunFormatOp,
    val arg: String? = null,
    val selStart: Int? = null,
    val selEnd: Int? = null,
    val seq: Int = 0
)

data class WikilinkInsertRequest(
    val runKey: String,
    val globalStart: Int,
    val globalEnd: Int,
    val targetDocId: String,
    val targetTitle: String,
    val seq: Int = 0
)

data class RunSelectionState(
    val runKey: String,
    val start: Int,
    val end: Int,
    val activeStyle: InlineStyle,
    val focusedBlockId: String,
    val selectedBlockIds: List<String> = emptyList(),
    val linkAtCursor: Pair<IntRange, String>? = null,
    val wikilinkAtCursor: Pair<IntRange, String>? = null
)

/** Marker interface so we only strip our own renderer spans and never touch IME composing spans. */
private interface DocRenderSpan

private class DocStyleSpan(style: Int) : StyleSpan(style), DocRenderSpan
private class DocUnderlineSpan : UnderlineSpan(), DocRenderSpan
private class DocStrikeSpan : StrikethroughSpan(), DocRenderSpan
private class DocForegroundSpan(color: Int) : ForegroundColorSpan(color), DocRenderSpan
private class DocBackgroundSpan(color: Int) : BackgroundColorSpan(color), DocRenderSpan
private class DocRelativeSizeSpan(prop: Float) : RelativeSizeSpan(prop), DocRenderSpan
private class DocTypefaceSpan(family: String) : TypefaceSpan(family), DocRenderSpan
private class DocAlignmentSpan(align: Layout.Alignment) : AlignmentSpan.Standard(align), DocRenderSpan

internal data class ParagraphSpanRange(
    val start: Int,
    val end: Int,
    val flags: Int
)

internal fun computeParagraphSpanRange(
    blockIndex: Int,
    blockCount: Int,
    blockRange: IntRange,
    textLength: Int
): ParagraphSpanRange? {
    val pStart = blockRange.first.coerceIn(0, textLength)
    val pEnd = blockRange.last.coerceIn(pStart, textLength)
    val paraEnd = if (blockIndex < blockCount - 1) {
        (pEnd + 1).coerceAtMost(textLength)
    } else {
        pEnd
    }
    return when {
        paraEnd > pStart -> ParagraphSpanRange(pStart, paraEnd, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        textLength == 0 && blockCount == 1 -> ParagraphSpanRange(0, 0, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        else -> null
    }
}

private class DocLeadingMarginSpan(marginPx: Int) : LeadingMarginSpan.Standard(marginPx), DocRenderSpan

private fun calloutAccent(lang: String, fallback: Int): Int = when (lang.lowercase()) {
    "tip" -> 0xFF31845B.toInt()
    "warning" -> 0xFFD66B19.toInt()
    "danger" -> 0xFFE05252.toInt()
    "info" -> 0xFF4C8BF5.toInt()
    else -> fallback
}

private data class DecorationPalette(
    val body: Int,
    val headingPrimary: Int,
    val headingTertiary: Int,
    val muted: Int,
    val link: Int,
    val indentGuide: Int,
    val completed: Int,
    val onCompleted: Int,
    val elevatedBg: Int,
    val findHighlight: Int,
    val findHighlightActive: Int
)

private fun DocumentThemeTokens.toPalette(): DecorationPalette = DecorationPalette(
    body = bodyTextColor.toArgb(),
    headingPrimary = headingPrimaryColor.toArgb(),
    headingTertiary = headingTertiaryColor.toArgb(),
    muted = mutedTextColor.toArgb(),
    link = linkColor.toArgb(),
    indentGuide = indentGuideColor.toArgb(),
    completed = completedTaskColor.toArgb(),
    onCompleted = Color.White.toArgb(),
    elevatedBg = elevatedSurface.copy(alpha = 0.72f).toArgb(),
    findHighlight = linkColor.copy(alpha = 0.24f).toArgb(),
    findHighlightActive = linkColor.copy(alpha = 0.50f).toArgb()
)

private fun replaceEditableMinimal(s: Editable, nextText: String) {
    val oldText = s.toString()
    if (oldText == nextText) return
    val oldLen = oldText.length
    val newLen = nextText.length
    var prefix = 0
    while (prefix < oldLen && prefix < newLen && oldText[prefix] == nextText[prefix]) prefix++
    var suffix = 0
    while (
        suffix < oldLen - prefix &&
        suffix < newLen - prefix &&
        oldText[oldLen - 1 - suffix] == nextText[newLen - 1 - suffix]
    ) suffix++
    s.replace(prefix, oldLen - suffix, nextText.substring(prefix, newLen - suffix))
}

@SuppressLint("AppCompatCustomView")
private class ContinuousEditText(context: Context) : EditText(context) {
    private var initialized = false
    var isProgrammaticUpdate = false
    var currentBlocks: List<TextBlock> = emptyList()
    var allDocBlocks: List<TextBlock> = emptyList()
    var currentJoined: JoinedRun = JoinedRun("", emptyList())
    var activeTypingStyle: InlineStyle = InlineStyle()
    var palette: DecorationPalette? = null
    var lastRenderedBlocks: List<TextBlock>? = null
    var lastRenderedAllBlocks: List<TextBlock>? = null
    var lastRenderedPalette: DecorationPalette? = null
    var lastRenderedFontTag: String? = null
    var lastRenderedFindMatches: List<FindMatch>? = null
    var lastRenderedActiveMatch: FindMatch? = null
    var lastAutoCorrectEnabled: Boolean? = null
    var awaitingEchoOldBlocks: List<TextBlock>? = null
    var awaitingEchoNewBlocks: List<TextBlock>? = null
    var densityScale: Float = resources.displayMetrics.density
    var indentStepPx: Int = (20f * densityScale).toInt()
    var onSelectionUpdate: (Int, Int) -> Unit = { _, _ -> }
    var onSwipeIndent: (blockId: String, out: Boolean) -> Unit = { _, _ -> }
    var onToggleTodo: (blockId: String) -> Unit = {}
    var onToggleCollapse: (blockId: String) -> Unit = {}
    var onDeleteBlock: (blockId: String) -> Unit = {}
    var onKeyAction: (RunKeyAction) -> Unit = {}
    var onIndentSelection: (blockIds: List<String>, out: Boolean) -> Unit = { _, _ -> }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var downBlockIndex = -1
    private var isPrefixTap = false
    private var currentListNumbers: IntArray = IntArray(0)
    private var lastRenderedListNumbers: IntArray = IntArray(0)
    private val decorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipRect = Rect()
    private val scratchRectF = RectF()
    private val scratchPath = Path()

    init {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        background = null
        gravity = Gravity.TOP or Gravity.START
        setPadding(
            (4f * densityScale).toInt(),
            (4f * densityScale).toInt(),
            (4f * densityScale).toInt(),
            (8f * densityScale).toInt()
        )
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setLineSpacing(0f, 1.38f)
        isVerticalScrollBarEnabled = false
        isNestedScrollingEnabled = false
        includeFontPadding = false
        minHeight = (36f * densityScale).toInt()
        initialized = true
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (!initialized) return
        if (!isProgrammaticUpdate && currentBlocks.isNotEmpty()) {
            onSelectionUpdate(selStart, selEnd)
        }
    }

    fun blockIndexAtY(localY: Float): Int {
        val lay = layout ?: return -1
        if (currentBlocks.isEmpty()) return -1
        val yInLayout = (localY - totalPaddingTop + scrollY).toInt().coerceAtLeast(0)
        val line = lay.getLineForVertical(yInLayout)
        val offset = lay.getLineStart(line)
        return currentJoined.blockIndexForOffset(offset)
    }

    fun restoreSelection(start: Int, end: Int) {
        val safeLen = text?.length ?: 0
        val s = start.coerceIn(0, safeLen)
        val e = end.coerceIn(0, safeLen)
        val prevProgrammatic = isProgrammaticUpdate
        isProgrammaticUpdate = true
        runCatching { setSelection(s, e) }
        isProgrammaticUpdate = prevProgrammatic
    }

    private fun handleBackspaceAtLineStart(): Boolean {
        if (selectionStart != selectionEnd) return false
        val cursor = selectionStart.coerceAtLeast(0)
        val idx = currentJoined.blockIndexForOffset(cursor)
        val range = currentJoined.ranges.getOrNull(idx) ?: return false
        val block = currentBlocks.getOrNull(idx) ?: return false
        if (cursor != range.first) return false
        if (block.depth > 0) {
            onSwipeIndent(block.id, true)
            return true
        }
        if (block.kind != TextBlockKind.TEXT) {
            onKeyAction(RunKeyAction.SetKind(block.id, TextBlockKind.TEXT))
            return true
        }
        if (idx == 0) {
            val docIdx = allDocBlocks.indexOfFirst { it.id == block.id }
            val prevDocBlock = allDocBlocks.getOrNull(docIdx - 1)
            if (prevDocBlock != null && prevDocBlock.kind == TextBlockKind.DIVIDER) {
                onDeleteBlock(prevDocBlock.id)
                return true
            }
        }
        return false
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0 && afterLength == 0 && handleBackspaceAtLineStart()) {
                    return true
                }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_DEL &&
                    handleBackspaceAtLineStart()
                ) {
                    return true
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                isPrefixTap = false
                downBlockIndex = blockIndexAtY(event.y)
                val block = currentBlocks.getOrNull(downBlockIndex)
                if (block != null) {
                    val prefixZoneRight = totalPaddingLeft +
                        block.depth.coerceIn(0, 6) * indentStepPx +
                        prefixWidthFor(block.kind) +
                        (8f * densityScale)
                    val isToggleable = block.kind == TextBlockKind.TODO ||
                        block.kind == TextBlockKind.TOGGLE
                    if (isToggleable && event.x <= prefixZoneRight) {
                        isPrefixTap = true
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPrefixTap) {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        isPrefixTap = false
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (isPrefixTap && abs(dx) < touchSlop * 1.5f && abs(dy) < touchSlop * 1.5f) {
                    isPrefixTap = false
                    val block = currentBlocks.getOrNull(downBlockIndex)
                    if (block != null) {
                        when (block.kind) {
                            TextBlockKind.TODO -> {
                                onToggleTodo(block.id)
                                return true
                            }
                            TextBlockKind.TOGGLE -> {
                                onToggleCollapse(block.id)
                                return true
                            }
                            else -> Unit
                        }
                    }
                }
                isPrefixTap = false
            }
            MotionEvent.ACTION_CANCEL -> {
                isPrefixTap = false
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val ctrl = event.isCtrlPressed || event.isMetaPressed
        when {
            ctrl && keyCode == KeyEvent.KEYCODE_B -> { onKeyAction(RunKeyAction.Bold); return true }
            ctrl && keyCode == KeyEvent.KEYCODE_I -> { onKeyAction(RunKeyAction.Italic); return true }
            ctrl && keyCode == KeyEvent.KEYCODE_U -> { onKeyAction(RunKeyAction.Underline); return true }
            ctrl && keyCode == KeyEvent.KEYCODE_K -> { onKeyAction(RunKeyAction.Link); return true }
            ctrl && keyCode == KeyEvent.KEYCODE_F -> { onKeyAction(RunKeyAction.Find); return true }
            ctrl && (keyCode == KeyEvent.KEYCODE_P || keyCode == KeyEvent.KEYCODE_O) -> { onKeyAction(RunKeyAction.QuickSwitcher); return true }
            ctrl && keyCode == KeyEvent.KEYCODE_Z -> {
                onKeyAction(if (event.isShiftPressed) RunKeyAction.Redo else RunKeyAction.Undo)
                return true
            }
            ctrl && keyCode == KeyEvent.KEYCODE_Y -> { onKeyAction(RunKeyAction.Redo); return true }
            ctrl && event.isAltPressed && keyCode == KeyEvent.KEYCODE_0 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.TEXT)) }; return true
            }
            ctrl && event.isAltPressed && keyCode == KeyEvent.KEYCODE_1 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.H1)) }; return true
            }
            ctrl && event.isAltPressed && keyCode == KeyEvent.KEYCODE_2 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.H2)) }; return true
            }
            ctrl && event.isAltPressed && keyCode == KeyEvent.KEYCODE_3 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.H3)) }; return true
            }
            ctrl && event.isShiftPressed && keyCode == KeyEvent.KEYCODE_4 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.TODO)) }; return true
            }
            ctrl && event.isShiftPressed && keyCode == KeyEvent.KEYCODE_7 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.NUMBER)) }; return true
            }
            ctrl && event.isShiftPressed && keyCode == KeyEvent.KEYCODE_8 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.BULLET)) }; return true
            }
            ctrl && event.isShiftPressed && keyCode == KeyEvent.KEYCODE_9 -> {
                focusedBlock()?.let { onKeyAction(RunKeyAction.SetKind(it.id, TextBlockKind.TOGGLE)) }; return true
            }
            keyCode == KeyEvent.KEYCODE_TAB -> {
                val ids = selectedBlockIds()
                if (ids.isNotEmpty()) {
                    onIndentSelection(ids, event.isShiftPressed)
                    return true
                }
            }
            keyCode == KeyEvent.KEYCODE_DEL && handleBackspaceAtLineStart() -> return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun focusedBlock(): TextBlock? {
        if (currentBlocks.isEmpty()) return null
        val cursor = selectionStart.coerceAtLeast(0)
        return currentBlocks.getOrNull(currentJoined.blockIndexForOffset(cursor))
    }

    private fun selectedBlockIds(): List<String> {
        if (currentBlocks.isEmpty()) return emptyList()
        val s = minOf(selectionStart, selectionEnd).coerceAtLeast(0)
        val e = maxOf(selectionStart, selectionEnd).coerceAtLeast(s)
        val first = currentJoined.blockIndexForOffset(s)
        val last = currentJoined.blockIndexForOffset(e)
        return (first..last).mapNotNull { currentBlocks.getOrNull(it)?.id }
    }

    fun applyAutoCorrect(enabled: Boolean, fontTag: String) {
        if (lastAutoCorrectEnabled == enabled) return
        lastAutoCorrectEnabled = enabled
        val desiredInputType = if (enabled) {
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        } else {
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val s = selectionStart
        val e = selectionEnd
        val prevProgrammatic = isProgrammaticUpdate
        isProgrammaticUpdate = true
        inputType = desiredInputType
        typeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
        if (s >= 0 && e >= 0) {
            val len = text?.length ?: 0
            runCatching { setSelection(s.coerceIn(0, len), e.coerceIn(0, len)) }
        }
        isProgrammaticUpdate = prevProgrammatic
        if (isFocused) {
            context.getSystemService(InputMethodManager::class.java)?.restartInput(this)
        }
    }

    fun prefixWidthFor(kind: TextBlockKind): Int = when (kind) {
        TextBlockKind.BULLET -> (18f * densityScale).toInt()
        TextBlockKind.NUMBER -> (24f * densityScale).toInt()
        TextBlockKind.TODO -> (24f * densityScale).toInt()
        TextBlockKind.TOGGLE -> (20f * densityScale).toInt()
        TextBlockKind.QUOTE -> (14f * densityScale).toInt()
        TextBlockKind.CALLOUT -> (16f * densityScale).toInt()
        TextBlockKind.CODE -> (8f * densityScale).toInt()
        else -> 0
    }

    fun applyRenderSpans(
        blocks: List<TextBlock>,
        allBlocks: List<TextBlock>,
        joined: JoinedRun,
        colors: DecorationPalette,
        findMatches: List<FindMatch>,
        activeFindMatch: FindMatch?
    ) {
        val editable = text ?: return
        val len = editable.length
        val listNumMap = TextEditing.computeListNumbers(allBlocks)
        val nums = IntArray(blocks.size)
        for (i in blocks.indices) {
            val b = blocks[i]
            nums[i] = if (b.kind == TextBlockKind.NUMBER) (listNumMap[b.id] ?: 1) else 1
        }
        val matchByBlock = if (findMatches.isEmpty()) emptyMap() else findMatches.groupBy { it.blockId }

        // Fast incremental path: when block count/IDs, palette, font, and find highlights match,
        // update only the paragraphs whose block data or list number actually changed.
        val prevBlocks = lastRenderedBlocks
        val prevNums = lastRenderedListNumbers
        val canIncremental = prevBlocks != null &&
            prevBlocks.size == blocks.size &&
            prevNums.size == nums.size &&
            lastRenderedPalette == colors &&
            lastRenderedFindMatches == findMatches &&
            lastRenderedActiveMatch == activeFindMatch &&
            blocks.indices.all { idx -> prevBlocks[idx].id == blocks[idx].id }

        if (canIncremental) {
            val changedIndices = ArrayList<Int>(4)
            for (i in blocks.indices) {
                if (prevBlocks!![i] != blocks[i] || prevNums[i] != nums[i]) {
                    changedIndices.add(i)
                    if (changedIndices.size > 3) break
                }
            }
            if (changedIndices.isEmpty()) {
                currentListNumbers = nums
                return
            }
            if (changedIndices.size <= 3) {
                currentListNumbers = nums
                for (i in changedIndices) {
                    val r = joined.ranges.getOrNull(i) ?: continue
                    val pStart = r.first.coerceIn(0, len)
                    val pEnd = r.last.coerceIn(pStart, len)
                    val paraEnd = if (i < blocks.size - 1) (pEnd + 1).coerceAtMost(len) else len
                    val existing = editable.getSpans(pStart, paraEnd, DocRenderSpan::class.java)
                    for (sp in existing) {
                        val spStart = editable.getSpanStart(sp)
                        val spEnd = editable.getSpanEnd(sp)
                        val inside = if (i < blocks.size - 1) {
                            spStart >= pStart && spStart < paraEnd && spEnd <= paraEnd
                        } else {
                            spStart >= pStart && spEnd <= len
                        }
                        if (inside) editable.removeSpan(sp)
                    }
                    applyBlockRenderSpans(editable, len, i, blocks, r, colors, matchByBlock, activeFindMatch)
                }
                lastRenderedListNumbers = nums
                invalidate()
                return
            }
        }

        // Full pass: remove ONLY our own tagged spans — never touch IME composing or selection spans.
        editable.getSpans(0, len, DocRenderSpan::class.java).forEach { editable.removeSpan(it) }
        currentListNumbers = nums
        for (i in blocks.indices) {
            val r = joined.ranges.getOrNull(i) ?: continue
            applyBlockRenderSpans(editable, len, i, blocks, r, colors, matchByBlock, activeFindMatch)
        }
        lastRenderedListNumbers = nums
        invalidate()
    }

    private fun applyBlockRenderSpans(
        editable: Editable,
        len: Int,
        i: Int,
        blocks: List<TextBlock>,
        r: IntRange,
        colors: DecorationPalette,
        matchByBlock: Map<String, List<FindMatch>>,
        activeFindMatch: FindMatch?
    ) {
        val block = blocks[i]
        val pStart = r.first.coerceIn(0, len)
        val pEnd = r.last.coerceIn(pStart, len)
        val spanFlags = if (pStart == pEnd) {
            Spanned.SPAN_INCLUSIVE_INCLUSIVE
        } else {
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        }
        val paraRange = computeParagraphSpanRange(i, blocks.size, r, len)
        val leadingMarginPx = block.depth.coerceIn(0, 6) * indentStepPx + prefixWidthFor(block.kind)

        // Layout-only leading margin span scoped to non-empty paragraph ranges (including trailing '\n' for non-final blocks)
        // so Android's Layout never leaks paragraph styles onto adjacent blank lines.
        if (paraRange != null && leadingMarginPx > 0) {
            editable.setSpan(
                DocLeadingMarginSpan(leadingMarginPx),
                paraRange.start,
                paraRange.end,
                paraRange.flags
            )
        }

        // Alignment span.
        val align = when (block.alignment) {
            "center" -> Layout.Alignment.ALIGN_CENTER
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        if (align != Layout.Alignment.ALIGN_NORMAL && paraRange != null) {
            editable.setSpan(DocAlignmentSpan(align), paraRange.start, paraRange.end, paraRange.flags)
        }

        // Block-level typography & color.
        val blockFg: Int = when {
            block.textColor != "default" -> documentColors[block.textColor]?.toArgb() ?: colors.body
            block.kind == TextBlockKind.H1 || block.kind == TextBlockKind.H2 -> colors.headingPrimary
            block.kind == TextBlockKind.H3 -> colors.headingTertiary
            block.kind == TextBlockKind.TODO && block.checked -> colors.muted
            block.kind == TextBlockKind.QUOTE -> colors.muted
            else -> colors.body
        }
        if (pEnd > pStart) {
            editable.setSpan(DocForegroundSpan(blockFg), pStart, pEnd, spanFlags)
            when (block.kind) {
                TextBlockKind.H1 -> {
                    editable.setSpan(DocRelativeSizeSpan(1.52f), pStart, pEnd, spanFlags)
                    editable.setSpan(DocStyleSpan(Typeface.BOLD), pStart, pEnd, spanFlags)
                }
                TextBlockKind.H2 -> {
                    editable.setSpan(DocRelativeSizeSpan(1.24f), pStart, pEnd, spanFlags)
                    editable.setSpan(DocStyleSpan(Typeface.BOLD), pStart, pEnd, spanFlags)
                }
                TextBlockKind.H3 -> {
                    editable.setSpan(DocRelativeSizeSpan(1.06f), pStart, pEnd, spanFlags)
                    editable.setSpan(DocStyleSpan(Typeface.BOLD), pStart, pEnd, spanFlags)
                }
                TextBlockKind.TODO -> if (block.checked) {
                    editable.setSpan(DocStrikeSpan(), pStart, pEnd, spanFlags)
                }
                TextBlockKind.QUOTE -> {
                    editable.setSpan(DocStyleSpan(Typeface.ITALIC), pStart, pEnd, spanFlags)
                }
                TextBlockKind.CODE -> {
                    editable.setSpan(DocTypefaceSpan("monospace"), pStart, pEnd, spanFlags)
                    editable.setSpan(DocRelativeSizeSpan(0.92f), pStart, pEnd, spanFlags)
                }
                else -> Unit
            }

            // Inline spans inside this block.
            for (sp in block.spans) {
                val s = (pStart + sp.start).coerceIn(pStart, pEnd)
                val e = (pStart + sp.end).coerceIn(s, pEnd)
                if (s >= e) continue
                when {
                    sp.bold && sp.italic -> editable.setSpan(DocStyleSpan(Typeface.BOLD_ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sp.bold -> editable.setSpan(DocStyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sp.italic -> editable.setSpan(DocStyleSpan(Typeface.ITALIC), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (sp.underline) editable.setSpan(DocUnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (sp.strikethrough) editable.setSpan(DocStrikeSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (sp.code) {
                    editable.setSpan(DocTypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    editable.setSpan(DocRelativeSizeSpan(0.92f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (sp.highlight == null) {
                        editable.setSpan(DocBackgroundSpan(colors.elevatedBg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                sp.highlight?.let { hl ->
                    documentColors[hl]?.copy(alpha = 0.34f)?.toArgb()?.let { argb ->
                        editable.setSpan(DocBackgroundSpan(argb), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                val customFg = sp.color?.let { documentColors[it]?.toArgb() }
                val isWikilink = !sp.linkedDocId.isNullOrBlank()
                if (isWikilink) {
                    editable.setSpan(DocForegroundSpan(customFg ?: colors.link), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    editable.setSpan(DocUnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (sp.highlight == null && !sp.code) {
                        editable.setSpan(DocBackgroundSpan(colors.link and 0x00FFFFFF or 0x1F000000), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                } else if (customFg != null) {
                    editable.setSpan(DocForegroundSpan(customFg), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (!sp.linkUrl.isNullOrBlank()) {
                        editable.setSpan(DocUnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                } else if (!sp.linkUrl.isNullOrBlank()) {
                    editable.setSpan(DocForegroundSpan(colors.link), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    editable.setSpan(DocUnderlineSpan(), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }

            // Find-in-Document match highlights.
            matchByBlock[block.id]?.forEach { m ->
                val s = (pStart + m.start).coerceIn(pStart, pEnd)
                val e = (pStart + m.end).coerceIn(s, pEnd)
                if (s < e) {
                    val isActive = activeFindMatch != null &&
                        activeFindMatch.blockId == m.blockId &&
                        activeFindMatch.start == m.start &&
                        activeFindMatch.end == m.end &&
                        activeFindMatch.columnIndex == null
                    editable.setSpan(
                        DocBackgroundSpan(if (isActive) colors.findHighlightActive else colors.findHighlight),
                        s,
                        e,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val lay = layout
        val colors = palette
        val textLen = text?.length ?: 0
        val canDecorate = lay != null &&
            colors != null &&
            currentBlocks.isNotEmpty() &&
            currentJoined.ranges.size == currentBlocks.size &&
            currentJoined.text.length == textLen

        if (canDecorate) {
            drawParagraphBackgrounds(canvas, lay!!, colors!!, textLen)
        }
        super.onDraw(canvas)
        if (canDecorate) {
            drawParagraphDecorations(canvas, lay!!, colors!!, textLen)
        }
    }

    private fun drawParagraphBackgrounds(
        canvas: Canvas,
        lay: Layout,
        colors: DecorationPalette,
        textLen: Int
    ) {
        val contentRight = (width - totalPaddingLeft - totalPaddingRight).coerceAtLeast(lay.width).toFloat()
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        val hasClip = canvas.getClipBounds(clipRect)
        decorPaint.alpha = 255
        decorPaint.style = Paint.Style.FILL
        decorPaint.strokeCap = Paint.Cap.BUTT
        decorPaint.strokeJoin = Paint.Join.MITER

        for (i in currentBlocks.indices) {
            val block = currentBlocks[i]
            val bgArgb: Int = when {
                block.background != "default" -> documentColors[block.background]?.copy(alpha = 0.16f)?.toArgb() ?: continue
                block.kind == TextBlockKind.CODE -> colors.elevatedBg
                block.kind == TextBlockKind.CALLOUT -> {
                    Color(calloutAccent(block.language, colors.link)).copy(alpha = 0.11f).toArgb()
                }
                else -> continue
            }
            val r = currentJoined.ranges[i]
            val firstLine = lay.getLineForOffset(r.first.coerceIn(0, textLen))
            val lastLine = lay.getLineForOffset(r.last.coerceIn(0, textLen))
            val blockTop = lay.getLineTop(firstLine).toFloat()
            val blockBottom = lay.getLineBottom(lastLine).toFloat()
            if (hasClip && (blockBottom < clipRect.top || blockTop > clipRect.bottom)) continue
            val depth = block.depth.coerceIn(0, 6)
            val bgLeft = (depth * indentStepPx).toFloat()
            decorPaint.color = bgArgb
            canvas.drawRect(bgLeft, blockTop, contentRight, blockBottom, decorPaint)
        }
        canvas.restore()
    }

    private fun drawParagraphDecorations(
        canvas: Canvas,
        lay: Layout,
        colors: DecorationPalette,
        textLen: Int
    ) {
        val d = densityScale
        canvas.save()
        canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
        val hasClip = canvas.getClipBounds(clipRect)

        for (i in currentBlocks.indices) {
            val block = currentBlocks[i]
            val depth = block.depth.coerceIn(0, 6)
            val hasLeadingDecor = depth > 0 || when (block.kind) {
                TextBlockKind.QUOTE,
                TextBlockKind.CALLOUT,
                TextBlockKind.BULLET,
                TextBlockKind.NUMBER,
                TextBlockKind.TODO,
                TextBlockKind.TOGGLE -> true
                else -> false
            }
            if (!hasLeadingDecor) continue

            val r = currentJoined.ranges[i]
            val firstLine = lay.getLineForOffset(r.first.coerceIn(0, textLen))
            val lastLine = lay.getLineForOffset(r.last.coerceIn(0, textLen))
            val blockTop = lay.getLineTop(firstLine).toFloat()
            val blockBottom = lay.getLineBottom(lastLine).toFloat()
            if (hasClip && (blockBottom < clipRect.top || blockTop > clipRect.bottom)) continue

            // Faint vertical indent guide lines for every nesting level.
            if (depth > 0) {
                decorPaint.alpha = 255
                decorPaint.color = colors.indentGuide
                decorPaint.style = Paint.Style.STROKE
                decorPaint.strokeWidth = 1f * d
                decorPaint.strokeCap = Paint.Cap.BUTT
                decorPaint.strokeJoin = Paint.Join.MITER
                for (lvl in 0 until depth) {
                    val gx = lvl * indentStepPx + (6f * d)
                    canvas.drawLine(gx, blockTop, gx, blockBottom, decorPaint)
                }
            }

            val contentX = (depth * indentStepPx).toFloat()
            when (block.kind) {
                TextBlockKind.QUOTE -> {
                    decorPaint.alpha = 255
                    decorPaint.color = colors.link
                    decorPaint.style = Paint.Style.FILL
                    canvas.drawRect(contentX + 2f * d, blockTop, contentX + 5f * d, blockBottom, decorPaint)
                }
                TextBlockKind.CALLOUT -> {
                    decorPaint.alpha = 255
                    decorPaint.color = calloutAccent(block.language, colors.link)
                    decorPaint.style = Paint.Style.FILL
                    canvas.drawRect(contentX + 2f * d, blockTop, contentX + 5.5f * d, blockBottom, decorPaint)
                }
                TextBlockKind.BULLET -> {
                    val firstBaseline = lay.getLineBaseline(firstLine).toFloat()
                    decorPaint.set(paint)
                    decorPaint.alpha = 255
                    decorPaint.color = colors.muted
                    decorPaint.style = Paint.Style.FILL
                    canvas.drawText(TextEditing.bulletSymbol(depth), contentX + 6f * d, firstBaseline, decorPaint)
                }
                TextBlockKind.NUMBER -> {
                    val firstBaseline = lay.getLineBaseline(firstLine).toFloat()
                    decorPaint.set(paint)
                    decorPaint.alpha = 255
                    decorPaint.color = colors.muted
                    decorPaint.style = Paint.Style.FILL
                    canvas.drawText("${currentListNumbers.getOrElse(i) { 1 }}.", contentX + 2f * d, firstBaseline, decorPaint)
                }
                TextBlockKind.TODO -> {
                    val firstTop = lay.getLineTop(firstLine)
                    val firstBottom = lay.getLineBottom(firstLine)
                    val midY = (firstTop + firstBottom) * 0.5f
                    val size = 15f * d
                    val left = contentX + 3f * d
                    val rectTop = midY - size * 0.5f
                    scratchRectF.set(left, rectTop, left + size, rectTop + size)
                    val radius = 3.5f * d
                    decorPaint.alpha = 255
                    if (block.checked) {
                        decorPaint.style = Paint.Style.FILL
                        decorPaint.color = colors.completed
                        canvas.drawRoundRect(scratchRectF, radius, radius, decorPaint)
                        decorPaint.style = Paint.Style.STROKE
                        decorPaint.color = colors.onCompleted
                        decorPaint.strokeWidth = 2f * d
                        decorPaint.strokeCap = Paint.Cap.ROUND
                        decorPaint.strokeJoin = Paint.Join.ROUND
                        scratchPath.reset()
                        scratchPath.moveTo(left + size * 0.22f, rectTop + size * 0.52f)
                        scratchPath.lineTo(left + size * 0.43f, rectTop + size * 0.74f)
                        scratchPath.lineTo(left + size * 0.78f, rectTop + size * 0.28f)
                        canvas.drawPath(scratchPath, decorPaint)
                    } else {
                        decorPaint.style = Paint.Style.STROKE
                        decorPaint.strokeWidth = 1.5f * d
                        decorPaint.strokeCap = Paint.Cap.BUTT
                        decorPaint.strokeJoin = Paint.Join.MITER
                        decorPaint.color = colors.muted
                        canvas.drawRoundRect(scratchRectF, radius, radius, decorPaint)
                    }
                }
                TextBlockKind.TOGGLE -> {
                    val firstTop = lay.getLineTop(firstLine)
                    val firstBottom = lay.getLineBottom(firstLine)
                    val midY = (firstTop + firstBottom) * 0.5f
                    decorPaint.color = colors.muted
                    decorPaint.alpha = 235
                    decorPaint.style = Paint.Style.FILL
                    val cx = contentX + 8f * d
                    val s = 4.5f * d
                    scratchPath.reset()
                    if (block.collapsed) {
                        scratchPath.moveTo(cx - s * 0.5f, midY - s)
                        scratchPath.lineTo(cx + s * 0.9f, midY)
                        scratchPath.lineTo(cx - s * 0.5f, midY + s)
                    } else {
                        scratchPath.moveTo(cx - s, midY - s * 0.5f)
                        scratchPath.lineTo(cx + s, midY - s * 0.5f)
                        scratchPath.lineTo(cx, midY + s * 0.9f)
                    }
                    scratchPath.close()
                    canvas.drawPath(scratchPath, decorPaint)
                    decorPaint.alpha = 255
                }
                else -> Unit
            }
        }
        canvas.restore()
    }
}

@Composable
fun ContinuousTextRunEditor(
    runKey: String,
    runBlocks: List<TextBlock>,
    allDocBlocks: List<TextBlock>,
    isFirstRunInDoc: Boolean,
    hasExistingProperties: Boolean,
    formatRequest: ContinuousFormatRequest,
    focusRequestBlockId: String?,
    onFocusRequestHandled: () -> Unit,
    findMatches: List<FindMatch>,
    activeFindMatch: FindMatch?,
    onRunBlocksChanged: (oldRunBlocks: List<TextBlock>, newRunBlocks: List<TextBlock>) -> Unit,
    onSpecialAction: (RunSpecialAction) -> Unit,
    onSelectionChanged: (RunSelectionState) -> Unit,
    onSwipeIndent: (blockId: String, out: Boolean) -> Unit,
    onIndentSelection: (blockIds: List<String>, out: Boolean) -> Unit,
    onToggleTodo: (blockId: String) -> Unit,
    onToggleCollapse: (blockId: String) -> Unit,
    onSlashQueryChanged: (blockId: String, query: String?) -> Unit,
    onKeyAction: (RunKeyAction) -> Unit,
    onDeleteBlock: (blockId: String) -> Unit = {},
    wikilinkInsertRequest: WikilinkInsertRequest = WikilinkInsertRequest("", 0, 0, "", "", seq = 0),
    onWikilinkQueryChanged: (runKey: String, trigger: WikilinkTrigger?) -> Unit = { _, _ -> },
    onFocused: () -> Unit = {},
    autoCorrectEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val palette = remember(docTheme) { docTheme.toPalette() }
    val density = LocalDensity.current.density
    val fontTag = ThemeTypefaces.currentFontTag

    val latestRunBlocks by rememberUpdatedState(runBlocks)
    val latestAllBlocks by rememberUpdatedState(allDocBlocks)
    val latestPalette by rememberUpdatedState(palette)
    val latestFontTag by rememberUpdatedState(fontTag)
    val latestHasProps by rememberUpdatedState(hasExistingProperties)
    val latestIsFirst by rememberUpdatedState(isFirstRunInDoc)
    val latestOnChanged by rememberUpdatedState(onRunBlocksChanged)
    val latestOnSpecial by rememberUpdatedState(onSpecialAction)
    val latestOnSel by rememberUpdatedState(onSelectionChanged)
    val latestOnSlash by rememberUpdatedState(onSlashQueryChanged)
    val latestOnWikilink by rememberUpdatedState(onWikilinkQueryChanged)
    val latestOnFocused by rememberUpdatedState(onFocused)
    val latestOnSwipeIndent by rememberUpdatedState(onSwipeIndent)
    val latestOnIndentSelection by rememberUpdatedState(onIndentSelection)
    val latestFindMatches by rememberUpdatedState(findMatches)
    val latestActiveMatch by rememberUpdatedState(activeFindMatch)

    var viewRef by remember(runKey) { mutableStateOf<ContinuousEditText?>(null) }
    var lastFormatSeq by remember(runKey) { mutableIntStateOf(0) }
    var lastWikilinkSeq by remember(runKey) { mutableIntStateOf(0) }
    var pendingTypingStyle by remember(runKey) { mutableStateOf(InlineStyle()) }
    var typingStylePinned by remember(runKey) { mutableStateOf(false) }
    var lastCursorPos by remember(runKey) { mutableIntStateOf(-1) }

    val joined = remember(runBlocks) { ContinuousRunCodec.join(runBlocks) }

    fun reportSelection(et: ContinuousEditText, blocks: List<TextBlock>, s: Int, e: Int, precomputedJoined: JoinedRun? = null) {
        val j = precomputedJoined?.takeIf { it.ranges.size == blocks.size } ?: ContinuousRunCodec.join(blocks)
        val clampedS = s.coerceIn(0, j.text.length)
        val clampedE = e.coerceIn(0, j.text.length)
        val style = if (clampedS != clampedE) {
            val computed = ContinuousRunCodec.styleForGlobalRange(blocks, clampedS, clampedE, j)
            pendingTypingStyle = computed
            typingStylePinned = false
            et.activeTypingStyle = computed
            computed
        } else if (typingStylePinned) {
            if (!pendingTypingStyle.isEmpty) {
                pendingTypingStyle
            } else if (lastCursorPos >= 0 && abs(clampedS - lastCursorPos) > 1) {
                val computed = ContinuousRunCodec.styleForGlobalRange(blocks, clampedS, clampedE, j)
                pendingTypingStyle = computed
                typingStylePinned = false
                et.activeTypingStyle = computed
                computed
            } else {
                pendingTypingStyle
            }
        } else {
            val computed = ContinuousRunCodec.styleForGlobalRange(blocks, clampedS, clampedE, j)
            pendingTypingStyle = computed
            et.activeTypingStyle = computed
            computed
        }
        lastCursorPos = clampedS
        val minS = minOf(clampedS, clampedE)
        val maxE = maxOf(clampedS, clampedE)
        val firstIdx = j.blockIndexForOffset(minS)
        val lastIdx = j.blockIndexForOffset(maxE)
        val selectedBlockIds = if (minS != maxE) {
            (firstIdx..lastIdx).mapNotNull { blocks.getOrNull(it)?.id }
        } else {
            listOfNotNull(blocks.getOrNull(firstIdx)?.id)
        }
        val focusIdx = j.blockIndexForOffset(clampedS)
        val focusedBlock = blocks.getOrNull(focusIdx)
        val focusedId = focusedBlock?.id.orEmpty()
        val linkInfo = if (clampedS == clampedE) ContinuousRunCodec.linkAtOffset(blocks, clampedS, j) else null
        val wikilinkInfo = if (clampedS == clampedE) ContinuousRunCodec.wikilinkAtOffset(blocks, clampedS, j) else null
        latestOnSel(
            RunSelectionState(
                runKey = runKey,
                start = clampedS,
                end = clampedE,
                activeStyle = style,
                focusedBlockId = focusedId,
                selectedBlockIds = selectedBlockIds,
                linkAtCursor = linkInfo,
                wikilinkAtCursor = wikilinkInfo
            )
        )
        if (focusedBlock != null && focusedBlock.text.startsWith('/') && !focusedBlock.text.contains(' ') && focusedBlock.text.length <= 20) {
            latestOnSlash(focusedBlock.id, focusedBlock.text)
        } else {
            latestOnSlash(focusedId, null)
        }
        val wlTrigger = if (clampedS == clampedE) ContinuousRunCodec.detectWikilinkQuery(blocks, clampedS, j) else null
        latestOnWikilink(runKey, wlTrigger)
    }

    LaunchedEffect(wikilinkInsertRequest.seq) {
        val et = viewRef ?: return@LaunchedEffect
        if (wikilinkInsertRequest.runKey != runKey || wikilinkInsertRequest.seq == 0 || wikilinkInsertRequest.seq == lastWikilinkSeq) {
            return@LaunchedEffect
        }
        lastWikilinkSeq = wikilinkInsertRequest.seq
        val blocks = latestRunBlocks
        val res = ContinuousRunCodec.insertWikilink(
            blocks = blocks,
            globalStart = wikilinkInsertRequest.globalStart,
            globalEnd = wikilinkInsertRequest.globalEnd,
            targetDocId = wikilinkInsertRequest.targetDocId,
            targetTitle = wikilinkInsertRequest.targetTitle
        )
        if (res.blocks != blocks) {
            val nextJoined = ContinuousRunCodec.join(res.blocks)
            val updatedAll = ContinuousRunCodec.replaceRunBlocks(latestAllBlocks, blocks, res.blocks)
            pendingTypingStyle = InlineStyle()
            typingStylePinned = false
            et.activeTypingStyle = InlineStyle()
            et.currentBlocks = res.blocks
            et.allDocBlocks = updatedAll
            et.currentJoined = nextJoined
            et.isProgrammaticUpdate = true
            et.setText(nextJoined.text)
            val sel = (res.newSelection?.last ?: nextJoined.text.length).coerceIn(0, nextJoined.text.length)
            runCatching { et.setSelection(sel) }
            et.applyRenderSpans(res.blocks, updatedAll, nextJoined, latestPalette, latestFindMatches, latestActiveMatch)
            et.lastRenderedBlocks = res.blocks
            et.lastRenderedAllBlocks = updatedAll
            et.lastRenderedPalette = latestPalette
            et.lastRenderedFontTag = latestFontTag
            et.lastRenderedFindMatches = latestFindMatches
            et.lastRenderedActiveMatch = latestActiveMatch
            et.isProgrammaticUpdate = false
            lastCursorPos = sel
            latestOnChanged(blocks, res.blocks)
            reportSelection(et, res.blocks, sel, sel)
        }
    }

    LaunchedEffect(formatRequest.seq) {
        val et = viewRef ?: return@LaunchedEffect
        if (formatRequest.runKey != runKey || formatRequest.seq == 0 || formatRequest.seq == lastFormatSeq) return@LaunchedEffect
        lastFormatSeq = formatRequest.seq
        val blocks = latestRunBlocks
        val j = ContinuousRunCodec.join(blocks)
        val s = (formatRequest.selStart ?: et.selectionStart).coerceIn(0, j.text.length)
        val e = (formatRequest.selEnd ?: et.selectionEnd).coerceIn(0, j.text.length)
        val minS = minOf(s, e)
        val maxE = maxOf(s, e)

        if (minS == maxE && formatRequest.op in listOf(
                RunFormatOp.BOLD, RunFormatOp.ITALIC, RunFormatOp.UNDERLINE,
                RunFormatOp.STRIKETHROUGH, RunFormatOp.CODE,
                RunFormatOp.HIGHLIGHT, RunFormatOp.COLOR
            )
        ) {
            val next = when (formatRequest.op) {
                RunFormatOp.BOLD -> pendingTypingStyle.copy(bold = !pendingTypingStyle.bold)
                RunFormatOp.ITALIC -> pendingTypingStyle.copy(italic = !pendingTypingStyle.italic)
                RunFormatOp.UNDERLINE -> pendingTypingStyle.copy(underline = !pendingTypingStyle.underline)
                RunFormatOp.STRIKETHROUGH -> pendingTypingStyle.copy(strikethrough = !pendingTypingStyle.strikethrough)
                RunFormatOp.CODE -> pendingTypingStyle.copy(code = !pendingTypingStyle.code)
                RunFormatOp.HIGHLIGHT -> pendingTypingStyle.copy(highlight = formatRequest.arg?.takeIf { it != "default" })
                RunFormatOp.COLOR -> pendingTypingStyle.copy(color = formatRequest.arg?.takeIf { it != "default" })
                else -> pendingTypingStyle
            }
            pendingTypingStyle = next
            typingStylePinned = true
            et.activeTypingStyle = next
            reportSelection(et, blocks, minS, maxE)
        } else {
            val updated = ContinuousRunCodec.applyFormatToRange(blocks, minS, maxE, formatRequest.op, formatRequest.arg)
            if (updated != blocks) {
                latestOnChanged(blocks, updated)
                val nextJoined = ContinuousRunCodec.join(updated)
                et.currentBlocks = updated
                et.currentJoined = nextJoined
                et.isProgrammaticUpdate = true
                et.applyRenderSpans(updated, latestAllBlocks, nextJoined, latestPalette, latestFindMatches, latestActiveMatch)
                et.isProgrammaticUpdate = false
                reportSelection(et, updated, minS, maxE)
            }
        }
    }

    LaunchedEffect(focusRequestBlockId, viewRef) {
        val et = viewRef ?: return@LaunchedEffect
        val targetId = focusRequestBlockId ?: return@LaunchedEffect
        val idx = latestRunBlocks.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            val j = ContinuousRunCodec.join(latestRunBlocks)
            val offset = j.ranges.getOrNull(idx)?.last?.coerceIn(0, et.text?.length ?: 0) ?: 0
            et.isProgrammaticUpdate = true
            runCatching { et.setSelection(offset) }
            et.isProgrammaticUpdate = false
            et.requestFocus()
            reportSelection(et, latestRunBlocks, offset, offset)
            onFocusRequestHandled()
        }
    }

    val swipeModifier = Modifier.pointerInput(runKey) {
        val swipeStartPx = maxOf(viewConfiguration.touchSlop * 0.9f, 8.dp.toPx())
        val swipeCommitPx = 45.dp.toPx()
        val maxSwipeVisualPx = 28.dp.toPx()
        val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val et = viewRef ?: return@awaitEachGesture
            if (et.currentBlocks.isEmpty()) return@awaitEachGesture
            et.animate().cancel()
            et.translationX = 0f
            val downPos = down.position
            val downTimeMs = down.uptimeMillis
            val savedSelStart = et.selectionStart
            val savedSelEnd = et.selectionEnd
            val hadSelectionOnDown = savedSelStart >= 0 && savedSelEnd >= 0 && savedSelStart != savedSelEnd
            val downBlockIndex = et.blockIndexAtY(downPos.y)
            if (downBlockIndex !in et.currentBlocks.indices) return@awaitEachGesture

            var isSwiping = false
            var hasPassedCommitThreshold = false
            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (event.changes.count { it.pressed } > 1) {
                    if (isSwiping) et.animate().translationX(0f).setDuration(120).start()
                    break
                }
                val dx = change.position.x - downPos.x
                val dy = change.position.y - downPos.y
                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                    if (isSwiping) {
                        change.consume()
                        et.animate().translationX(0f).setDuration(120).start()
                        if (abs(dx) >= swipeCommitPx) {
                            val out = dx < 0f
                            val liveBlocks = et.currentBlocks
                            val liveJoined = et.currentJoined
                            if (hadSelectionOnDown && savedSelStart != savedSelEnd && liveBlocks.isNotEmpty()) {
                                val maxLen = liveJoined.text.length
                                val minSel = minOf(savedSelStart, savedSelEnd).coerceIn(0, maxLen)
                                val maxSel = maxOf(savedSelStart, savedSelEnd).coerceIn(minSel, maxLen)
                                val firstIdx = liveJoined.blockIndexForOffset(minSel)
                                val lastIdx = liveJoined.blockIndexForOffset(maxSel)
                                val ids = (firstIdx..lastIdx).mapNotNull { liveBlocks.getOrNull(it)?.id }
                                if (ids.isNotEmpty()) {
                                    latestOnIndentSelection(ids, out)
                                    et.restoreSelection(savedSelStart, savedSelEnd)
                                }
                            } else if (downBlockIndex in liveBlocks.indices) {
                                latestOnSwipeIndent(liveBlocks[downBlockIndex].id, out)
                            }
                        }
                    }
                    break
                }
                if (!isSwiping) {
                    if (change.uptimeMillis - downTimeMs >= longPressTimeoutMs) break
                    if (abs(dy) >= swipeStartPx && abs(dy) >= abs(dx)) break
                    if (abs(dx) >= swipeStartPx && abs(dx) > abs(dy) * 1.15f) {
                        isSwiping = true
                        change.consume()
                        et.translationX = (dx * 0.30f).coerceIn(-maxSwipeVisualPx, maxSwipeVisualPx)
                        if (abs(dx) >= swipeCommitPx) {
                            hasPassedCommitThreshold = true
                            et.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                } else {
                    change.consume()
                    et.translationX = (dx * 0.30f).coerceIn(-maxSwipeVisualPx, maxSwipeVisualPx)
                    if (!hasPassedCommitThreshold && abs(dx) >= swipeCommitPx) {
                        hasPassedCommitThreshold = true
                        et.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    } else if (hasPassedCommitThreshold && abs(dx) < swipeCommitPx) {
                        hasPassedCommitThreshold = false
                    }
                }
            }
        }
    }

    AndroidView(
        modifier = modifier.then(swipeModifier),
        factory = { ctx ->
            val initialAllBlocks = allDocBlocks
            ContinuousEditText(ctx).apply {
                densityScale = density
                indentStepPx = (20f * density).toInt()
                contentDescription = ctx.getString(com.noteit.app.R.string.cd_document_editor)
                applyAutoCorrect(autoCorrectEnabled, fontTag)
                typeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
                setTextColor(palette.body)
                setHighlightColor(palette.link and 0x00FFFFFF or 0x44000000)
                currentBlocks = runBlocks
                this.allDocBlocks = initialAllBlocks
                currentJoined = joined
                this.palette = palette
                isProgrammaticUpdate = true
                setText(joined.text)
                applyRenderSpans(runBlocks, initialAllBlocks, joined, palette, findMatches, activeFindMatch)
                lastRenderedBlocks = runBlocks
                lastRenderedAllBlocks = initialAllBlocks
                lastRenderedPalette = palette
                lastRenderedFontTag = fontTag
                lastRenderedFindMatches = findMatches
                lastRenderedActiveMatch = activeFindMatch
                isProgrammaticUpdate = false

                onSelectionUpdate = { s, e ->
                    reportSelection(this, this.currentBlocks, s, e, this.currentJoined)
                }
                this.onSwipeIndent = onSwipeIndent
                this.onIndentSelection = onIndentSelection
                this.onToggleTodo = onToggleTodo
                this.onToggleCollapse = onToggleCollapse
                this.onDeleteBlock = onDeleteBlock
                this.onKeyAction = onKeyAction

                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) {
                        latestOnFocused()
                        reportSelection(this, this.currentBlocks, selectionStart, selectionEnd)
                    }
                }

                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

                    override fun afterTextChanged(s: Editable?) {
                        if (isProgrammaticUpdate || s == null) return
                        val newText = s.toString()
                        val oldBlocks = this@apply.currentBlocks
                        val oldText = this@apply.currentJoined.text
                        if (newText == oldText) return
                        val cursor = selectionStart.coerceIn(0, newText.length)
                        val result = ContinuousRunCodec.applyTextChange(
                            oldBlocks = oldBlocks,
                            oldText = oldText,
                            newText = newText,
                            newCursor = cursor,
                            activeStyle = pendingTypingStyle,
                            isFirstBlockInDoc = latestIsFirst,
                            hasExistingProperties = latestHasProps,
                            precomputedJoined = this@apply.currentJoined
                        )
                        val nextJoined = ContinuousRunCodec.join(result.blocks)
                        val updatedAllBlocks = ContinuousRunCodec.replaceRunBlocks(latestAllBlocks, oldBlocks, result.blocks)
                        currentBlocks = result.blocks
                        this@apply.allDocBlocks = updatedAllBlocks
                        currentJoined = nextJoined

                        if (result.resetTypingStyle && !typingStylePinned) {
                            pendingTypingStyle = InlineStyle()
                            activeTypingStyle = InlineStyle()
                        }

                        if (nextJoined.text != newText) {
                            val targetSel = result.newSelection
                            isProgrammaticUpdate = true
                            replaceEditableMinimal(s, nextJoined.text)
                            val selS = (targetSel?.first ?: cursor).coerceIn(0, nextJoined.text.length)
                            val selE = (targetSel?.last ?: selS).coerceIn(0, nextJoined.text.length)
                            runCatching { setSelection(selS, selE) }
                            applyRenderSpans(result.blocks, updatedAllBlocks, nextJoined, latestPalette, latestFindMatches, latestActiveMatch)
                            lastRenderedBlocks = result.blocks
                            lastRenderedAllBlocks = updatedAllBlocks
                            lastRenderedPalette = latestPalette
                            lastRenderedFontTag = latestFontTag
                            lastRenderedFindMatches = latestFindMatches
                            lastRenderedActiveMatch = latestActiveMatch
                            isProgrammaticUpdate = false
                            lastCursorPos = selS
                            reportSelection(this@apply, result.blocks, selS, selE, nextJoined)
                        } else {
                            isProgrammaticUpdate = true
                            applyRenderSpans(result.blocks, updatedAllBlocks, nextJoined, latestPalette, latestFindMatches, latestActiveMatch)
                            lastRenderedBlocks = result.blocks
                            lastRenderedAllBlocks = updatedAllBlocks
                            lastRenderedPalette = latestPalette
                            lastRenderedFontTag = latestFontTag
                            lastRenderedFindMatches = latestFindMatches
                            lastRenderedActiveMatch = latestActiveMatch
                            isProgrammaticUpdate = false
                            lastCursorPos = selectionStart.coerceIn(0, nextJoined.text.length)
                            reportSelection(this@apply, result.blocks, selectionStart, selectionEnd, nextJoined)
                        }

                        if (result.blocks != oldBlocks) {
                            awaitingEchoOldBlocks = oldBlocks
                            awaitingEchoNewBlocks = result.blocks
                            latestOnChanged(oldBlocks, result.blocks)
                        }
                        if (result.specialAction != RunSpecialAction.None) {
                            latestOnSpecial(result.specialAction)
                        }
                    }
                })
                viewRef = this
            }
        },
        update = { et ->
            et.onSwipeIndent = onSwipeIndent
            et.onIndentSelection = onIndentSelection
            et.onToggleTodo = onToggleTodo
            et.onToggleCollapse = onToggleCollapse
            et.onDeleteBlock = onDeleteBlock
            et.onKeyAction = onKeyAction
            et.applyAutoCorrect(autoCorrectEnabled, fontTag)

            if (et.awaitingEchoNewBlocks != null) {
                when (runBlocks) {
                    et.awaitingEchoNewBlocks -> {
                        et.awaitingEchoOldBlocks = null
                        et.awaitingEchoNewBlocks = null
                    }
                    et.awaitingEchoOldBlocks -> {
                        // Stale recomposition before local edit echoed back; skip clobbering EditText.
                        return@AndroidView
                    }
                    else -> {
                        et.awaitingEchoOldBlocks = null
                        et.awaitingEchoNewBlocks = null
                    }
                }
            }

            val existingText = et.text?.toString().orEmpty()
            if (existingText != joined.text) {
                val prevS = et.selectionStart.coerceIn(0, joined.text.length)
                val prevE = et.selectionEnd.coerceIn(0, joined.text.length)
                et.isProgrammaticUpdate = true
                et.typeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
                et.setTextColor(palette.body)
                et.palette = palette
                et.currentBlocks = runBlocks
                et.allDocBlocks = allDocBlocks
                et.currentJoined = joined
                val editable = et.text
                if (editable != null) {
                    replaceEditableMinimal(editable, joined.text)
                } else {
                    et.setText(joined.text)
                }
                runCatching { et.setSelection(prevS, prevE) }
                et.applyRenderSpans(runBlocks, allDocBlocks, joined, palette, findMatches, activeFindMatch)
                et.lastRenderedBlocks = runBlocks
                et.lastRenderedAllBlocks = allDocBlocks
                et.lastRenderedPalette = palette
                et.lastRenderedFontTag = fontTag
                et.lastRenderedFindMatches = findMatches
                et.lastRenderedActiveMatch = activeFindMatch
                et.isProgrammaticUpdate = false
            } else {
                et.currentBlocks = runBlocks
                et.allDocBlocks = allDocBlocks
                et.currentJoined = joined
                et.palette = palette
                val needsRender = et.lastRenderedBlocks != runBlocks ||
                    et.lastRenderedAllBlocks != allDocBlocks ||
                    et.lastRenderedPalette != palette ||
                    et.lastRenderedFontTag != fontTag ||
                    et.lastRenderedFindMatches != findMatches ||
                    et.lastRenderedActiveMatch != activeFindMatch
                if (needsRender) {
                    et.isProgrammaticUpdate = true
                    if (et.lastRenderedFontTag != fontTag) {
                        et.typeface = ThemeTypefaces.resolve(Typeface.NORMAL, fontTag)
                    }
                    if (et.lastRenderedPalette != palette) {
                        et.setTextColor(palette.body)
                    }
                    et.applyRenderSpans(runBlocks, allDocBlocks, joined, palette, findMatches, activeFindMatch)
                    et.lastRenderedBlocks = runBlocks
                    et.lastRenderedAllBlocks = allDocBlocks
                    et.lastRenderedPalette = palette
                    et.lastRenderedFontTag = fontTag
                    et.lastRenderedFindMatches = findMatches
                    et.lastRenderedActiveMatch = activeFindMatch
                    et.isProgrammaticUpdate = false
                }
            }
        }
    )
}
