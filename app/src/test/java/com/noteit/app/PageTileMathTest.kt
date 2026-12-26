package com.noteit.app

import com.noteit.app.ink.PageTileMath
import com.noteit.app.ink.TileCoord
import com.noteit.app.ink.TileInvalidationPlanner
import com.noteit.app.ink.TileRect
import com.noteit.app.ink.TileUpdatePlan
import com.noteit.app.model.BlockType
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.InkStroke
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTileMathTest {

    private fun makeStroke(
        id: String,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        tool: ToolType = ToolType.FOUNTAIN,
        width: Float = 4f
    ): InkStroke = InkStroke(
        id = id,
        toolType = tool,
        colorArgb = 0xFF000000,
        strokeWidth = width,
        points = listOf(
            StrokePoint(x0, y0, 0.5f, 100L),
            StrokePoint(x1, y1, 0.5f, 120L)
        )
    )

    @Test
    fun tilePolicyUsesTilesOnlyForStaticPdfBackgrounds() {
        assertFalse(PageTileMath.shouldUseTiles(strokeCount = 0, hasPdf = false))
        assertFalse(PageTileMath.shouldUseTiles(strokeCount = 399, hasPdf = false))
        assertFalse(PageTileMath.shouldUseTiles(strokeCount = 400, hasPdf = false))
        assertFalse(PageTileMath.shouldUseTiles(strokeCount = 900, hasPdf = false))
        assertFalse(PageTileMath.shouldUseTiles(strokeCount = 2000, hasPdf = false))
        assertTrue(PageTileMath.shouldUseTiles(strokeCount = 0, hasPdf = true))
        assertTrue(PageTileMath.shouldUseTiles(strokeCount = 400, hasPdf = true))
        assertTrue(PageTileMath.shouldUseTiles(strokeCount = 900, hasPdf = true))
    }

    @Test
    fun zoomBucketsMapCleanlyToDiscreteLevels() {
        assertEquals(1, PageTileMath.selectZoomBucket(0.8f))
        assertEquals(1, PageTileMath.selectZoomBucket(1.0f))
        assertEquals(1, PageTileMath.selectZoomBucket(1.35f))
        assertEquals(2, PageTileMath.selectZoomBucket(1.36f))
        assertEquals(2, PageTileMath.selectZoomBucket(2.0f))
        assertEquals(2, PageTileMath.selectZoomBucket(2.70f))
        assertEquals(4, PageTileMath.selectZoomBucket(2.71f))
        assertEquals(4, PageTileMath.selectZoomBucket(4.0f))
        assertEquals(4, PageTileMath.selectZoomBucket(5.0f))
    }

    @Test
    fun gridDimensionsAndEdgeBoundsClampToPageSize() {
        assertEquals(3 to 4, PageTileMath.gridDimensions(1200f, 1697f, zoomBucket = 1))
        assertEquals(5 to 7, PageTileMath.gridDimensions(1200f, 1697f, zoomBucket = 2))
        assertEquals(10 to 14, PageTileMath.gridDimensions(1200f, 1697f, zoomBucket = 4))

        val edgeTile = PageTileMath.tileBounds(col = 2, row = 3, zoomBucket = 1, pageWidthPt = 1200f, pageHeightPt = 1697f)
        assertEquals(1024f, edgeTile.left, 0.001f)
        assertEquals(1200f, edgeTile.right, 0.001f)
        assertEquals(1536f, edgeTile.top, 0.001f)
        assertEquals(1697f, edgeTile.bottom, 0.001f)
        assertEquals(176, edgeTile.pxWidth)
        assertEquals(161, edgeTile.pxHeight)
    }

    @Test
    fun visibleTilesAreOrderedFromViewportCenterOutward() {
        val visible = PageTileMath.visibleTiles(
            visLeftPt = 0f, visTopPt = 0f, visRightPt = 1200f, visBottomPt = 1697f,
            pageWidthPt = 1200f, pageHeightPt = 1697f, zoomBucket = 1
        )
        assertEquals(12, visible.size)
        // Center of (1200, 1697) is (600, 848.5), which sits inside tile (1, 1) -> center (768, 768)
        assertEquals(TileCoord(1, 1), visible.first())
    }

    @Test
    fun strokeNearBoundaryWithWidthPaddingMarksBothAdjacentTiles() {
        val nearSeam = makeStroke("s-seam", x0 = 508f, y0 = 100f, x1 = 509f, y1 = 120f, width = 8f)
        val bounds = PageTileMath.strokeBounds(nearSeam)!!
        val tiles = PageTileMath.tilesIntersecting(bounds, 1200f, 1697f, zoomBucket = 1)
        assertEquals(setOf(TileCoord(0, 0), TileCoord(1, 0)), tiles)
    }

    @Test
    fun screenPixelSnappingLeavesZeroGapAndZeroOverlapAtFractionalZoom() {
        val scales = listOf(1.0f, 1.37f, 2.13f, 3.33f)
        for (scale in scales) {
            val bucket = PageTileMath.selectZoomBucket(scale)
            val (cols, rows) = PageTileMath.gridDimensions(1200f, 1697f, bucket)
            for (r in 0 until rows) {
                for (c in 0 until cols - 1) {
                    val leftTile = PageTileMath.snapTileScreenRect(c, r, cols, rows, bucket, 1200f, 1697f, 17.4f, -31.8f, scale)
                    val rightTile = PageTileMath.snapTileScreenRect(c + 1, r, cols, rows, bucket, 1200f, 1697f, 17.4f, -31.8f, scale)
                    assertEquals("Horizontal seam mismatch at scale=$scale", leftTile.right, rightTile.left)
                }
            }
            for (c in 0 until cols) {
                for (r in 0 until rows - 1) {
                    val topTile = PageTileMath.snapTileScreenRect(c, r, cols, rows, bucket, 1200f, 1697f, 17.4f, -31.8f, scale)
                    val bottomTile = PageTileMath.snapTileScreenRect(c, r + 1, cols, rows, bucket, 1200f, 1697f, 17.4f, -31.8f, scale)
                    assertEquals("Vertical seam mismatch at scale=$scale", topTile.bottom, bottomTile.top)
                }
            }
        }
    }

    @Test
    fun invalidationPlannerDistinguishesNoOpFastStampHighlighterEraseAndClear() {
        val s1 = makeStroke("s1", 20f, 20f, 80f, 80f)
        val s2 = makeStroke("s2", 700f, 700f, 750f, 750f)
        val baseStrokes = listOf(s1, s2)
        val shapes = listOf<CanvasShape>()
        val images = listOf<CanvasImage>()

        val blocks = listOf<CanvasBlock>()

        // No-op (e.g. only text boxes edited)
        assertEquals(
            TileUpdatePlan.NoOp,
            TileInvalidationPlanner.planUpdate(baseStrokes, baseStrokes, shapes, shapes, images, images, blocks, blocks, 1200f, 1697f, 1)
        )

        // Append 1 regular ink stroke -> FastStamp touching only tile (0, 0)
        val addedPen = makeStroke("s3", 100f, 100f, 140f, 140f, tool = ToolType.FOUNTAIN)
        val afterPen = baseStrokes + addedPen
        val penPlan = TileInvalidationPlanner.planUpdate(baseStrokes, afterPen, shapes, shapes, images, images, blocks, blocks, 1200f, 1697f, 1)
        assertTrue(penPlan is TileUpdatePlan.FastStamp)
        assertEquals(setOf(TileCoord(0, 0)), (penPlan as TileUpdatePlan.FastStamp).affectedTiles)
        assertEquals(listOf(addedPen), penPlan.addedStrokes)

        // Append 1 highlighter stroke -> RedrawTiles (NOT FastStamp, preserves z-order beneath ink)
        val addedHl = makeStroke("hl1", 100f, 100f, 140f, 140f, tool = ToolType.HIGHLIGHTER, width = 24f)
        val afterHl = baseStrokes + addedHl
        val hlPlan = TileInvalidationPlanner.planUpdate(baseStrokes, afterHl, shapes, shapes, images, images, blocks, blocks, 1200f, 1697f, 1)
        assertTrue(hlPlan is TileUpdatePlan.RedrawTiles)
        assertEquals(setOf(TileCoord(0, 0)), (hlPlan as TileUpdatePlan.RedrawTiles).dirtyTiles)

        // Erase 1 stroke -> RedrawTiles touching only the erased stroke's tile (1, 1)
        val afterErase = listOf(s1)
        val erasePlan = TileInvalidationPlanner.planUpdate(baseStrokes, afterErase, shapes, shapes, images, images, blocks, blocks, 1200f, 1697f, 1)
        assertTrue(erasePlan is TileUpdatePlan.RedrawTiles)
        assertEquals(setOf(TileCoord(1, 1)), (erasePlan as TileUpdatePlan.RedrawTiles).dirtyTiles)

        // Clear page -> InvalidateAll
        assertEquals(
            TileUpdatePlan.InvalidateAll,
            TileInvalidationPlanner.planUpdate(baseStrokes, emptyList(), shapes, emptyList(), images, emptyList(), blocks, emptyList(), 1200f, 1697f, 1)
        )
    }

    @Test
    fun tileRectIntersectionAndShapeBoundsWork() {
        val shape = CanvasShape(
            id = "sh1", shapeType = ShapeType.RECTANGLE,
            startX = 100f, startY = 100f, endX = 200f, endY = 200f,
            strokeColorArgb = 0xFF000000, strokeWidth = 4f
        )
        val bounds = PageTileMath.shapeBounds(shape)
        assertTrue(bounds.intersects(TileRect(0f, 0f, 150f, 150f)))
        assertFalse(bounds.intersects(TileRect(600f, 600f, 700f, 700f)))
    }

    @Test
    fun blockBoundsUsesEffectiveHeightAndInvalidationTracksBlockEditsAndMoves() {
        val collapsedToggle = CanvasBlock(
            id = "b1",
            blockType = BlockType.TOGGLE,
            x = 60f,
            y = 60f,
            width = 300f,
            height = 420f,
            title = "Toggle",
            body = "Long hidden body",
            isExpanded = false
        )
        val expandedToggle = collapsedToggle.copy(isExpanded = true)
        val collapsedBounds = PageTileMath.blockBounds(collapsedToggle)
        val expandedBounds = PageTileMath.blockBounds(expandedToggle)
        assertTrue(expandedBounds.bottom > collapsedBounds.bottom)

        val baseStrokes = listOf(makeStroke("s1", 20f, 20f, 80f, 80f))
        val shapes = listOf<CanvasShape>()
        val images = listOf<CanvasImage>()
        val baseBlocks = listOf(collapsedToggle)

        // Same block reference -> NoOp
        assertEquals(
            TileUpdatePlan.NoOp,
            TileInvalidationPlanner.planUpdate(
                baseStrokes, baseStrokes, shapes, shapes, images, images, baseBlocks, baseBlocks, 1200f, 1697f, 1
            )
        )

        // Appending a regular pen stroke while a Notion block exists -> FastStamp (blocks stay in Layer 0)
        val addedPen = makeStroke("s2", 100f, 100f, 140f, 140f, tool = ToolType.FOUNTAIN)
        val penPlan = TileInvalidationPlanner.planUpdate(
            baseStrokes, baseStrokes + addedPen, shapes, shapes, images, images, baseBlocks, baseBlocks, 1200f, 1697f, 1
        )
        assertTrue(penPlan is TileUpdatePlan.FastStamp)
        assertEquals(setOf(TileCoord(0, 0)), (penPlan as TileUpdatePlan.FastStamp).affectedTiles)

        // Moving block to a far tile -> RedrawTiles includes both old and new tiles only
        val movedBlock = collapsedToggle.copy(x = 700f, y = 700f)
        val movePlan = TileInvalidationPlanner.planUpdate(
            baseStrokes, baseStrokes, shapes, shapes, images, images, baseBlocks, listOf(movedBlock), 1200f, 1697f, 1
        )
        assertTrue(movePlan is TileUpdatePlan.RedrawTiles)
        val dirty = (movePlan as TileUpdatePlan.RedrawTiles).dirtyTiles
        assertTrue(TileCoord(0, 0) in dirty)
        assertTrue(TileCoord(1, 1) in dirty)
        assertEquals(2, dirty.size)

        // Toggling expansion -> RedrawTiles touching only the block's tiles
        val togglePlan = TileInvalidationPlanner.planUpdate(
            baseStrokes, baseStrokes, shapes, shapes, images, images, baseBlocks, listOf(expandedToggle), 1200f, 1697f, 1
        )
        assertTrue(togglePlan is TileUpdatePlan.RedrawTiles)
        assertEquals(setOf(TileCoord(0, 0)), (togglePlan as TileUpdatePlan.RedrawTiles).dirtyTiles)
    }
}
