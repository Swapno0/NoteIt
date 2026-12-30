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

private val BlockShape = RoundedCornerShape(8.dp)
private val CardShape = RoundedCornerShape(10.dp)
private val ImageShape = RoundedCornerShape(8.dp)
private val PillShape = CircleShape

// Named user-selectable ink/tint overrides for custom text, headings, highlights, blocks, cover & page colors.
// "default" always inherits the active theme color from LocalDocumentTheme.
internal val documentColors = linkedMapOf(
    "default" to Color.Transparent,
    "gray" to Color(0xFF64748B),
    "brown" to Color(0xFF966B4B),
    "orange" to Color(0xFFD66B19),
    "yellow" to Color(0xFFC39511),
    "green" to Color(0xFF31845B),
    "blue" to Color(0xFF4C8BF5),
    "purple" to Color(0xFF9062BC),
    "pink" to Color(0xFFC65E95),
    "red" to Color(0xFFE05252)
)

internal fun documentCoverColor(name: String): Color = documentColors[name] ?: Color(0xFF4C8BF5)

@Composable
private fun blockBackgroundTint(name: String): Color {
    val docTheme = LocalDocumentTheme.current
    return if (name == "default") docTheme.editorCanvas
    else (documentColors[name] ?: Color.Transparent).copy(alpha = 0.16f)
}

private data class ColumnFormatCommand(
    val targetKey: String,
    val op: RunFormatOp,
    val arg: String? = null,
    val range: TextRange? = null,
    val seq: Int = 0
)

private val PairStringSaver = listSaver<Pair<String, String>?, String>(
    save = { pair -> if (pair == null) emptyList() else listOf(pair.first, pair.second) },
    restore = { list -> if (list.size == 2) list[0] to list[1] else null }
)

private fun spansVisualTransformation(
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

/**
 * Theme-driven document editor body hosted inside DocumentsWorkspaceScreen.
 * Uses native Android EditText for continuous text runs (cross-paragraph selection, 60/120fps typing,
 * swipe-to-indent on any line, wikilinks) and inline Compose cards for images, audio, PDFs,
 * dividers, TOC, and columns.
 */
@Composable
fun DocumentEditorBody(
    vm: DocumentViewModel,
    paletteRequest: String? = null,
    onPaletteHandled: () -> Unit = {},
    helpRequest: Boolean = false,
    onHelpHandled: () -> Unit = {},
    isReaderMode: Boolean = false,
    findBarOpen: Boolean = false,
    onToggleFindBar: () -> Unit = {},
    onCloseFindBar: () -> Unit = {},
    propertiesRequest: Int = 0,
    onPropertiesRequestHandled: () -> Unit = {},
    jumpToHeadingBlockId: String? = null,
    onJumpToHeadingHandled: () -> Unit = {},
    documentsById: Map<String, DocumentSummary> = emptyMap(),
    backlinks: List<BacklinkEntry> = emptyList(),
    outgoingLinks: List<OutgoingLinkEntry> = emptyList(),
    onOpenLinkedDoc: (String) -> Unit = {},
    onOpenLinkedDocInSplit: (String) -> Unit = {},
    onCreateLinkedDoc: (title: String, onCreated: (String) -> Unit) -> Unit = { _, _ -> },
    onOpenQuickSwitcher: () -> Unit = {},
    onPaneFocused: () -> Unit = {},
    autoCorrectEnabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val docTheme = LocalDocumentTheme.current
    val uriHandler = LocalUriHandler.current
    val saveError by vm.store.error.collectAsState()
    val doc = vm.document

    var imageTarget by rememberSaveable(stateSaver = PairStringSaver) { mutableStateOf(null) }
    var audioRecordTarget by rememberSaveable(stateSaver = PairStringSaver) { mutableStateOf(null) }
    var audioImportTarget by rememberSaveable(stateSaver = PairStringSaver) { mutableStateOf(null) }
    var pdfTarget by rememberSaveable(stateSaver = PairStringSaver) { mutableStateOf(null) }

    var activeColumnKey by remember(doc?.id) { mutableStateOf<String?>(null) }
    var activeRunSelection by remember(doc?.id) { mutableStateOf<RunSelectionState?>(null) }
    var activeColumnSelection by remember(doc?.id) { mutableStateOf(TextRange.Zero) }
    var activeColumnStyle by remember(doc?.id) { mutableStateOf(InlineStyle()) }
    var slashState by remember(doc?.id) { mutableStateOf<Pair<String, String>?>(null) }
    var wikilinkTriggerState by remember(doc?.id) { mutableStateOf<Pair<String, WikilinkTrigger>?>(null) }
    var wikilinkInsertReq by remember(doc?.id) { mutableStateOf(WikilinkInsertRequest("", 0, 0, "", "", seq = 0)) }
    var pendingDeleteBlock by remember(doc?.id) { mutableStateOf<TextBlock?>(null) }

    var runFormatReq by remember(doc?.id) { mutableStateOf(ContinuousFormatRequest("", RunFormatOp.BOLD, seq = 0)) }
    var colFormatReq by remember(doc?.id) { mutableStateOf(ColumnFormatCommand("", RunFormatOp.BOLD, seq = 0)) }
    var colorSelectionSnapshot by remember(doc?.id) { mutableStateOf<Triple<Boolean, String, IntRange>?>(null) }
    var highlightSelectionSnapshot by remember(doc?.id) { mutableStateOf<Triple<Boolean, String, IntRange>?>(null) }
    var linkDialogSnapshot by remember(doc?.id) { mutableStateOf<Triple<String, IntRange, String>?>(null) }
    var showLinkDialog by remember(doc?.id) { mutableStateOf(false) }

    var propertiesExpanded by remember(doc?.id) { mutableStateOf(doc?.properties?.isNotEmpty() == true) }
    var openPdfReader by remember(doc?.id) { mutableStateOf<Pair<File, String>?>(null) }

    var findQuery by remember(doc?.id) { mutableStateOf("") }
    var replaceText by remember(doc?.id) { mutableStateOf("") }
    var findMatchIndex by remember(doc?.id, findQuery) { mutableIntStateOf(0) }

    var scrollRequest by remember(doc?.id) { mutableIntStateOf(0) }
    var focusRequestBlockId by remember(doc?.id) { mutableStateOf<String?>(null) }
    var palette by remember(doc?.id) { mutableStateOf<String?>(null) }
    var addMenu by remember(doc?.id) { mutableStateOf(false) }
    var showHelp by remember(doc?.id) { mutableStateOf(false) }

    LaunchedEffect(paletteRequest) {
        if (paletteRequest != null) {
            palette = paletteRequest
            onPaletteHandled()
        }
    }
    LaunchedEffect(helpRequest) {
        if (helpRequest) {
            showHelp = true
            onHelpHandled()
        }
    }
    LaunchedEffect(propertiesRequest) {
        if (propertiesRequest > 0) {
            propertiesExpanded = true
            if (doc != null && doc.properties.isEmpty()) {
                vm.updateProperties(listOf(DocumentProperty(key = "tags", value = "", type = DocumentPropertyType.LIST)))
            }
            onPropertiesRequestHandled()
        }
    }
    LaunchedEffect(vm.focusId) {
        val target = vm.focusId
        if (target != null && target != activeRunSelection?.focusedBlockId) {
            focusRequestBlockId = target
        }
    }
    LaunchedEffect(jumpToHeadingBlockId, isReaderMode) {
        if (isReaderMode) return@LaunchedEffect
        val target = jumpToHeadingBlockId ?: return@LaunchedEffect
        if (doc != null) {
            val expanded = DocumentFindReplace.expandAncestorsForBlock(doc.blocks, target)
            if (expanded !== doc.blocks) {
                vm.change { it.copy(blocks = expanded) }
            }
        }
        vm.focusId = target
        focusRequestBlockId = target
        onJumpToHeadingHandled()
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = imageTarget
        if (uri != null && target != null) vm.image(uri, target.first, target.second)
        imageTarget = null
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = pdfTarget
        if (uri != null && target != null) vm.pdf(uri, target.first, target.second)
        pdfTarget = null
    }
    val audioFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = audioImportTarget
        if (uri != null && target != null) vm.importAudio(uri, target.first, target.second)
        audioImportTarget = null
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val target = audioRecordTarget
        if (granted && target != null) vm.record(target.second, target.first)
        else if (!granted) vm.error = "Microphone permission is needed to record audio."
        audioRecordTarget = null
    }

    val currentStyle = if (activeColumnKey != null) activeColumnStyle else activeRunSelection?.activeStyle ?: InlineStyle()
    val focusedBlockId = activeRunSelection?.focusedBlockId?.takeIf { it.isNotEmpty() } ?: vm.focusId

    fun indentCurrentSelection(out: Boolean) {
        val selIds = if (activeColumnKey == null) activeRunSelection?.selectedBlockIds.orEmpty() else emptyList()
        when {
            selIds.size > 1 -> vm.indentMultiple(selIds, out)
            selIds.size == 1 -> vm.indent(selIds.first(), out)
            else -> focusedBlockId?.let { vm.indent(it, out) }
        }
    }

    fun dispatchFormat(op: RunFormatOp, arg: String? = null, overrideRange: IntRange? = null, overrideTargetKey: String? = null, forceColumn: Boolean? = null) {
        val isCol = forceColumn ?: (activeColumnKey != null)
        if (isCol) {
            val key = overrideTargetKey ?: activeColumnKey ?: return
            val range = overrideRange?.let { TextRange(it.first, it.last) }
            colFormatReq = ColumnFormatCommand(key, op, arg, range, colFormatReq.seq + 1)
        } else {
            val fallbackRunKey = doc?.let { d ->
                ContinuousRunCodec.partition(TextEditing.visible(d.blocks))
                    .filterIsInstance<EditorSegment.TextRun>()
                    .firstOrNull()?.runKey
            }
            val runKey = overrideTargetKey ?: activeRunSelection?.runKey ?: fallbackRunKey ?: return
            val selS = overrideRange?.first ?: if (activeRunSelection?.runKey == runKey) activeRunSelection?.start else 0
            val selE = overrideRange?.last ?: if (activeRunSelection?.runKey == runKey) activeRunSelection?.end else 0
            runFormatReq = ContinuousFormatRequest(runKey, op, arg, selS, selE, runFormatReq.seq + 1)
        }
    }

    fun requestRemoveBlock(block: TextBlock) {
        if (!TextEditing.isContinuousTextKind(block.kind)) {
            pendingDeleteBlock = block
        } else {
            vm.remove(block.id)
        }
    }

    fun openPropertiesCard() {
        propertiesExpanded = true
        if (doc != null && doc.properties.isEmpty()) {
            vm.addProperty(DocumentProperty(key = "tags", value = "", type = DocumentPropertyType.LIST))
        }
    }

    fun insert(kind: TextBlockKind, existing: String? = null) {
        val docId = vm.document?.id ?: return
        val id = existing ?: vm.add(kind, after = focusedBlockId)
        if (existing != null) {
            val colCount = TextEditing.columnCount(kind)
            vm.update(id) {
                if (colCount > 0) it.copy(
                    kind = kind,
                    text = "",
                    spans = emptyList(),
                    columns = List(colCount) { "" },
                    columnSpans = List(colCount) { emptyList() },
                    columnWeights = TextEditing.defaultColumnWeights(colCount)
                ) else it.copy(kind = kind, text = "", spans = emptyList())
            }
        }
        slashState = null
        when (kind) {
            TextBlockKind.IMAGE -> { imageTarget = docId to id; imagePicker.launch("image/*") }
            TextBlockKind.PDF -> { pdfTarget = docId to id; pdfPicker.launch("application/pdf") }
            TextBlockKind.AUDIO -> { audioRecordTarget = docId to id; audioPermission.launch(Manifest.permission.RECORD_AUDIO) }
            TextBlockKind.DIVIDER, TextBlockKind.TOC, TextBlockKind.COLUMNS_2, TextBlockKind.COLUMNS_3 -> {
                if (kind == TextBlockKind.DIVIDER || kind == TextBlockKind.TOC) {
                    vm.ensureEditableAfter(id)
                }
            }
            else -> {
                vm.focusId = id
                focusRequestBlockId = id
            }
        }
    }

    fun openLinkEditor() {
        val runSel = activeRunSelection ?: return
        if (activeColumnKey != null) return
        val existingLink = runSel.linkAtCursor
        val targetRange = existingLink?.first ?: minOf(runSel.start, runSel.end)..maxOf(runSel.start, runSel.end)
        if (targetRange.first >= targetRange.last) {
            vm.error = "Select some text first to add a link."
            return
        }
        linkDialogSnapshot = Triple(runSel.runKey, targetRange, existingLink?.second.orEmpty())
        showLinkDialog = true
    }

    val findMatches = remember(doc?.blocks, findBarOpen, findQuery) {
        if (findBarOpen && doc != null && findQuery.isNotEmpty()) {
            DocumentFindReplace.findMatches(doc.blocks, findQuery)
        } else emptyList()
    }
    val safeMatchIndex = if (findMatches.isEmpty()) 0 else findMatchIndex.coerceIn(0, findMatches.lastIndex)
    val activeFindMatch = findMatches.getOrNull(safeMatchIndex)

    var wordStats by remember(doc?.id) { mutableStateOf<DocumentWordStats?>(null) }
    LaunchedEffect(doc) {
        val current = doc ?: run {
            wordStats = null
            return@LaunchedEffect
        }
        if (wordStats != null) kotlinx.coroutines.delay(300)
        wordStats = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            DocumentStats.compute(current)
        }
    }
    val pageBackground = if (doc == null || doc.background == "default") docTheme.editorCanvas
    else blockBackgroundTint(doc.background)

    Column(
        modifier = modifier
            .background(pageBackground)
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onPaneFocused
            )
    ) {
        if (vm.recordingId != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(docTheme.elevatedSurface)
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    "● Recording • stops when you leave this tab",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.dangerColor
                )
                TextButton(onClick = vm::stopRecording) {
                    Text("Stop", color = docTheme.dangerColor)
                }
            }
        }

        if (doc != null && findBarOpen && !isReaderMode) {
            DocumentFindReplaceBar(
                query = findQuery,
                onQueryChange = { findQuery = it; findMatchIndex = 0 },
                replaceText = replaceText,
                onReplaceTextChange = { replaceText = it },
                matchCount = findMatches.size,
                currentIndex = safeMatchIndex,
                onPrev = {
                    if (findMatches.isNotEmpty()) {
                        findMatchIndex = (safeMatchIndex - 1 + findMatches.size) % findMatches.size
                        scrollRequest++
                    }
                },
                onNext = {
                    if (findMatches.isNotEmpty()) {
                        findMatchIndex = (safeMatchIndex + 1) % findMatches.size
                        scrollRequest++
                    }
                },
                onReplaceOne = {
                    val m = activeFindMatch ?: return@DocumentFindReplaceBar
                    val updated = DocumentFindReplace.replaceOne(doc.blocks, m, replaceText)
                    vm.replaceBlocks(updated)
                    val nextMatches = DocumentFindReplace.findMatches(updated, findQuery)
                    val inserted = DocumentFindReplace.countMatches(replaceText, findQuery)
                    findMatchIndex = if (nextMatches.isEmpty()) 0 else (safeMatchIndex + inserted) % nextMatches.size
                    scrollRequest++
                },
                onReplaceAll = {
                    val (updated, _) = DocumentFindReplace.replaceAll(doc.blocks, findQuery, replaceText)
                    vm.replaceBlocks(updated)
                },
                onClose = onCloseFindBar
            )
        }

        if (doc == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = docTheme.linkColor)
            }
        } else if (isReaderMode) {
            DocumentReaderView(
                doc = doc,
                vm = vm,
                onOpenPdfReader = { name, title ->
                    val file = runCatching { vm.store.attachment(name) }.getOrNull()
                    if (file != null && file.exists()) openPdfReader = file to title
                },
                backlinks = backlinks,
                outgoingLinks = outgoingLinks,
                onOpenLinkedDoc = onOpenLinkedDoc,
                onOpenLinkedDocInSplit = onOpenLinkedDocInSplit,
                jumpToHeadingBlockId = jumpToHeadingBlockId,
                onJumpToHeadingHandled = onJumpToHeadingHandled,
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        } else key(doc.id) {
            val list = rememberLazyListState(vm.scrollIndex)
            val visible = remember(doc.blocks) { TextEditing.visible(doc.blocks) }
            val segments = remember(visible) { ContinuousRunCodec.partition(visible) }
            val headings = remember(doc.blocks) {
                doc.blocks.filter { TextEditing.headingLevel(it.kind) != null }
            }

            LaunchedEffect(list.firstVisibleItemIndex) { vm.scrollIndex = list.firstVisibleItemIndex }
            LaunchedEffect(scrollRequest, activeFindMatch, visible) {
                val targetBlockId = activeFindMatch?.blockId ?: return@LaunchedEffect
                if (visible.none { it.id == targetBlockId }) {
                    val expanded = DocumentFindReplace.expandAncestorsForBlock(doc.blocks, targetBlockId)
                    if (expanded !== doc.blocks) {
                        vm.change { it.copy(blocks = expanded) }
                    }
                    return@LaunchedEffect
                }
                val segIdx = segments.indexOfFirst { seg ->
                    when (seg) {
                        is EditorSegment.TextRun -> seg.blocks.any { it.id == targetBlockId }
                        is EditorSegment.CardBlock -> seg.block.id == targetBlockId
                    }
                }
                if (segIdx >= 0) {
                    val headerCount = 1 + if (doc.properties.isNotEmpty() || propertiesExpanded) 1 else 0
                    val itemIdx = segIdx + headerCount
                    if (list.layoutInfo.visibleItemsInfo.none { it.index == itemIdx }) {
                        list.animateScrollToItem(itemIdx)
                    }
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val horizontalPadding = ((maxWidth - 720.dp) / 2f).coerceAtLeast(0.dp) + 18.dp
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = list,
                    contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item(key = "title") {
                        Column(Modifier.padding(bottom = 10.dp)) {
                            if (doc.coverColor != "default") {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 14.dp)
                                        .height(6.dp)
                                        .clip(PillShape)
                                        .background(documentCoverColor(doc.coverColor))
                                )
                            }
                            BasicTextField(
                                value = doc.title,
                                onValueChange = { raw ->
                                    if (raw.contains('\n')) {
                                        val cleaned = raw.replace("\n", "")
                                        if (cleaned != doc.title) vm.change { it.copy(title = cleaned) }
                                        val firstEditable = visible.firstOrNull { TextEditing.isContinuousTextKind(it.kind) }
                                            ?: doc.blocks.firstOrNull()
                                        if (firstEditable != null) {
                                            vm.focusId = firstEditable.id
                                            focusRequestBlockId = firstEditable.id
                                        }
                                    } else {
                                        vm.change { it.copy(title = raw) }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .onFocusChanged { if (it.isFocused) onPaneFocused() },
                                textStyle = MaterialTheme.typography.headlineLarge.copy(
                                    fontSize = 36.sp,
                                    lineHeight = 44.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = docTheme.editorFontFamily,
                                    color = docTheme.headingPrimaryColor
                                ),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(autoCorrectEnabled = autoCorrectEnabled),
                                cursorBrush = SolidColor(docTheme.linkColor),
                                decorationBox = { inner ->
                                    Box {
                                        if (doc.title.isEmpty()) {
                                            Text(
                                                "Untitled document",
                                                style = MaterialTheme.typography.headlineLarge.copy(
                                                    fontSize = 36.sp,
                                                    lineHeight = 44.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = docTheme.editorFontFamily
                                                ),
                                                color = docTheme.mutedTextColor.copy(alpha = 0.55f)
                                            )
                                        }
                                        inner()
                                    }
                                }
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(top = 8.dp),
                                color = docTheme.hairlineBorder
                            )
                        }
                    }

                    if (doc.properties.isNotEmpty() || propertiesExpanded) {
                        item(key = "properties") {
                            DocumentPropertiesCard(
                                properties = doc.properties,
                                expanded = propertiesExpanded,
                                onExpandedChange = { propertiesExpanded = it },
                                onAddProperty = vm::addProperty,
                                onUpdateProperty = vm::updateProperty,
                                onRemoveProperty = vm::removeProperty
                            )
                        }
                    }

                    items(segments, key = { it.key }) { seg ->
                        when (seg) {
                            is EditorSegment.TextRun -> {
                                val isFirstRun = seg === segments.firstOrNull()
                                ContinuousTextRunEditor(
                                    runKey = seg.runKey,
                                    runBlocks = seg.blocks,
                                    allDocBlocks = doc.blocks,
                                    isFirstRunInDoc = isFirstRun,
                                    hasExistingProperties = doc.properties.isNotEmpty(),
                                    formatRequest = runFormatReq,
                                    focusRequestBlockId = focusRequestBlockId,
                                    onFocusRequestHandled = { focusRequestBlockId = null },
                                    findMatches = findMatches,
                                    activeFindMatch = activeFindMatch,
                                    onRunBlocksChanged = { oldRun, newRun ->
                                        vm.replaceRun(oldRun, newRun)
                                    },
                                    onSpecialAction = { action ->
                                        when (action) {
                                            RunSpecialAction.None -> Unit
                                            RunSpecialAction.OpenProperties -> openPropertiesCard()
                                            is RunSpecialAction.ConvertBlockKind -> insert(action.kind, action.blockId)
                                            is RunSpecialAction.InsertAfter -> insert(action.kind, null)
                                        }
                                    },
                                    onSelectionChanged = { state ->
                                        activeColumnKey = null
                                        activeRunSelection = state
                                        vm.focusId = state.focusedBlockId
                                    },
                                    onSwipeIndent = { blockId, out -> vm.indent(blockId, out) },
                                    onIndentSelection = { ids, out -> vm.indentMultiple(ids, out) },
                                    onToggleTodo = { blockId ->
                                        vm.update(blockId) { it.copy(checked = !it.checked) }
                                    },
                                    onToggleCollapse = { blockId ->
                                        vm.update(blockId) { it.copy(collapsed = !it.collapsed) }
                                    },
                                    onSlashQueryChanged = { blockId, q ->
                                        slashState = if (q != null) blockId to q else if (slashState?.first == blockId) null else slashState
                                    },
                                    onKeyAction = { keyAction ->
                                        when (keyAction) {
                                            RunKeyAction.Undo -> vm.undo(false)
                                            RunKeyAction.Redo -> vm.undo(true)
                                            RunKeyAction.Bold -> dispatchFormat(RunFormatOp.BOLD, forceColumn = false)
                                            RunKeyAction.Italic -> dispatchFormat(RunFormatOp.ITALIC, forceColumn = false)
                                            RunKeyAction.Underline -> dispatchFormat(RunFormatOp.UNDERLINE, forceColumn = false)
                                            RunKeyAction.Link -> openLinkEditor()
                                            RunKeyAction.Find -> onToggleFindBar()
                                            RunKeyAction.QuickSwitcher -> onOpenQuickSwitcher()
                                            is RunKeyAction.SetKind -> vm.update(keyAction.blockId) { it.copy(kind = keyAction.kind) }
                                        }
                                    },
                                    onDeleteBlock = { blockId ->
                                        val target = doc.blocks.firstOrNull { it.id == blockId }
                                        if (target != null) requestRemoveBlock(target)
                                    },
                                    wikilinkInsertRequest = wikilinkInsertReq,
                                    onWikilinkQueryChanged = { rk, trigger ->
                                        if (trigger != null) {
                                            wikilinkTriggerState = rk to trigger
                                        } else if (wikilinkTriggerState?.first == rk) {
                                            wikilinkTriggerState = null
                                        }
                                    },
                                    onFocused = onPaneFocused,
                                    autoCorrectEnabled = autoCorrectEnabled,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            is EditorSegment.CardBlock -> {
                                val block = seg.block
                                when (block.kind) {
                                    TextBlockKind.DIVIDER -> {
                                        val isSelected = vm.focusId == block.id && activeColumnKey == null && activeRunSelection == null
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(BlockShape)
                                                .clickable {
                                                    onPaneFocused()
                                                    activeColumnKey = null
                                                    activeRunSelection = null
                                                    vm.focusId = block.id
                                                }
                                                .padding(vertical = 10.dp, horizontal = 4.dp)
                                        ) {
                                            HorizontalDivider(
                                                modifier = Modifier.weight(1f),
                                                thickness = if (isSelected) 2.dp else 1.dp,
                                                color = if (isSelected) docTheme.linkColor else docTheme.hairlineBorder
                                            )
                                            if (isSelected) {
                                                Spacer(Modifier.width(6.dp))
                                                IconButton(
                                                    onClick = { requestRemoveBlock(block) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Close,
                                                        contentDescription = "Delete divider",
                                                        tint = docTheme.dangerColor,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    TextBlockKind.TABLE -> Unit
                                    TextBlockKind.PDF -> DocumentPdfCard(
                                        block = block,
                                        store = vm.store,
                                        onFocused = { onPaneFocused(); activeColumnKey = null; activeRunSelection = null; vm.focusId = block.id },
                                        onPickPdf = { pdfTarget = doc.id to block.id; pdfPicker.launch("application/pdf") },
                                        onCaptionChange = { caption -> vm.update(block.id) { it.copy(text = caption) } },
                                        onOpenReader = { name, title ->
                                            val file = runCatching { vm.store.attachment(name) }.getOrNull()
                                            if (file != null && file.exists()) openPdfReader = file to title
                                        },
                                        onDelete = { requestRemoveBlock(block) }
                                    )
                                    TextBlockKind.IMAGE -> {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                                .clip(CardShape)
                                                .background(docTheme.elevatedSurface.copy(alpha = 0.55f))
                                                .border(1.dp, docTheme.hairlineBorder, CardShape)
                                                .padding(8.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
                                            ) {
                                                Text(
                                                    "Image",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                                    color = docTheme.mutedTextColor,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                IconButton(
                                                    onClick = { requestRemoveBlock(block) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Default.DeleteOutline,
                                                        contentDescription = "Remove image",
                                                        tint = docTheme.dangerColor,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            if (block.attachment != null) {
                                                AsyncImage(
                                                    model = ImageRequest.Builder(LocalContext.current)
                                                        .data(vm.store.attachment(block.attachment))
                                                        .size(960, 720)
                                                        .bitmapConfig(Bitmap.Config.RGB_565)
                                                        .build(),
                                                    contentDescription = block.text.ifBlank { "Note image" },
                                                    contentScale = ContentScale.Fit,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .heightIn(max = 320.dp)
                                                        .clip(ImageShape)
                                                        .clickable { onPaneFocused(); activeColumnKey = null; activeRunSelection = null; vm.focusId = block.id }
                                                )
                                            } else {
                                                FilledTonalButton(
                                                    onClick = { insert(TextBlockKind.IMAGE, block.id) },
                                                    shape = BlockShape,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    Spacer(Modifier.width(8.dp))
                                                    Text("Choose image")
                                                }
                                            }
                                            Spacer(Modifier.height(6.dp))
                                            CaptionField(
                                                text = block.text,
                                                centerText = true,
                                                autoCorrectEnabled = autoCorrectEnabled,
                                                onFocused = { onPaneFocused(); activeColumnKey = null; activeRunSelection = null; vm.focusId = block.id },
                                                onChange = { next -> vm.update(block.id) { it.copy(text = next) } }
                                            )
                                        }
                                    }
                                    TextBlockKind.AUDIO -> {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                                .clip(BlockShape)
                                                .background(docTheme.elevatedSurface.copy(alpha = 0.65f))
                                                .border(1.dp, docTheme.hairlineBorder, BlockShape)
                                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                TextButton(onClick = {
                                                    onPaneFocused()
                                                    activeColumnKey = null
                                                    activeRunSelection = null
                                                    vm.focusId = block.id
                                                    if (vm.recordingId == block.id) vm.stopRecording()
                                                    else if (block.attachment != null) vm.play(block)
                                                    else { audioRecordTarget = doc.id to block.id; audioPermission.launch(Manifest.permission.RECORD_AUDIO) }
                                                }) {
                                                    Text(
                                                        when {
                                                            vm.recordingId == block.id -> "Stop recording"
                                                            vm.playingId == block.id -> "Stop playback"
                                                            block.attachment == null -> "Record"
                                                            else -> "▶ Play"
                                                        },
                                                        color = if (vm.recordingId == block.id) docTheme.dangerColor else docTheme.linkColor
                                                    )
                                                }
                                                if (block.attachment == null && vm.recordingId != block.id) {
                                                    TextButton(onClick = {
                                                        onPaneFocused()
                                                        activeColumnKey = null
                                                        activeRunSelection = null
                                                        vm.focusId = block.id
                                                        audioImportTarget = doc.id to block.id
                                                        audioFilePicker.launch("audio/*")
                                                    }) {
                                                        Text("Import file", color = docTheme.mutedTextColor)
                                                    }
                                                }
                                                if (block.attachment != null) {
                                                    Text(
                                                        "${block.durationMs / 60000}:${(block.durationMs / 1000 % 60).toString().padStart(2, '0')}",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                                        color = docTheme.mutedTextColor
                                                    )
                                                }
                                                Spacer(Modifier.weight(1f))
                                                IconButton(
                                                    onClick = { requestRemoveBlock(block) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Default.DeleteOutline,
                                                        contentDescription = "Remove audio",
                                                        tint = docTheme.dangerColor,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            CaptionField(
                                                text = block.text,
                                                centerText = false,
                                                autoCorrectEnabled = autoCorrectEnabled,
                                                onFocused = { onPaneFocused(); activeColumnKey = null; activeRunSelection = null; vm.focusId = block.id },
                                                onChange = { next -> vm.update(block.id) { it.copy(text = next) } }
                                            )
                                        }
                                    }
                                    TextBlockKind.TOC -> {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                                .clip(CardShape)
                                                .background(docTheme.elevatedSurface.copy(alpha = 0.5f))
                                                .border(1.dp, docTheme.hairlineBorder, CardShape)
                                                .padding(10.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text(
                                                    "Table of contents",
                                                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = docTheme.chromeFontFamily),
                                                    color = docTheme.bodyTextColor,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .padding(4.dp)
                                                        .clickable { onPaneFocused(); activeColumnKey = null; activeRunSelection = null; vm.focusId = block.id }
                                                )
                                                IconButton(
                                                    onClick = { requestRemoveBlock(block) },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Default.DeleteOutline,
                                                        contentDescription = "Remove table of contents",
                                                        tint = docTheme.dangerColor,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            if (headings.isEmpty()) {
                                                Text(
                                                    "Headings will appear here.",
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                                                    color = docTheme.mutedTextColor,
                                                    modifier = Modifier.padding(4.dp)
                                                )
                                            }
                                            headings.forEach { heading ->
                                                TextButton(
                                                    onClick = {
                                                        activeColumnKey = null
                                                        vm.change {
                                                            it.copy(
                                                                blocks = it.blocks.map { b ->
                                                                    if (b.collapsed) b.copy(collapsed = false) else b
                                                                }
                                                            )
                                                        }
                                                        vm.focusId = heading.id
                                                        focusRequestBlockId = heading.id
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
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
                                    TextBlockKind.COLUMNS_2, TextBlockKind.COLUMNS_3 -> {
                                        ColumnsBlockRow(
                                            block = block,
                                            vm = vm,
                                            formatCommand = colFormatReq,
                                            autoCorrectEnabled = autoCorrectEnabled,
                                            onColumnFocused = { cellKey ->
                                                onPaneFocused()
                                                activeColumnKey = cellKey
                                                vm.focusId = block.id
                                            },
                                            onSelectionAndStyle = { sel, style ->
                                                activeColumnSelection = sel
                                                activeColumnStyle = style
                                            },
                                            onDelete = { requestRemoveBlock(block) }
                                        )
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    }

                    item(key = "footer") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            wordStats?.let { stats ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    Text(
                                        "${stats.words} words · ${stats.chars} chars",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = docTheme.editorFontFamily,
                                            fontSize = 10.sp
                                        ),
                                        color = docTheme.mutedTextColor.copy(alpha = 0.75f)
                                    )
                                }
                            }
                            if (backlinks.isNotEmpty() || outgoingLinks.isNotEmpty()) {
                                DocumentLinksFooterCard(
                                    backlinks = backlinks,
                                    outgoingLinks = outgoingLinks,
                                    onOpenDoc = onOpenLinkedDoc,
                                    onOpenDocInSplit = onOpenLinkedDocInSplit,
                                    modifier = Modifier.padding(top = 12.dp)
                                )
                            }
                            val bottomTapInteraction = remember { MutableInteractionSource() }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(160.dp)
                                    .clickable(
                                        interactionSource = bottomTapInteraction,
                                        indication = null
                                    ) {
                                        onPaneFocused()
                                        activeColumnKey = null
                                        vm.continueWriting()
                                        focusRequestBlockId = vm.focusId
                                    }
                            )
                        }
                    }
                }
            }

            // Slash command quick-picker bar (appears above toolbar when typing /command).
            slashState?.let { (slashBlockId, query) ->
                val matches = TextEditing.filterCommands(query)
                if (matches.isNotEmpty()) {
                    HorizontalDivider(color = docTheme.hairlineBorder)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(docTheme.elevatedSurface)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        matches.take(8).forEach { cmd ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = docTheme.editorCanvas,
                                border = BorderStroke(1.dp, docTheme.hairlineBorder),
                                modifier = Modifier.clickable { insert(cmd.kind, slashBlockId) }
                            ) {
                                Text(
                                    "/${cmd.key}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                    color = docTheme.linkColor,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Wikilink autocomplete bar (appears above toolbar when typing [[query).
            wikilinkTriggerState?.let { (rk, trigger) ->
                val q = trigger.query.trim().lowercase()
                val matches = documentsById.values
                    .filter { !it.deleted && it.id != doc.id && (q.isEmpty() || it.title.lowercase().contains(q)) }
                    .sortedByDescending { it.updatedAt }
                    .take(8)
                val exactMatch = q.isNotEmpty() && documentsById.values.any { !it.deleted && it.title.equals(trigger.query.trim(), ignoreCase = true) }
                HorizontalDivider(color = docTheme.hairlineBorder)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(docTheme.elevatedSurface)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "[[",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily, fontWeight = FontWeight.Bold),
                        color = docTheme.mutedTextColor
                    )
                    if (trigger.query.trim().isNotEmpty() && !exactMatch) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = docTheme.activePillBackground,
                            modifier = Modifier.clickable {
                                val newTitle = trigger.query.trim()
                                wikilinkTriggerState = null
                                onCreateLinkedDoc(newTitle) { createdId ->
                                    wikilinkInsertReq = WikilinkInsertRequest(
                                        runKey = rk,
                                        globalStart = trigger.globalStart,
                                        globalEnd = trigger.globalEnd,
                                        targetDocId = createdId,
                                        targetTitle = newTitle,
                                        seq = wikilinkInsertReq.seq + 1
                                    )
                                }
                            }
                        ) {
                            Text(
                                "+ Create \"${trigger.query.trim()}\"",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                color = docTheme.activePillContent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    matches.forEach { target ->
                        val title = target.title.ifBlank { "Untitled document" }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = docTheme.editorCanvas,
                            border = BorderStroke(1.dp, docTheme.hairlineBorder),
                            modifier = Modifier.clickable {
                                wikilinkTriggerState = null
                                wikilinkInsertReq = WikilinkInsertRequest(
                                    runKey = rk,
                                    globalStart = trigger.globalStart,
                                    globalEnd = trigger.globalEnd,
                                    targetDocId = target.id,
                                    targetTitle = title,
                                    seq = wikilinkInsertReq.seq + 1
                                )
                            }
                        ) {
                            Text(
                                title,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                                color = docTheme.linkColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    if (matches.isEmpty() && trigger.query.trim().isEmpty()) {
                        Text(
                            "Type a document title…",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.mutedTextColor
                        )
                    }
                }
            }

            // Contextual wikilink bar when cursor rests on an internal [[wikilink]].
            activeRunSelection?.wikilinkAtCursor?.let { (_, linkedId) ->
                if (activeColumnKey == null) {
                    val target = documentsById[linkedId]?.takeIf { !it.deleted }
                    HorizontalDivider(color = docTheme.hairlineBorder)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(docTheme.elevatedSurface.copy(alpha = 0.85f))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.Link, null, tint = docTheme.linkColor, modifier = Modifier.size(14.dp))
                        Text(
                            target?.title?.ifBlank { "Untitled document" } ?: "Missing / trashed document",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                            color = if (target != null) docTheme.linkColor else docTheme.mutedTextColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).clickable(enabled = target != null) { onOpenLinkedDoc(linkedId) }
                        )
                        if (target != null) {
                            Text(
                                "Open",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontWeight = FontWeight.SemiBold),
                                color = docTheme.linkColor,
                                modifier = Modifier.clickable { onOpenLinkedDoc(linkedId) }
                            )
                            Text(
                                "Split",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontWeight = FontWeight.SemiBold),
                                color = docTheme.mutedTextColor,
                                modifier = Modifier.clickable { onOpenLinkedDocInSplit(linkedId) }
                            )
                        }
                    }
                }
            }

            // Contextual link bar when cursor rests on a hyperlink.
            activeRunSelection?.linkAtCursor?.let { (_, url) ->
                if (activeColumnKey == null) {
                    HorizontalDivider(color = docTheme.hairlineBorder)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(docTheme.elevatedSurface.copy(alpha = 0.85f))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Link, null, tint = docTheme.linkColor, modifier = Modifier.size(14.dp))
                        Text(
                            url,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.editorFontFamily),
                            color = docTheme.linkColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).clickable { runCatching { uriHandler.openUri(url) } }
                        )
                        Text(
                            "Open",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily, fontWeight = FontWeight.SemiBold),
                            color = docTheme.linkColor,
                            modifier = Modifier.clickable { runCatching { uriHandler.openUri(url) } }
                        )
                        Text(
                            "Edit",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                            color = docTheme.mutedTextColor,
                            modifier = Modifier.clickable { openLinkEditor() }
                        )
                    }
                }
            }

            // Slim bottom keyboard-docked formatting toolbar.
            HorizontalDivider(color = docTheme.hairlineBorder)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .background(docTheme.railBackground)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box {
                    IconButton(onClick = { addMenu = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Add, "Insert block", tint = docTheme.linkColor, modifier = Modifier.size(19.dp))
                    }
                    DropdownMenu(addMenu, { addMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("---  Properties") },
                            onClick = { addMenu = false; openPropertiesCard() }
                        )
                        HorizontalDivider()
                        TextEditing.slashCommands.forEach { cmd ->
                            DropdownMenuItem(
                                text = { Text("/${cmd.key}  ${cmd.label}") },
                                onClick = { addMenu = false; insert(cmd.kind) }
                            )
                        }
                    }
                }
                IconButton(enabled = vm.canUndo, onClick = { vm.undo(false) }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Undo,
                        "Undo",
                        tint = if (vm.canUndo) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.35f),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(enabled = vm.canRedo, onClick = { vm.undo(true) }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Redo,
                        "Redo",
                        tint = if (vm.canRedo) docTheme.bodyTextColor else docTheme.mutedTextColor.copy(alpha = 0.35f),
                        modifier = Modifier.size(18.dp)
                    )
                }
                VerticalDivider(modifier = Modifier.height(18.dp).padding(horizontal = 3.dp), color = docTheme.hairlineBorder)
                IconButton(onClick = { indentCurrentSelection(false) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Filled.FormatIndentIncrease, "Indent", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { indentCurrentSelection(true) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Filled.FormatIndentDecrease, "Outdent", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                VerticalDivider(modifier = Modifier.height(18.dp).padding(horizontal = 3.dp), color = docTheme.hairlineBorder)
                ToolbarToggleButton("B", currentStyle.bold, FontWeight.Bold, FontStyle.Normal) {
                    dispatchFormat(RunFormatOp.BOLD)
                }
                ToolbarToggleButton("I", currentStyle.italic, FontWeight.Normal, FontStyle.Italic) {
                    dispatchFormat(RunFormatOp.ITALIC)
                }
                ToolbarToggleButton("U", currentStyle.underline, FontWeight.Normal, FontStyle.Normal, TextDecoration.Underline) {
                    dispatchFormat(RunFormatOp.UNDERLINE)
                }
                ToolbarToggleButton("S", currentStyle.strikethrough, FontWeight.Normal, FontStyle.Normal, TextDecoration.LineThrough) {
                    dispatchFormat(RunFormatOp.STRIKETHROUGH)
                }
                ToolbarToggleButton("</>", currentStyle.code, FontWeight.Medium, FontStyle.Normal, widthDp = 38) {
                    dispatchFormat(RunFormatOp.CODE)
                }
                IconButton(
                    onClick = {
                        val runSel = activeRunSelection
                        highlightSelectionSnapshot = when {
                            activeColumnKey != null && !activeColumnSelection.collapsed ->
                                Triple(true, activeColumnKey!!, activeColumnSelection.min..activeColumnSelection.max)
                            runSel != null && runSel.start != runSel.end ->
                                Triple(false, runSel.runKey, minOf(runSel.start, runSel.end)..maxOf(runSel.start, runSel.end))
                            else -> null
                        }
                        palette = "highlight"
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Default.BorderColor, "Highlight color", tint = docTheme.mutedTextColor, modifier = Modifier.size(17.dp))
                }
                IconButton(
                    onClick = {
                        val runSel = activeRunSelection
                        colorSelectionSnapshot = when {
                            activeColumnKey != null && !activeColumnSelection.collapsed ->
                                Triple(true, activeColumnKey!!, activeColumnSelection.min..activeColumnSelection.max)
                            runSel != null && runSel.start != runSel.end ->
                                Triple(false, runSel.runKey, minOf(runSel.start, runSel.end)..maxOf(runSel.start, runSel.end))
                            else -> null
                        }
                        palette = "text"
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Default.FormatColorText, "Text or heading color", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { palette = "block" }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.FormatColorFill, "Block background", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { openLinkEditor() }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Link, "Add or edit link", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = {
                        val currentAlign = doc.blocks.firstOrNull { it.id == focusedBlockId }?.alignment ?: "left"
                        val nextOp = when (currentAlign) {
                            "left" -> RunFormatOp.ALIGN_CENTER
                            "center" -> RunFormatOp.ALIGN_RIGHT
                            else -> RunFormatOp.ALIGN_LEFT
                        }
                        dispatchFormat(nextOp, forceColumn = false)
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    val align = doc.blocks.firstOrNull { it.id == focusedBlockId }?.alignment ?: "left"
                    Icon(
                        when (align) {
                            "center" -> Icons.Default.FormatAlignCenter
                            "right" -> Icons.AutoMirrored.Filled.FormatAlignRight
                            else -> Icons.AutoMirrored.Filled.FormatAlignLeft
                        },
                        "Cycle alignment",
                        tint = docTheme.mutedTextColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
                VerticalDivider(modifier = Modifier.height(18.dp).padding(horizontal = 3.dp), color = docTheme.hairlineBorder)
                IconButton(onClick = { insert(TextBlockKind.TODO) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.CheckBox, "To-do", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { insert(TextBlockKind.BULLET) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Bullet list", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { insert(TextBlockKind.QUOTE) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.FormatQuote, "Quote", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { insert(TextBlockKind.CODE) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Code, "Code block", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { insert(TextBlockKind.CALLOUT) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Info, "Callout", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { insert(TextBlockKind.IMAGE) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Image, "Image", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { insert(TextBlockKind.AUDIO) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Mic, "Audio", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { insert(TextBlockKind.PDF) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.PictureAsPdf, "PDF attachment", tint = docTheme.mutedTextColor, modifier = Modifier.size(18.dp))
                }
                VerticalDivider(modifier = Modifier.height(18.dp).padding(horizontal = 3.dp), color = docTheme.hairlineBorder)
                IconButton(
                    onClick = {
                        val targetId = focusedBlockId ?: return@IconButton
                        val targetBlock = doc.blocks.firstOrNull { it.id == targetId } ?: return@IconButton
                        requestRemoveBlock(targetBlock)
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Default.DeleteOutline, "Delete block", tint = docTheme.dangerColor, modifier = Modifier.size(18.dp))
                }
            }
        }
    }

    if (showLinkDialog && linkDialogSnapshot != null) {
        val snap = linkDialogSnapshot!!
        var urlInput by remember(snap) { mutableStateOf(snap.third) }
        AlertDialog(
            onDismissRequest = { showLinkDialog = false; linkDialogSnapshot = null },
            containerColor = docTheme.editorCanvas,
            title = { Text("Insert link", style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily)) },
            text = {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("URL (https://…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            dismissButton = {
                if (snap.third.isNotBlank()) {
                    TextButton(onClick = {
                        dispatchFormat(RunFormatOp.LINK, null, snap.second, snap.first, forceColumn = false)
                        showLinkDialog = false; linkDialogSnapshot = null
                    }) { Text("Remove", color = docTheme.dangerColor) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = urlInput.trim()
                    val normalized = when {
                        trimmed.isEmpty() -> null
                        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
                        else -> "https://$trimmed"
                    }
                    dispatchFormat(RunFormatOp.LINK, normalized, snap.second, snap.first, forceColumn = false)
                    showLinkDialog = false; linkDialogSnapshot = null
                }) { Text("Apply") }
            }
        )
    }

    openPdfReader?.let { (file, title) ->
        DocumentPdfReaderDialog(
            file = file,
            title = title,
            onDismiss = { openPdfReader = null }
        )
    }

    palette?.let { target ->
        val textSnap = if (target == "text") colorSelectionSnapshot else null
        val hlSnap = if (target == "highlight") highlightSelectionSnapshot else null
        val dialogTitle = when {
            target == "highlight" -> "Highlight color"
            target == "text" && textSnap != null -> "Selected text color"
            target == "text" -> "Text / heading color"
            target == "block" -> "Block background color"
            target == "cover" -> "Cover accent color"
            else -> "Page background color"
        }
        AlertDialog(
            onDismissRequest = { palette = null; colorSelectionSnapshot = null; highlightSelectionSnapshot = null },
            containerColor = docTheme.editorCanvas,
            title = {
                Text(dialogTitle, style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Choose Theme/None to clear the override, or pick a custom color.",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                        color = docTheme.mutedTextColor
                    )
                    val entries = documentColors.entries.toList()
                    entries.chunked(5).forEach { rowEntries ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            rowEntries.forEach { (name, color) ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable {
                                            when (target) {
                                                "cover" -> vm.change { it.copy(coverColor = name) }
                                                "page" -> vm.change { it.copy(background = name) }
                                                "highlight" -> {
                                                    if (hlSnap != null) {
                                                        dispatchFormat(RunFormatOp.HIGHLIGHT, name, hlSnap.third, hlSnap.second, forceColumn = hlSnap.first)
                                                    } else {
                                                        dispatchFormat(RunFormatOp.HIGHLIGHT, name)
                                                    }
                                                }
                                                "text" -> {
                                                    if (textSnap != null) {
                                                        dispatchFormat(RunFormatOp.COLOR, name, textSnap.third, textSnap.second, forceColumn = textSnap.first)
                                                    } else {
                                                        focusedBlockId?.let { id -> vm.update(id) { it.copy(textColor = name) } }
                                                    }
                                                }
                                                "block" -> focusedBlockId?.let { id -> vm.update(id) { it.copy(background = name) } }
                                            }
                                            colorSelectionSnapshot = null
                                            highlightSelectionSnapshot = null
                                            palette = null
                                        }
                                        .padding(vertical = 6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(if (name == "default") docTheme.elevatedSurface else color)
                                            .border(1.dp, docTheme.hairlineBorder, CircleShape)
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        if (name == "default") if (target == "highlight") "None" else "Theme" else name.replaceFirstChar { it.uppercase() },
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = docTheme.chromeFontFamily),
                                        color = docTheme.mutedTextColor,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { palette = null; colorSelectionSnapshot = null; highlightSelectionSnapshot = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingDeleteBlock?.let { target ->
        val label = when (target.kind) {
            TextBlockKind.COLUMNS_2, TextBlockKind.COLUMNS_3 -> "these columns"
            TextBlockKind.IMAGE -> "this image"
            TextBlockKind.AUDIO -> "this audio block"
            TextBlockKind.PDF -> "this PDF card"
            TextBlockKind.TOC -> "this table of contents"
            TextBlockKind.DIVIDER -> "this divider"
            else -> "this block"
        }
        AlertDialog(
            onDismissRequest = { pendingDeleteBlock = null },
            containerColor = docTheme.editorCanvas,
            title = {
                Text(
                    "Remove $label?",
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = docTheme.chromeFontFamily)
                )
            },
            text = {
                Text(
                    "You can restore it right away with Undo.",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = docTheme.chromeFontFamily),
                    color = docTheme.mutedTextColor
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteBlock = null
                    activeColumnKey = null
                    if (activeRunSelection?.let { it.focusedBlockId == target.id || target.id in it.selectedBlockIds } == true) {
                        activeRunSelection = null
                    }
                    vm.remove(target.id)
                }) {
                    Text("Remove", color = docTheme.dangerColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteBlock = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showHelp) {
        DocumentWritingGuideDialog(onDismiss = { showHelp = false })
    }

    (vm.error ?: saveError)?.let { message ->
        AlertDialog(
            onDismissRequest = { vm.error = null; vm.store.error.value = null },
            containerColor = docTheme.editorCanvas,
            title = { Text("Document") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { vm.error = null; vm.store.error.value = null }) { Text("OK") } }
        )
    }
}

@Composable
private fun CaptionField(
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
private fun ToolbarToggleButton(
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
private fun ColumnsBlockRow(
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
