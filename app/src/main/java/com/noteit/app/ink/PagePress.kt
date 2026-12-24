package com.noteit.app.ink

import com.noteit.app.model.PageContent
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.model.CanvasImage
import java.util.UUID

/** Page coordinates are used for edits, view coordinates only for the popup anchor. */
data class PagePress(
    val pageId: String,
    val x: Float,
    val y: Float,
    val viewX: Float,
    val viewY: Float,
    val tolerance: Float
) {
    fun selection(content: PageContent, current: SelectionSet): SelectionSet {
        if (LassoGeometry.computeSelectionBounds(content, current)?.contains(x, y) == true) return current
        LassoGeometry.hitTestText(content.textBoxes, x, y)?.let { return SelectionSet(textBoxIds = setOf(it.id)) }
        content.strokes.lastOrNull { LassoGeometry.hitTestStroke(it, x, y, tolerance) }?.let {
            return SelectionSet(strokeIds = setOf(it.id))
        }
        content.shapes.lastOrNull { LassoGeometry.hitTestShape(it, x, y, tolerance) }?.let {
            return SelectionSet(shapeIds = setOf(it.id))
        }
        LassoGeometry.hitTestImage(content.images, x, y)?.let { return SelectionSet(imageIds = setOf(it.id)) }
        return SelectionSet()
    }
}

internal fun PagePress.paste(
    content: PageContent, item: AppClipboardItem, width: Float, height: Float
): Pair<PageContent, SelectionSet> {
    return when (item) {
        is AppClipboardItem.Selection -> {
            val bounds = LassoGeometry.computeSelectionBounds(item.content) ?: return content to SelectionSet()
            val left = (x - bounds.width / 2).coerceIn(0f, (width - bounds.width).coerceAtLeast(0f))
            val top = (y - bounds.height / 2).coerceIn(0f, (height - bounds.height).coerceAtLeast(0f))
            LassoGeometry.pasteClipboard(content, item.content, left - bounds.left, top - bounds.top)
        }
        is AppClipboardItem.CapturedImage -> {
            val bounds = LassoGeometry.fitCapturedImageBounds(item.widthPt, item.heightPt, width, height, x / width, y / height)
            val image = CanvasImage(UUID.randomUUID().toString(), item.fileName,
                bounds.left, bounds.top, bounds.width, bounds.height)
            content.copy(images = content.images + image) to SelectionSet(imageIds = setOf(image.id))
        }
    }
}
