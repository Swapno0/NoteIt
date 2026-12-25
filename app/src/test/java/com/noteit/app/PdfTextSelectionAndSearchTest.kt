package com.noteit.app

import android.graphics.RectF
import com.noteit.app.data.local.PageEntity
import com.noteit.app.model.PageContent
import com.noteit.app.model.ToolType
import com.noteit.app.pdf.MAX_SELECTION_CHARS
import com.noteit.app.pdf.PdfTextService
import com.noteit.app.pdf.computeHandleDragRange
import com.noteit.app.pdf.computeWordAnchorDragRange
import com.noteit.app.ui.editor.BatchBookmark
import com.noteit.app.ui.editor.computeSelectionMenuOffset
import com.noteit.app.ui.editor.highlight
import com.noteit.app.ui.editor.underline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTextSelectionAndSearchTest {

    private fun testPage() = PageEntity(
        id = "p1",
        notebookId = "nb1",
        pageIndex = 0,
        pdfFileName = "sample.pdf",
        pdfPageIndex = 0,
        widthPt = 600f,
        heightPt = 800f
    )

    @Test
    fun wordAnchorDragExtendsForwardBackwardAndKeepsAnchor() {
        assertEquals(10 until 20, computeWordAnchorDragRange(10, 20, 14, 100))
        assertEquals(10 until 36, computeWordAnchorDragRange(10, 20, 35, 100))
        assertEquals(3 until 20, computeWordAnchorDragRange(10, 20, 3, 100))
    }

    @Test
    fun wordAnchorDragCapsMaxSelectionChars() {
        val forward = computeWordAnchorDragRange(10, 20, 15000, 20000)
        assertEquals(10, forward.first)
        assertEquals(MAX_SELECTION_CHARS, forward.last + 1 - forward.first)

        val backward = computeWordAnchorDragRange(15000, 15010, 0, 20000)
        assertEquals(15010, backward.last + 1)
        assertEquals(MAX_SELECTION_CHARS, backward.last + 1 - backward.first)
    }

    @Test
    fun handleDragNormalAndCrossedAnchor() {
        // Start handle dragging with end fixed at 30
        assertEquals(12 until 30, computeHandleDragRange(30, isFixedEnd = true, charIndex = 12, charCount = 100))
        // Start handle crossed past fixed end 30 -> collapses across char 29 and extends forward to 45
        assertEquals(29 until 46, computeHandleDragRange(30, isFixedEnd = true, charIndex = 45, charCount = 100))

        // End handle dragging with start fixed at 15
        assertEquals(15 until 41, computeHandleDragRange(15, isFixedEnd = false, charIndex = 40, charCount = 100))
        // End handle crossed before fixed start 15 -> extends backward to 4 ending at 16
        assertEquals(4 until 16, computeHandleDragRange(15, isFixedEnd = false, charIndex = 4, charCount = 100))
    }

    @Test
    fun handleDragClampsBoundsAndMaxChars() {
        assertEquals(0 until 10, computeHandleDragRange(10, isFixedEnd = true, charIndex = -5, charCount = 50))
        assertEquals(10 until 50, computeHandleDragRange(10, isFixedEnd = false, charIndex = 999, charCount = 50))

        val hugeEnd = computeHandleDragRange(10, isFixedEnd = false, charIndex = 18000, charCount = 20000)
        assertEquals(MAX_SELECTION_CHARS, hugeEnd.last + 1 - hugeEnd.first)
        val hugeStart = computeHandleDragRange(18000, isFixedEnd = true, charIndex = 0, charCount = 20000)
        assertEquals(MAX_SELECTION_CHARS, hugeStart.last + 1 - hugeStart.first)
    }

    @Test
    fun highlightAndUnderlineCreateExpectedStrokesAndFilterDegenerateRects() {
        val valid1 = RectF().apply { left = 0.1f; top = 0.2f; right = 0.5f; bottom = 0.24f }
        val valid2 = RectF().apply { left = 0.1f; top = 0.26f; right = 0.35f; bottom = 0.30f }
        val empty = RectF().apply { left = 0.2f; top = 0.2f; right = 0.2f; bottom = 0.24f }
        val selection = PdfTextService.Selection(testPage(), 0, 20, "multi line", listOf(valid1, empty, valid2))

        val highlighted = selection.highlight(PageContent(), 0xFF4ADE80L)
        assertEquals(2, highlighted.strokes.size)
        highlighted.strokes.forEach { stroke ->
            assertEquals(ToolType.HIGHLIGHTER, stroke.toolType)
            assertEquals(0xFF4ADE80L, stroke.colorArgb)
            assertEquals(0.35f, stroke.opacity, 0.001f)
            assertTrue(stroke.strokeWidth > 1f)
        }

        val underlined = selection.underline(PageContent(), 0xFFDC2626L)
        assertEquals(2, underlined.strokes.size)
        underlined.strokes.forEach { stroke ->
            assertEquals(ToolType.BALLPOINT, stroke.toolType)
            assertEquals(0xFFDC2626L, stroke.colorArgb)
            assertTrue(stroke.strokeWidth in 1.5f..3.5f)
            assertEquals(stroke.points[0].y, stroke.points[1].y, 0.001f)
        }
    }

    @Test
    fun selectionMenuOffsetPlacesAboveFlipsBelowAndClampsEdges() {
        // Normal placement above anchor
        val (aboveX, aboveY) = computeSelectionMenuOffset(
            anchorLeft = 300f, anchorTop = 400f, anchorRight = 500f, anchorBottom = 430f,
            menuWidth = 240, menuHeight = 80,
            containerWidth = 800, containerHeight = 1000,
            gapPx = 12, bottomClearancePx = 40, edgePadPx = 8
        )
        assertEquals(280, aboveX)
        assertEquals(308, aboveY)

        // Near top edge -> flips below anchor clearing handles
        val (_, belowY) = computeSelectionMenuOffset(
            anchorLeft = 300f, anchorTop = 40f, anchorRight = 500f, anchorBottom = 70f,
            menuWidth = 240, menuHeight = 80,
            containerWidth = 800, containerHeight = 1000,
            gapPx = 12, bottomClearancePx = 40, edgePadPx = 8
        )
        assertEquals(110, belowY)

        // Clamped left and right inside container
        val (leftX, _) = computeSelectionMenuOffset(
            anchorLeft = 0f, anchorTop = 400f, anchorRight = 20f, anchorBottom = 430f,
            menuWidth = 240, menuHeight = 80,
            containerWidth = 800, containerHeight = 1000,
            gapPx = 12, bottomClearancePx = 40, edgePadPx = 8
        )
        assertEquals(8, leftX)

        val (rightX, _) = computeSelectionMenuOffset(
            anchorLeft = 780f, anchorTop = 400f, anchorRight = 800f, anchorBottom = 430f,
            menuWidth = 240, menuHeight = 80,
            containerWidth = 800, containerHeight = 1000,
            gapPx = 12, bottomClearancePx = 40, edgePadPx = 8
        )
        assertEquals(800 - 240 - 8, rightX)
    }

    @Test
    fun batchBookmarkStackTracksBackwardNavigationWithoutStoringMatches() {
        val bookmarks = ArrayDeque<BatchBookmark>()
        bookmarks.addLast(BatchBookmark(PdfTextService.Cursor(0, 0), globalStartIndex = 0))
        bookmarks.addLast(BatchBookmark(PdfTextService.Cursor(40, 0), globalStartIndex = 50))
        assertEquals(2, bookmarks.size)
        val back = bookmarks.removeLast()
        assertEquals(40, back.cursor.page)
        assertEquals(50, back.globalStartIndex)
        val origin = bookmarks.removeLast()
        assertEquals(0, origin.cursor.page)
        assertEquals(0, origin.globalStartIndex)
        assertTrue(bookmarks.isEmpty())
    }
}
