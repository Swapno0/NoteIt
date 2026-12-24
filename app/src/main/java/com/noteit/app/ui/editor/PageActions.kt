package com.noteit.app.ui.editor

import android.content.ClipboardManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.noteit.app.AppContainer
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.repository.ImportedImage
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.PagePress
import com.noteit.app.ink.paste
import com.noteit.app.ink.SelectionSet
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.PageContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

internal class PageImageActions(
    val pick: (PagePress?) -> Unit,
    val paste: (PagePress, List<Uri>) -> Unit
)

/** Use the editor scope so dismissing the popup does not cancel an image import. */
@Composable
internal fun rememberPageImageActions(
    repo: NoteRepository,
    page: PageEntity?,
    ready: Boolean,
    onInsert: (CanvasImage) -> Unit
): PageImageActions {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val currentPage by rememberUpdatedState(page)
    val canInsert by rememberUpdatedState(ready)
    val insert by rememberUpdatedState(onInsert)
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var x by rememberSaveable { mutableFloatStateOf(0f) }
    var y by rememberSaveable { mutableFloatStateOf(0f) }
    fun notify(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun importAt(id: String, cx: Float, cy: Float, failure: String, load: suspend () -> ImportedImage?) {
        scope.launch {
            val result = load()
            val destination = currentPage
            if (result == null) {
                notify(failure)
            } else if (destination?.id != id || !canInsert) {
                withContext(Dispatchers.IO) { repo.imageFile(result.fileName).delete() }
                notify("The original page is unavailable. Open it and insert the image again.")
            } else {
                val bounds = LassoGeometry.fitCapturedImageBounds(
                    result.width.toFloat(), result.height.toFloat(), destination.widthPt, destination.heightPt, cx, cy
                )
                insert(CanvasImage(UUID.randomUUID().toString(), result.fileName,
                    bounds.left, bounds.top, bounds.width, bounds.height))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val id = target
        target = null
        if (uri != null && id != null) {
            importAt(id, x, y, "Couldn’t open this image. Try a different file.") {
                repo.importImageFromUri(uri)
            }
        }
    }
    return PageImageActions(
        pick = { press ->
            if (page != null && ready && (press == null || press.pageId == page.id)) {
                target = page.id
                x = press?.let { it.x / page.widthPt } ?: 0.5f
                y = press?.let { it.y / page.heightPt } ?: 0.42f
                picker.launch("image/*")
            } else notify("Wait for the page to load before inserting an image.")
        },
        paste = { press, uris ->
            if (page != null && ready && press.pageId == page.id) {
                importAt(page.id, press.x / page.widthPt, press.y / page.heightPt,
                    "Couldn’t read the clipboard image. Copy it again or use Insert image.") {
                    repo.importClipboardImage(uris)
                }
            } else notify("Wait for the page to load before pasting.")
        }
    )
}

private class PressPosition(val press: PagePress, val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
    ): IntOffset {
        val x = anchorBounds.left + press.viewX.roundToInt()
        val y = anchorBounds.top + press.viewY.roundToInt()
        val above = y - gap - popupContentSize.height
        return IntOffset(
            (x - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            (if (above >= 0) above else y + gap).coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
        )
    }
}

@Composable
internal fun PageContextMenu(
    container: AppContainer,
    press: PagePress,
    page: PageEntity,
    content: PageContent,
    selection: SelectionSet,
    onDismiss: () -> Unit,
    onText: (Float, Float, CanvasTextBox?) -> Unit,
    images: PageImageActions,
    onChange: (PageContent, SelectionSet) -> Unit
) {
    if (press.pageId != page.id) return
    val target = remember(press, selection) { press.selection(content, selection) }
    val clip by container.clipboard.collectAsState()
    val system = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val formats = remember(press) { system?.pageFormats() ?: PageClipboardFormats() }
    val editing = if (target.totalCount == 1) content.textBoxes.firstOrNull { it.id in target.textBoxIds } else null
    fun copy() {
        container.clipboard.value = AppClipboardItem.Selection(LassoGeometry.extractClipboard(content, target))
    }
    fun delete() = onChange(LassoGeometry.deleteSelection(content, target), SelectionSet())
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    Popup(
        popupPositionProvider = remember(press, gap) { PressPosition(press, gap) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        Surface(shape = MaterialTheme.shapes.large, shadowElevation = 8.dp, tonalElevation = 4.dp) {
            Column(Modifier.width(192.dp).heightIn(max = 336.dp).verticalScroll(rememberScrollState())) {
                @Composable
                fun Action(label: String, icon: ImageVector, enabled: Boolean = true, run: () -> Unit) {
                    DropdownMenuItem(
                        text = { Text(label) },
                        leadingIcon = { Icon(icon, contentDescription = null) },
                        enabled = enabled, onClick = { onDismiss(); run() }
                    )
                }
                if (target.isEmpty) {
                    Action("Text box", Icons.Default.TextFields) { onText(press.x, press.y, null) }
                    Action("Insert image", Icons.Default.Image) { images.pick(press) }
                } else {
                    if (editing != null) Action("Edit text", Icons.Default.Edit) { onText(editing.x, editing.y, editing) }
                    Action("Cut", Icons.Default.ContentCut) { copy(); delete() }
                    Action("Copy", Icons.Default.ContentCopy) { copy() }
                    Action("Duplicate", Icons.Default.Add) {
                        val (updated, selected) = LassoGeometry.duplicateSelection(content, target)
                        onChange(updated, selected)
                    }
                }
                if (formats.image) {
                    Action("Paste image", Icons.Default.ContentPaste) {
                        images.paste(press, system?.imageUris().orEmpty())
                    }
                }
                if (clip != null || (!formats.image && !formats.text)) {
                    val label = if (formats.image) "Paste from NoteIt" else "Paste"
                    Action(label, Icons.Default.ContentPaste, clip != null) {
                        val item = clip ?: return@Action
                        val (updated, selected) = press.paste(content, item, page.widthPt, page.heightPt)
                        onChange(updated, selected)
                    }
                }
                if (formats.text) Action("Paste text", Icons.Default.TextSnippet) {
                    val value = system?.plainText()
                    if (!value.isNullOrBlank()) {
                        val box = page.newTextBox(press.x, press.y, value)
                        onChange(content.copy(textBoxes = content.textBoxes + box), SelectionSet(textBoxIds = setOf(box.id)))
                    }
                }
                if (!target.isEmpty) Action("Delete", Icons.Default.Delete) { delete() }
            }
        }
    }
}


internal fun PageEntity.newTextBox(x: Float, y: Float, text: String): CanvasTextBox {
    val width = minOf(460f, (widthPt - 24f).coerceAtLeast(1f))
    return CanvasTextBox(
        id = UUID.randomUUID().toString(),
        x = x.coerceIn(0f, (widthPt - width).coerceAtLeast(0f)),
        y = y.coerceIn(0f, (heightPt - 60f).coerceAtLeast(0f)),
        width = width, text = text
    )
}
