package com.noteit.app

import com.noteit.app.ink.LassoGeometry
import com.noteit.app.ink.SelectionSet
import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LassoGeometryTest {

    @Test
    fun pointInPolygonRayCastingWorks() {
        val square = listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)
        assertTrue(LassoGeometry.isPointInPolygon(50f, 50f, square))
        assertFalse(LassoGeometry.isPointInPolygon(150f, 50f, square))
    }

    @Test
    fun findSelectedIdsSelectsOnlyEnclosedElements() {
        val insideStroke = InkStroke(
            id = "s-in",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = listOf(StrokePoint(20f, 20f), StrokePoint(40f, 40f))
        )
        val outsideStroke = InkStroke(
            id = "s-out",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = listOf(StrokePoint(300f, 300f), StrokePoint(350f, 350f))
        )
        val content = PageContent(strokes = listOf(insideStroke, outsideStroke))
        val lasso = listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)

        val sel = LassoGeometry.findSelectedIds(content, lasso)
        assertEquals(setOf("s-in"), sel.strokeIds)
    }

    @Test
    fun partialEraserSplitsStrokeIntoTwoSubStrokes() {
        val line = InkStroke(
            id = "line-1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = (0..10).map { i -> StrokePoint(i * 20f, 100f, 0.5f, i * 10L) }
        )
        // Erase the middle around x = 100, y = 100
        val parts = LassoGeometry.eraseStrokePartially(line, 100f, 100f, radius = 25f)
        assertEquals(2, parts.size)
        assertTrue(parts[0].points.last().x < 100f)
        assertTrue(parts[1].points.first().x > 100f)
    }

    @Test
    fun transformSelectionMovesAndRecolors() {
        val stroke = InkStroke(
            id = "s1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 4f,
            points = listOf(StrokePoint(10f, 20f), StrokePoint(30f, 40f))
        )
        val content = PageContent(strokes = listOf(stroke))
        val sel = LassoGeometry.findSelectedIds(content, listOf(0f to 0f, 50f to 0f, 50f to 50f, 0f to 50f))

        val moved = LassoGeometry.transformSelection(
            content = content,
            selection = sel,
            dx = 100f,
            dy = 50f,
            recolorArgb = 0xFFDC2626
        )
        val updated = moved.strokes.first()
        assertEquals(110f, updated.points[0].x, 0.01f)
        assertEquals(70f, updated.points[0].y, 0.01f)
        assertEquals(0xFFDC2626L, updated.colorArgb)
    }

    @Test
    fun fitCapturedImageBoundsPreservesAspectAndClampsToPage() {
        val pageW = 1200f
        val pageH = 1600f

        // Oversized landscape capture scales down preserving 2:1 aspect ratio and stays <= 75% width
        val big = LassoGeometry.fitCapturedImageBounds(
            srcWidthPt = 2000f,
            srcHeightPt = 1000f,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            centerNormX = 0.5f,
            centerNormY = 0.5f
        )
        assertEquals(pageW * 0.75f, big.width, 0.5f)
        assertEquals(big.width / 2f, big.height, 0.5f)
        assertTrue(big.left >= 24f && big.right <= pageW - 24f)

        // Tiny capture upscales gently while keeping aspect ratio
        val tiny = LassoGeometry.fitCapturedImageBounds(
            srcWidthPt = 40f,
            srcHeightPt = 80f,
            pageWidthPt = pageW,
            pageHeightPt = pageH
        )
        assertTrue(tiny.width >= 120f && tiny.height >= 120f)
        assertEquals(0.5f, tiny.width / tiny.height, 0.02f)

        // Drop near edge clamps cleanly inside page margins
        val edge = LassoGeometry.fitCapturedImageBounds(
            srcWidthPt = 400f,
            srcHeightPt = 300f,
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            centerNormX = 0.99f,
            centerNormY = 0.01f
        )
        assertEquals(pageW - 400f - 24f, edge.left, 0.5f)
        assertEquals(24f, edge.top, 0.5f)
    }

    @Test
    fun hitTestAndResizeImagePreserveAspectAndClamp() {
        val img = CanvasImage(
            id = "img-1",
            fileName = "test.png",
            x = 200f,
            y = 300f,
            width = 400f,
            height = 200f
        )
        assertEquals("img-1", LassoGeometry.hitTestImage(listOf(img), 350f, 400f)?.id)
        assertEquals(null, LassoGeometry.hitTestImage(listOf(img), 50f, 50f))

        // Resize from bottom-right corner (corner = 3) doubling width
        val br = LassoGeometry.resizeImageFromCorner(img, corner = 3, pointerX = 1000f, pointerY = 700f, pageWidth = 1200f, pageHeight = 1600f)
        assertEquals(200f, br.x, 0.5f)
        assertEquals(300f, br.y, 0.5f)
        assertEquals(800f, br.width, 1f)
        assertEquals(400f, br.height, 1f)

        // Resize from top-left corner (corner = 0) keeping bottom-right anchor (600, 500)
        val tl = LassoGeometry.resizeImageFromCorner(img, corner = 0, pointerX = 0f, pointerY = 200f, pageWidth = 1200f, pageHeight = 1600f)
        assertEquals(600f, tl.x + tl.width, 1f)
        assertEquals(500f, tl.y + tl.height, 1f)
        assertEquals(2f, tl.width / tl.height, 0.02f)

        // Shrink clamps to minSide without collapsing
        val tiny = LassoGeometry.resizeImageFromCorner(img, corner = 3, pointerX = 205f, pointerY = 305f, pageWidth = 1200f, pageHeight = 1600f)
        assertTrue(tiny.width >= 48f && tiny.height >= 48f)
    }

    @Test
    fun findSelectedIdsSelectsLargeImageByCorner() {
        val largeImg = CanvasImage(
            id = "img-large",
            fileName = "big.png",
            x = 100f,
            y = 100f,
            width = 600f,
            height = 400f
        )
        val content = PageContent(images = listOf(largeImg))
        // Lasso only wraps the top-left corner (100, 100), not center (400, 300)
        val cornerLasso = listOf(60f to 60f, 160f to 60f, 160f to 160f, 60f to 160f)
        val sel = LassoGeometry.findSelectedIds(content, cornerLasso)
        assertEquals(setOf("img-large"), sel.imageIds)
    }

    @Test
    fun crossPageExtractDeleteAndPasteMovesAllElementTypes() {
        val stroke = InkStroke(
            id = "st-1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF000000,
            strokeWidth = 3f,
            points = listOf(StrokePoint(10f, 20f), StrokePoint(30f, 40f))
        )
        val shape = CanvasShape(
            id = "sh-1",
            shapeType = ShapeType.RECTANGLE,
            startX = 10f,
            startY = 20f,
            endX = 80f,
            endY = 90f,
            strokeColorArgb = 0xFF000000,
            strokeWidth = 2f
        )
        val text = CanvasTextBox(id = "tx-1", text = "Hello", x = 25f, y = 35f, width = 120f)
        val image = CanvasImage(id = "im-1", fileName = "pic.png", x = 40f, y = 50f, width = 100f, height = 80f)
        val block = CanvasBlock(
            id = "bl-1",
            blockType = BlockType.CALLOUT,
            title = "Note",
            body = "Body",
            x = 55f,
            y = 65f,
            width = 260f,
            height = 120f
        )
        val source = PageContent(
            strokes = listOf(stroke),
            shapes = listOf(shape),
            textBoxes = listOf(text),
            images = listOf(image),
            blocks = listOf(block)
        )
        val sel = SelectionSet(
            strokeIds = setOf("st-1"),
            shapeIds = setOf("sh-1"),
            textBoxIds = setOf("tx-1"),
            imageIds = setOf("im-1"),
            blockIds = setOf("bl-1")
        )

        val extracted = LassoGeometry.extractClipboard(source, sel)
        val afterDelete = LassoGeometry.deleteSelection(source, sel)
        assertTrue(afterDelete.isEmpty)

        val (target, newSel) = LassoGeometry.pasteClipboard(PageContent(), extracted, offsetX = 100f, offsetY = 200f)
        assertEquals(1, target.strokes.size)
        assertEquals(1, target.shapes.size)
        assertEquals(1, target.textBoxes.size)
        assertEquals(1, target.images.size)
        assertEquals(1, target.blocks.size)
        assertEquals(5, newSel.totalCount)
        assertEquals(110f, target.strokes.first().points.first().x, 0.01f)
        assertEquals(220f, target.strokes.first().points.first().y, 0.01f)
        assertEquals(110f, target.shapes.first().startX, 0.01f)
        assertEquals(220f, target.shapes.first().startY, 0.01f)
        assertEquals(125f, target.textBoxes.first().x, 0.01f)
        assertEquals(235f, target.textBoxes.first().y, 0.01f)
        assertEquals(140f, target.images.first().x, 0.01f)
        assertEquals(250f, target.images.first().y, 0.01f)
        assertEquals(155f, target.blocks.first().x, 0.01f)
        assertEquals(265f, target.blocks.first().y, 0.01f)
    }
}
