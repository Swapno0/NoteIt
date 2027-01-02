package com.noteit.app.documents

import android.Manifest
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.automirrored.filled.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.filled.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.noteit.app.ui.theme.LocalDocumentTheme
import java.io.File

internal val BlockShape = RoundedCornerShape(8.dp)
internal val CardShape = RoundedCornerShape(10.dp)
internal val ImageShape = RoundedCornerShape(8.dp)
internal val PillShape = CircleShape

@Composable
internal fun blockBackgroundTint(name: String): Color {
    val docTheme = LocalDocumentTheme.current
    return if (name == "default") docTheme.editorCanvas
    else (documentColors[name] ?: Color.Transparent).copy(alpha = 0.16f)
}

internal data class ColumnFormatCommand(
    val targetKey: String,
    val op: RunFormatOp,
    val arg: String? = null,
    val range: TextRange? = null,
    val seq: Int = 0
)

internal fun spansVisualTransformation(
    spans: List<InlineSpan>,
    fontFamily: FontFamily,
    linkColor: Color,
    codeBg: Color
): VisualTransformation = VisualTransformation { original ->
    if (spans.isEmpty()) return@VisualTransformation TransformedText(original, OffsetMapping.Identity)
    val len = original.text.length
    val annotated = buildAnnotatedString {
        append(original.text)
        spans.forEach { span ->
            val s = span.start.coerceIn(0, len)
            val e = span.end.coerceIn(s, len)
            if (s < e) {
                val isWikilink = !span.linkedDocId.isNullOrBlank()
                val hasLink = !span.linkUrl.isNullOrBlank() || isWikilink
                val decors = buildList {
                    if (span.underline || hasLink) add(TextDecoration.Underline)
                    if (span.strikethrough) add(TextDecoration.LineThrough)
                }
                val fg = span.color?.let { documentColors[it] } ?: if (hasLink) linkColor else Color.Unspecified
                val bg = span.highlight?.let { documentColors[it]?.copy(alpha = 0.34f) }
                    ?: if (span.code) codeBg.copy(alpha = 0.75f)
                    else if (isWikilink) linkColor.copy(alpha = 0.12f)
                    else Color.Unspecified
                addStyle(
                    SpanStyle(
                        fontWeight = if (span.bold) FontWeight.Bold else null,
                        fontStyle = if (span.italic) FontStyle.Italic else null,
                        color = fg,
                        background = bg,
                        textDecoration = if (decors.isEmpty()) null else TextDecoration.combine(decors),
                        fontFamily = if (span.code) FontFamily.Monospace else fontFamily,
                        fontSynthesis = FontSynthesis.All
                    ),
                    s,
                    e
                )
            }
        }
    }
    TransformedText(annotated, OffsetMapping.Identity)
}


@Composable
internal fun CaptionField(
    text: String,
    centerText: Boolean,
    autoCorrectEnabled: Boolean = true,
    onFocused: () -> Unit,
    onChange: (String) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = docTheme.editorFontFamily,
        textAlign = if (centerText) TextAlign.Center else TextAlign.Start,
        color = docTheme.mutedTextColor
    )
    BasicTextField(
        value = text,
        onValueChange = onChange,
        textStyle = style,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = autoCorrectEnabled),
        cursorBrush = SolidColor(docTheme.linkColor),
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { if (it.isFocused) onFocused() },
        decorationBox = { inner ->
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = if (centerText) Alignment.Center else Alignment.TopStart
            ) {
                if (text.isEmpty()) {
                    Text(
                        "Add a caption…",
                        style = style.copy(color = docTheme.mutedTextColor.copy(alpha = 0.5f))
                    )
                }
                inner()
            }
        }
    )
}

@Composable
internal fun ToolbarToggleButton(
    label: String,
    active: Boolean,
    weight: FontWeight,
    fontStyle: FontStyle,
    decoration: TextDecoration? = null,
    widthDp: Int = 32,
    onClick: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = widthDp.dp, height = 32.dp)
            .clip(MaterialTheme.shapes.small)
            .background(if (active) docTheme.activePillBackground else Color.Transparent)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            fontWeight = weight,
            fontStyle = fontStyle,
            textDecoration = decoration,
            fontSize = if (label.length > 2) 11.sp else 14.sp,
            fontFamily = docTheme.editorFontFamily,
            color = if (active) docTheme.activePillContent else docTheme.mutedTextColor
        )
    }
}

@Composable
internal fun DocumentLinksFooterCard(
    backlinks: List<BacklinkEntry>,
    outgoingLinks: List<OutgoingLinkEntry>,
    onOpenDoc: (String) -> Unit,
    onOpenDocInSplit: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    var expanded by remember { mutableStateOf(false) }
    val totalCount = backlinks.size + outgoingLinks.size

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = docTheme.elevatedSurface.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, docTheme.hairlineBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp)
            ) {
                Icon(
                    if (expanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight,
                    contentDescription = "Toggle links",
                    tint = docTheme.mutedTextColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "Linked mentions & outgoing links",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = docTheme.chromeFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = docTheme.mutedTextColor,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "$totalCount",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                    color = docTheme.mutedTextColor
                )
            }
            if (expanded) {
                if (backlinks.isNotEmpty()) {
                    Text(
                        "Backlinks (${backlinks.size})",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = docTheme.chromeFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = docTheme.headingTertiaryColor,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                    )
                    backlinks.forEach { entry ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onOpenDoc(entry.sourceDocId) }
                                .padding(horizontal = 6.dp, vertical = 5.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    entry.sourceTitle,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.editorFontFamily),
                                    color = docTheme.linkColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (entry.snippet.isNotBlank()) {
                                    Text(
                                        entry.snippet,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontSize = 10.sp),
                                        color = docTheme.mutedTextColor,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onOpenDocInSplit(entry.sourceDocId) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.VerticalSplit,
                                    contentDescription = "Open in Split Pane",
                                    tint = docTheme.mutedTextColor,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
                if (outgoingLinks.isNotEmpty()) {
                    Text(
                        "Outgoing links (${outgoingLinks.size})",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = docTheme.chromeFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = docTheme.headingTertiaryColor,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                    )
                    outgoingLinks.forEach { entry ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = entry.exists) { onOpenDoc(entry.targetDocId) }
                                .padding(horizontal = 6.dp, vertical = 5.dp)
                        ) {
                            Text(
                                entry.displayLabel + if (!entry.exists) " (missing)" else "",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.editorFontFamily),
                                color = if (entry.exists) docTheme.linkColor else docTheme.mutedTextColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (entry.exists) {
                                IconButton(
                                    onClick = { onOpenDocInSplit(entry.targetDocId) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.VerticalSplit,
                                        contentDescription = "Open in Split Pane",
                                        tint = docTheme.mutedTextColor,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnsBlockRow(
    block: TextBlock,
    vm: DocumentViewModel,
    formatCommand: ColumnFormatCommand,
    autoCorrectEnabled: Boolean = true,
    onColumnFocused: (String) -> Unit,
    onSelectionAndStyle: (TextRange, InlineStyle) -> Unit,
    onDelete: () -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    val count = TextEditing.columnCount(block.kind)
    if (count <= 0) return
    val texts = TextEditing.normalizeColumnTexts(block.columns, count)
    var liveWeights by remember(block.id, block.columnWeights) {
        mutableStateOf(TextEditing.normalizeColumnWeights(block.columnWeights, count))
    }
    val latestColumnWeights by rememberUpdatedState(block.columnWeights)
    val density = LocalDensity.current
    val dividerWidth = 14.dp
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)
        ) {
            Text(
                "$count Columns",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                color = docTheme.mutedTextColor,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(26.dp)
            ) {
                Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = "Remove columns",
                    tint = docTheme.dangerColor,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val totalDividerPx = with(density) { (dividerWidth * (count - 1)).toPx() }
        val availableWidthPx = (constraints.maxWidth.toFloat() - totalDividerPx).coerceAtLeast(1f)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            for (col in 0 until count) {
                val cellKey = "${block.id}:$col"
                val cellSpans = block.columnSpans.getOrElse(col) { emptyList() }
                Box(
                    modifier = Modifier
                        .weight(liveWeights.getOrElse(col) { 1f / count })
                        .clip(BlockShape)
                        .background(docTheme.elevatedSurface.copy(alpha = 0.45f))
                        .border(1.dp, docTheme.hairlineBorder, BlockShape)
                        .padding(8.dp)
                ) {
                    ColumnCellField(
                        cellKey = cellKey,
                        blockId = block.id,
                        columnIndex = col,
                        text = texts[col],
                        spans = cellSpans,
                        textColor = block.textColor,
                        vm = vm,
                        formatCommand = formatCommand,
                        autoCorrectEnabled = autoCorrectEnabled,
                        onFocused = { onColumnFocused(cellKey) },
                        onSelectionAndStyle = onSelectionAndStyle
                    )
                }
                if (col < count - 1) {
                    val dividerIdx = col
                    Box(
                        modifier = Modifier
                            .width(dividerWidth)
                            .heightIn(min = 48.dp)
                            .padding(vertical = 6.dp)
                            .pointerInput(block.id, dividerIdx, availableWidthPx) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        val reset = TextEditing.defaultColumnWeights(count)
                                        liveWeights = reset
                                        vm.updateColumnWeights(block.id, reset)
                                    }
                                )
                            }
                            .pointerInput(block.id, dividerIdx, availableWidthPx) {
                                detectHorizontalDragGestures(
                                    onDragEnd = { vm.updateColumnWeights(block.id, liveWeights) },
                                    onDragCancel = { liveWeights = TextEditing.normalizeColumnWeights(latestColumnWeights, count) },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        liveWeights = TextEditing.adjustColumnWeights(
                                            liveWeights,
                                            dividerIdx,
                                            dragAmount / availableWidthPx
                                        )
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .width(3.dp)
                                .height(32.dp)
                                .clip(PillShape)
                                .background(docTheme.hairlineBorder)
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ColumnCellField(
    cellKey: String,
    blockId: String,
    columnIndex: Int,
    text: String,
    spans: List<InlineSpan>,
    textColor: String,
    vm: DocumentViewModel,
    formatCommand: ColumnFormatCommand,
    autoCorrectEnabled: Boolean = true,
    onFocused: () -> Unit,
    onSelectionAndStyle: (TextRange, InlineStyle) -> Unit
) {
    val docTheme = LocalDocumentTheme.current
    var value by remember(cellKey) { mutableStateOf(TextFieldValue(text)) }
    var localStyle by remember(cellKey) { mutableStateOf(InlineStyle()) }
    var pinned by remember(cellKey) { mutableStateOf(false) }
    var lastCursor by remember(cellKey) { mutableIntStateOf(-1) }
    var focused by remember { mutableStateOf(false) }
    val visual = remember(spans, docTheme.editorFontFamily, docTheme.linkColor, docTheme.elevatedSurface) {
        spansVisualTransformation(spans, docTheme.editorFontFamily, docTheme.linkColor, docTheme.elevatedSurface)
    }
    LaunchedEffect(text, spans) {
        if (value.text != text) {
            val sel = if (focused) {
                TextRange(
                    value.selection.start.coerceIn(0, text.length),
                    value.selection.end.coerceIn(0, text.length)
                )
            } else {
                TextRange(text.length)
            }
            value = TextFieldValue(text, sel)
            if (!pinned) {
                localStyle = if (sel.collapsed) {
                    RichText.typingStyleAtCursor(spans, sel.start)
                } else {
                    RichText.styleForRange(spans, sel.min, sel.max)
                }
            }
            lastCursor = sel.start
            if (focused) onSelectionAndStyle(sel, localStyle)
        } else if (!pinned) {
            localStyle = if (value.selection.collapsed) {
                RichText.typingStyleAtCursor(spans, value.selection.start)
            } else {
                RichText.styleForRange(spans, value.selection.min, value.selection.max)
            }
            if (focused) onSelectionAndStyle(value.selection, localStyle)
        }
    }
    fun applyFormat(op: RunFormatOp, arg: String? = null, range: TextRange? = null) {
        val target = range ?: value.selection
        val min = target.min
        val max = target.max
        when (op) {
            RunFormatOp.BOLD -> {
                if (target.collapsed) { localStyle = localStyle.copy(bold = !localStyle.bold); pinned = true }
                else {
                    val updated = RichText.toggleBold(spans, min, max, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, min, max)
                    pinned = false
                }
            }
            RunFormatOp.ITALIC -> {
                if (target.collapsed) { localStyle = localStyle.copy(italic = !localStyle.italic); pinned = true }
                else {
                    val updated = RichText.toggleItalic(spans, min, max, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, min, max)
                    pinned = false
                }
            }
            RunFormatOp.UNDERLINE -> {
                if (target.collapsed) { localStyle = localStyle.copy(underline = !localStyle.underline); pinned = true }
                else {
                    val updated = RichText.toggleUnderline(spans, min, max, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, min, max)
                    pinned = false
                }
            }
            RunFormatOp.STRIKETHROUGH -> {
                if (target.collapsed) { localStyle = localStyle.copy(strikethrough = !localStyle.strikethrough); pinned = true }
                else {
                    val updated = RichText.toggleStrikethrough(spans, min, max, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, min, max)
                    pinned = false
                }
            }
            RunFormatOp.CODE -> {
                if (target.collapsed) { localStyle = localStyle.copy(code = !localStyle.code); pinned = true }
                else {
                    val updated = RichText.toggleCode(spans, min, max, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, min, max)
                    pinned = false
                }
            }
            RunFormatOp.COLOR -> {
                if (target.collapsed) {
                    localStyle = localStyle.copy(color = arg?.takeIf { it != "default" })
                    pinned = true
                } else {
                    val updated = RichText.applyColor(spans, min, max, arg, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, min, max)
                    pinned = false
                }
            }
            RunFormatOp.HIGHLIGHT -> {
                if (target.collapsed) {
                    localStyle = localStyle.copy(highlight = arg?.takeIf { it != "default" })
                    pinned = true
                } else {
                    val updated = RichText.applyHighlight(spans, min, max, arg, value.text.length)
                    vm.updateColumnSpans(blockId, columnIndex, updated)
                    localStyle = RichText.styleForRange(updated, min, max)
                    pinned = false
                }
            }
            else -> Unit
        }
        onSelectionAndStyle(value.selection, localStyle)
    }
    LaunchedEffect(formatCommand.seq) {
        if (formatCommand.targetKey == cellKey && formatCommand.seq > 0) {
            applyFormat(formatCommand.op, formatCommand.arg, formatCommand.range)
        }
    }
    val style = MaterialTheme.typography.bodyLarge.copy(
        fontFamily = docTheme.editorFontFamily,
        color = if (textColor == "default") docTheme.bodyTextColor
        else documentColors[textColor] ?: docTheme.bodyTextColor
    )
    BasicTextField(
        value = value,
        onValueChange = { next ->
            if (next.text == value.text) {
                value = next
                if (!next.selection.collapsed) {
                    pinned = false
                    localStyle = RichText.styleForRange(spans, next.selection.min, next.selection.max)
                } else if (!pinned || (localStyle.isEmpty && lastCursor >= 0 && kotlin.math.abs(next.selection.start - lastCursor) > 1)) {
                    pinned = false
                    localStyle = RichText.typingStyleAtCursor(spans, next.selection.start)
                }
                lastCursor = next.selection.start
                onSelectionAndStyle(next.selection, localStyle)
            } else {
                val updatedSpans = RichText.applyEdit(value.text, spans, next.text, localStyle, newCursor = next.selection.start)
                value = next
                lastCursor = next.selection.start
                vm.updateColumnRichText(blockId, columnIndex, next.text, updatedSpans)
                onSelectionAndStyle(next.selection, localStyle)
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    onFocused()
                    if (!pinned) {
                        localStyle = if (value.selection.collapsed) {
                            RichText.typingStyleAtCursor(spans, value.selection.start)
                        } else {
                            RichText.styleForRange(spans, value.selection.min, value.selection.max)
                        }
                    }
                    lastCursor = value.selection.start
                    onSelectionAndStyle(value.selection, localStyle)
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) false
                else {
                    val ctrl = event.isCtrlPressed || event.isMetaPressed
                    when {
                        ctrl && event.key == Key.B -> { applyFormat(RunFormatOp.BOLD); true }
                        ctrl && event.key == Key.I -> { applyFormat(RunFormatOp.ITALIC); true }
                        ctrl && event.key == Key.U -> { applyFormat(RunFormatOp.UNDERLINE); true }
                        ctrl && event.key == Key.Z -> { vm.undo(event.isShiftPressed); true }
                        ctrl && event.key == Key.Y -> { vm.undo(true); true }
                        else -> false
                    }
                }
            },
        textStyle = style,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = autoCorrectEnabled),
        cursorBrush = SolidColor(docTheme.linkColor),
        visualTransformation = visual,
        decorationBox = { inner ->
            Box {
                if (value.text.isEmpty()) {
                    Text(
                        "Column ${columnIndex + 1}",
                        style = style.copy(color = docTheme.mutedTextColor.copy(alpha = 0.5f))
                    )
                }
                inner()
            }
        }
    )
}
