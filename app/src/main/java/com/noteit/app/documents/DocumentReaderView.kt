package com.noteit.app.documents

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.noteit.app.ui.theme.LocalDocumentTheme

@Composable
fun DocumentReaderView(
    doc: TextDocument,
    vm: DocumentViewModel,
    onOpenPdfReader: (attachmentName: String, title: String) -> Unit,
    backlinks: List<BacklinkEntry> = emptyList(),
    outgoingLinks: List<OutgoingLinkEntry> = emptyList(),
    onOpenLinkedDoc: (String) -> Unit = {},
    onOpenLinkedDocInSplit: (String) -> Unit = {},
    jumpToHeadingBlockId: String? = null,
    onJumpToHeadingHandled: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val visible = remember(doc.blocks) { TextEditing.visible(doc.blocks) }
    val headings = remember(doc.blocks) { doc.blocks.filter { TextEditing.headingLevel(it.kind) != null } }
    val listState = rememberLazyListState()
    var pendingJumpBlockId by remember(doc.id) { mutableStateOf<String?>(null) }

    fun jumpToBlock(blockId: String) {
        if (visible.none { it.id == blockId }) {
            val expanded = DocumentFindReplace.expandAncestorsForBlock(doc.blocks, blockId)
            if (expanded !== doc.blocks) {
                vm.change { it.copy(blocks = expanded) }
            }
        }
        pendingJumpBlockId = blockId
    }

    LaunchedEffect(jumpToHeadingBlockId) {
        val target = jumpToHeadingBlockId ?: return@LaunchedEffect
        jumpToBlock(target)
        onJumpToHeadingHandled()
    }

    LaunchedEffect(pendingJumpBlockId, visible) {
        val target = pendingJumpBlockId ?: return@LaunchedEffect
        val idx = visible.indexOfFirst { it.id == target }
        if (idx >= 0) {
            listState.animateScrollToItem(idx + 1) // +1 for reader-title item
            pendingJumpBlockId = null
        }
    }

    val pageBackground = if (doc.background == "default") docTheme.editorCanvas
    else (documentColors[doc.background] ?: Color.Transparent).copy(alpha = 0.14f)

    BoxWithConstraints(
        modifier = modifier.fillMaxSize().background(pageBackground)
    ) {
        val horizontalPadding = ((maxWidth - 720.dp) / 2f).coerceAtLeast(0.dp) + 20.dp
        key(doc.id) {
        SelectionContainer {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "reader-title") {
                    Column(Modifier.padding(bottom = 8.dp)) {
                        if (doc.coverColor != "default") {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 14.dp)
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(documentCoverColor(doc.coverColor))
                            )
                        }
                        Text(
                            doc.title.ifBlank { "Untitled document" },
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontSize = 36.sp,
                                lineHeight = 44.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = docTheme.editorFontFamily
                            ),
                            color = docTheme.headingPrimaryColor
                        )
                        if (doc.properties.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = docTheme.elevatedSurface.copy(alpha = 0.45f),
                                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    doc.properties.filter { it.key.isNotBlank() }.forEach { prop ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                "${prop.key}:",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = docTheme.editorFontFamily,
                                                    fontWeight = FontWeight.SemiBold
                                                ),
                                                color = docTheme.mutedTextColor
                                            )
                                            Text(
                                                prop.value.ifBlank { "—" },
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                                color = docTheme.bodyTextColor
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(top = 12.dp), color = docTheme.hairlineBorder)
                    }
                }

                items(visible, key = { "r-${it.id}" }) { block ->
                    if (block.kind == TextBlockKind.TEXT && block.text.isEmpty() && block.spans.isEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        return@items
                    }
                    val annotated = remember(block.text, block.spans, docTheme.linkColor, docTheme.elevatedSurface) {
                        buildReaderAnnotatedString(
                            text = block.text,
                            spans = block.spans,
                            linkColor = docTheme.linkColor,
                            codeBg = docTheme.elevatedSurface,
                            onLinkClick = { url -> runCatching { uriHandler.openUri(url) } },
                            onWikilinkClick = onOpenLinkedDoc
                        )
                    }
                    val align = when (block.alignment) {
                        "center" -> TextAlign.Center
                        "right" -> TextAlign.End
                        else -> TextAlign.Start
                    }
                    val baseFg = when {
                        block.textColor != "default" -> documentColors[block.textColor] ?: docTheme.bodyTextColor
                        block.kind == TextBlockKind.H1 || block.kind == TextBlockKind.H2 -> docTheme.headingPrimaryColor
                        block.kind == TextBlockKind.H3 -> docTheme.headingTertiaryColor
                        block.kind == TextBlockKind.TODO && block.checked -> docTheme.mutedTextColor
                        block.kind == TextBlockKind.QUOTE -> docTheme.mutedTextColor
                        else -> docTheme.bodyTextColor
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (block.depth.coerceIn(0, 6) * 18).dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        when (block.kind) {
                            TextBlockKind.H1, TextBlockKind.H2, TextBlockKind.H3 -> {
                                val headingStyle = when (block.kind) {
                                    TextBlockKind.H1 -> MaterialTheme.typography.headlineLarge
                                    TextBlockKind.H2 -> MaterialTheme.typography.headlineMedium
                                    else -> MaterialTheme.typography.titleLarge
                                }
                                Text(
                                    annotated,
                                    style = headingStyle.copy(fontFamily = docTheme.editorFontFamily, textAlign = align),
                                    color = baseFg,
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                                )
                            }
                            TextBlockKind.DIVIDER -> HorizontalDivider(
                                modifier = Modifier.padding(vertical = 10.dp),
                                color = docTheme.hairlineBorder
                            )
                            TextBlockKind.BULLET -> {
                                Text(
                                    TextEditing.bulletSymbol(block.depth),
                                    color = docTheme.mutedTextColor,
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                                Text(
                                    annotated,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = docTheme.editorFontFamily, textAlign = align),
                                    color = baseFg,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            TextBlockKind.NUMBER -> {
                                Text(
                                    "${TextEditing.number(doc.blocks, block.id)}.",
                                    color = docTheme.mutedTextColor,
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                                Text(
                                    annotated,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = docTheme.editorFontFamily, textAlign = align),
                                    color = baseFg,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            TextBlockKind.TODO -> {
                                Checkbox(
                                    checked = block.checked,
                                    onCheckedChange = { v -> vm.update(block.id) { it.copy(checked = v) } },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = docTheme.completedTaskColor,
                                        uncheckedColor = docTheme.mutedTextColor
                                    ),
                                    modifier = Modifier.size(28.dp).padding(end = 6.dp)
                                )
                                Text(
                                    annotated,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontFamily = docTheme.editorFontFamily,
                                        textDecoration = if (block.checked) TextDecoration.LineThrough else null
                                    ),
                                    color = baseFg,
                                    modifier = Modifier.weight(1f).padding(top = 3.dp)
                                )
                            }
                            TextBlockKind.TOGGLE -> {
                                IconButton(
                                    onClick = { vm.update(block.id) { it.copy(collapsed = !it.collapsed) } },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(
                                        if (block.collapsed) Icons.Default.ChevronRight else Icons.Default.ExpandMore,
                                        "Toggle",
                                        tint = docTheme.mutedTextColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    annotated,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = docTheme.editorFontFamily),
                                    color = baseFg,
                                    modifier = Modifier.weight(1f).padding(top = 2.dp)
                                )
                            }
                            TextBlockKind.QUOTE -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(IntrinsicSize.Min)
                                ) {
                                    Box(Modifier.width(3.dp).fillMaxHeight().background(docTheme.linkColor))
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        annotated,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontFamily = docTheme.editorFontFamily,
                                            fontStyle = FontStyle.Italic
                                        ),
                                        color = baseFg,
                                        modifier = Modifier.weight(1f).padding(vertical = 2.dp)
                                    )
                                }
                            }
                            TextBlockKind.CALLOUT -> {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = docTheme.linkColor.copy(alpha = 0.10f),
                                    border = BorderStroke(1.dp, docTheme.linkColor.copy(alpha = 0.35f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        annotated,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.editorFontFamily),
                                        color = baseFg,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                            TextBlockKind.CODE -> {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = docTheme.elevatedSurface.copy(alpha = 0.8f),
                                    border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
                                        Text(
                                            block.text,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            color = docTheme.bodyTextColor,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { clipboard.setText(AnnotatedString(block.text)) },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, "Copy code", tint = docTheme.mutedTextColor, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                            }
                            TextBlockKind.TABLE -> Unit
                            TextBlockKind.IMAGE -> {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                                    if (block.attachment != null) {
                                        AsyncImage(
                                            model = ImageRequest.Builder(LocalContext.current)
                                                .data(vm.store.attachment(block.attachment))
                                                .size(960, 720)
                                                .bitmapConfig(Bitmap.Config.RGB_565)
                                                .build(),
                                            contentDescription = block.text,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(8.dp))
                                        )
                                    }
                                    if (block.text.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(block.text, style = MaterialTheme.typography.bodySmall, color = docTheme.mutedTextColor)
                                    }
                                }
                            }
                            TextBlockKind.AUDIO -> {
                                if (block.attachment != null) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = docTheme.elevatedSurface.copy(alpha = 0.65f),
                                        border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                            TextButton(onClick = { vm.play(block) }) {
                                                Text(if (vm.playingId == block.id) "Stop playback" else "▶ Play", color = docTheme.linkColor)
                                            }
                                            Text(
                                                "${block.durationMs / 60000}:${(block.durationMs / 1000 % 60).toString().padStart(2, '0')}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                                color = docTheme.mutedTextColor
                                            )
                                            if (block.text.isNotBlank()) {
                                                Spacer(Modifier.width(10.dp))
                                                Text(block.text, style = MaterialTheme.typography.bodySmall, color = docTheme.mutedTextColor)
                                            }
                                        }
                                    }
                                }
                            }
                            TextBlockKind.PDF -> {
                                DocumentPdfCard(
                                    block = block,
                                    store = vm.store,
                                    onFocused = {},
                                    onPickPdf = {},
                                    onCaptionChange = {},
                                    onOpenReader = onOpenPdfReader,
                                    readOnly = true
                                )
                            }
                            TextBlockKind.COLUMNS_2, TextBlockKind.COLUMNS_3 -> {
                                val count = TextEditing.columnCount(block.kind)
                                val weights = TextEditing.normalizeColumnWeights(block.columnWeights, count)
                                val texts = TextEditing.normalizeColumnTexts(block.columns, count)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (i in 0 until count) {
                                        val colSpans = block.columnSpans.getOrElse(i) { emptyList() }
                                        val colAnnotated = remember(texts[i], colSpans, docTheme.linkColor, docTheme.elevatedSurface) {
                                            buildReaderAnnotatedString(
                                                text = texts[i],
                                                spans = colSpans,
                                                linkColor = docTheme.linkColor,
                                                codeBg = docTheme.elevatedSurface,
                                                onLinkClick = { url -> runCatching { uriHandler.openUri(url) } },
                                                onWikilinkClick = onOpenLinkedDoc
                                            )
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = docTheme.elevatedSurface.copy(alpha = 0.4f),
                                            border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                            modifier = Modifier.weight(weights[i])
                                        ) {
                                            Text(
                                                colAnnotated,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = docTheme.editorFontFamily),
                                                color = baseFg,
                                                modifier = Modifier.padding(10.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            TextBlockKind.TOC -> {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = docTheme.elevatedSurface.copy(alpha = 0.5f),
                                    border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            "Table of contents",
                                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = docTheme.chromeFontFamily),
                                            color = docTheme.bodyTextColor,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(bottom = 4.dp)
                                        )
                                        if (headings.isEmpty()) {
                                            Text(
                                                "No headings yet.",
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                                                color = docTheme.mutedTextColor
                                            )
                                        } else {
                                            headings.forEach { heading ->
                                                val level = TextEditing.headingLevel(heading.kind) ?: 1
                                                TextButton(
                                                    onClick = { jumpToBlock(heading.id) },
                                                    contentPadding = PaddingValues(
                                                        start = ((level - 1) * 12 + 4).dp,
                                                        end = 6.dp,
                                                        top = 2.dp,
                                                        bottom = 2.dp
                                                    )
                                                ) {
                                                    Text(
                                                        heading.text.ifBlank { "Untitled heading" },
                                                        color = docTheme.linkColor,
                                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.editorFontFamily)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            TextBlockKind.TEXT -> Text(
                                annotated,
                                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = docTheme.editorFontFamily, textAlign = align),
                                color = baseFg,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                if (backlinks.isNotEmpty() || outgoingLinks.isNotEmpty()) {
                    item(key = "reader-links-footer") {
                        DocumentLinksFooterCard(
                            backlinks = backlinks,
                            outgoingLinks = outgoingLinks,
                            onOpenDoc = onOpenLinkedDoc,
                            onOpenDocInSplit = onOpenLinkedDocInSplit,
                            modifier = Modifier.padding(top = 16.dp)
                        )
                    }
                }

                item {
                    Spacer(Modifier.height(48.dp))
                }
            }
        }
        }
    }
}

private fun buildReaderAnnotatedString(
    text: String,
    spans: List<InlineSpan>,
    linkColor: Color,
    codeBg: Color,
    onLinkClick: (String) -> Unit,
    onWikilinkClick: (String) -> Unit
): AnnotatedString = buildAnnotatedString {
    append(text)
    for (sp in spans) {
        val s = sp.start.coerceIn(0, text.length)
        val e = sp.end.coerceIn(s, text.length)
        if (s >= e) continue
        val isWikilink = !sp.linkedDocId.isNullOrBlank()
        val decors = buildList {
            if (sp.underline || !sp.linkUrl.isNullOrBlank() || isWikilink) add(TextDecoration.Underline)
            if (sp.strikethrough) add(TextDecoration.LineThrough)
        }
        val decoration = if (decors.isEmpty()) null else TextDecoration.combine(decors)
        val fg = sp.color?.let { documentColors[it] } ?: if (!sp.linkUrl.isNullOrBlank() || isWikilink) linkColor else Color.Unspecified
        val bg = sp.highlight?.let { documentColors[it]?.copy(alpha = 0.34f) }
            ?: if (sp.code) codeBg.copy(alpha = 0.75f)
            else if (isWikilink) linkColor.copy(alpha = 0.12f)
            else Color.Unspecified
        addStyle(
            SpanStyle(
                fontWeight = if (sp.bold) FontWeight.Bold else null,
                fontStyle = if (sp.italic) FontStyle.Italic else null,
                color = fg,
                background = bg,
                textDecoration = decoration,
                fontFamily = if (sp.code) FontFamily.Monospace else null
            ),
            s,
            e
        )
        if (isWikilink) {
            val targetId = sp.linkedDocId!!
            addLink(
                LinkAnnotation.Clickable(
                    tag = "wikilink:$targetId",
                    linkInteractionListener = { onWikilinkClick(targetId) }
                ),
                s,
                e
            )
        } else if (!sp.linkUrl.isNullOrBlank()) {
            addLink(
                LinkAnnotation.Url(
                    url = sp.linkUrl,
                    linkInteractionListener = { onLinkClick(sp.linkUrl) }
                ),
                s,
                e
            )
        }
    }
}
