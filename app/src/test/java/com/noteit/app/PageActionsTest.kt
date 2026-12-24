package com.noteit.app

import com.noteit.app.data.repository.ImageImport
import com.noteit.app.ink.PagePress
import com.noteit.app.ink.SelectionSet
import com.noteit.app.ink.paste
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.PageContent
import com.noteit.app.ui.editor.PageClipboardFormats
import org.junit.Assert.*
import org.junit.Test

class PageActionsTest {
    private val press = PagePress("page", 120f, 150f, 410f, 500f, 5f)
    private val photo = CanvasImage("img", "file.jpg", 50f, 100f, 200f, 120f)
    private val label = CanvasTextBox("text", 80f, 130f, 100f, "Note")

    @Test fun hitTestPrioritizesSelectionThenTopmostContent() {
        val content = PageContent(images = listOf(photo), textBoxes = listOf(label))
        val group = SelectionSet(textBoxIds = setOf(label.id), imageIds = setOf(photo.id))
        assertEquals(group, press.selection(content, group))
        assertEquals(setOf(label.id), press.selection(content, SelectionSet()).textBoxIds)
        assertEquals(setOf(photo.id), press.copy(x = 230f).selection(content, SelectionSet()).imageIds)
        assertTrue(press.copy(y = 600f).selection(content, group).isEmpty)
    }

    @Test fun pasteUsesPageCoordinatesClampsToEdgesAndAssignsNewIds() {
        val clip = AppClipboardItem.Selection(PageContent(images = listOf(photo)))
        val (updated, selected) = press.copy(x = 498f).paste(PageContent(), clip, 500f, 800f)
        val placed = updated.images.single()
        assertNotEquals(photo.id, placed.id)
        assertEquals(setOf(placed.id), selected.imageIds)
        assertTrue(placed.x + placed.width <= 500f)
        assertEquals(press.y, placed.y + placed.height / 2, 0.01f)
    }

    @Test fun capturedImageKeepsItsAspectRatioAndFitsOnPage() {
        val clip = AppClipboardItem.CapturedImage("image.png", 4800f, 2400f)
        val image = press.paste(PageContent(), clip, 600f, 800f).first.images.single()
        assertEquals(2f, image.width / image.height, 0.001f)
        assertTrue(image.x >= 0 && image.y >= 0 && image.x + image.width <= 600 && image.y + image.height <= 800)
    }

    @Test fun clipboardImageAndGenericUriEnableImagePasteWithoutText() {
        for (type in listOf("image/png", "image/jpeg", "image/webp", "image/*", "text/uri-list", "application/octet-stream")) {
            assertEquals(PageClipboardFormats(image = true), PageClipboardFormats.from(listOf(type)))
        }
    }

    @Test fun mixedClipboardKeepsBothChoicesAndPlainTextStaysText() {
        assertEquals(PageClipboardFormats(image = true, text = true),
            PageClipboardFormats.from(listOf("text/plain", "text/uri-list", "image/png")))
        assertEquals(PageClipboardFormats(text = true), PageClipboardFormats.from(listOf("text/plain", "text/html")))
        assertEquals(PageClipboardFormats(), PageClipboardFormats.from(emptyList()))
    }

    @Test fun largeImagesAreSampledBeforePixelAllocation() {
        assertEquals(1, ImageImport.sampleSize(1280, 2048))
        assertEquals(2, ImageImport.sampleSize(2049, 1500))
        assertEquals(4, ImageImport.sampleSize(6000, 8000))
        assertThrows(IllegalArgumentException::class.java) { ImageImport.sampleSize(-1, 0) }
    }
}
