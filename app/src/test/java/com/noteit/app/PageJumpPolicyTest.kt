package com.noteit.app

import com.noteit.app.ink.PageFlingPolicy
import com.noteit.app.ink.PageJumpAction
import com.noteit.app.ink.PageJumpPolicy
import com.noteit.app.ink.ScrollRenderPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageJumpPolicyTest {

    @Test
    fun initialBind_jumpsAndResetsZoom() {
        val action = PageJumpPolicy.decide(
            requestedIndex = 3,
            requestedPageId = "p3",
            currentPageIndex = 0,
            currentPageId = null,
            jumpToken = 0,
            lastAppliedJumpToken = 0
        )
        assertEquals(PageJumpAction.JUMP_AND_RESET, action)
    }

    @Test
    fun staleComposeIndexDuringFastFling_isIgnoredWithoutResettingZoom() {
        val action = PageJumpPolicy.decide(
            requestedIndex = 4,
            requestedPageId = "p4",
            currentPageIndex = 5,
            currentPageId = "p5",
            jumpToken = 2,
            lastAppliedJumpToken = 2
        )
        assertEquals(PageJumpAction.IGNORE_STALE_INDEX, action)
    }

    @Test
    fun explicitJumpTokenIncrement_jumpsEvenWhenIndexDiffersOrMatches() {
        val action = PageJumpPolicy.decide(
            requestedIndex = 12,
            requestedPageId = "p12",
            currentPageIndex = 5,
            currentPageId = "p5",
            jumpToken = 3,
            lastAppliedJumpToken = 2
        )
        assertEquals(PageJumpAction.JUMP_AND_RESET, action)
    }

    @Test
    fun samePageIndexAndId_updatesInPlaceWithoutResettingZoom() {
        val action = PageJumpPolicy.decide(
            requestedIndex = 5,
            requestedPageId = "p5",
            currentPageIndex = 5,
            currentPageId = "p5",
            jumpToken = 2,
            lastAppliedJumpToken = 2
        )
        assertEquals(PageJumpAction.UPDATE_IN_PLACE, action)
    }

    @Test
    fun sameIndexWithDifferentPageIdAfterPageDeletion_rebindsSheet() {
        val action = PageJumpPolicy.decide(
            requestedIndex = 5,
            requestedPageId = "p6",
            currentPageIndex = 5,
            currentPageId = "p5",
            jumpToken = 2,
            lastAppliedJumpToken = 2
        )
        assertEquals(PageJumpAction.REBIND_SHEET, action)
    }

    @Test
    fun shouldApplyContent_blocksOnlyStaleIndex() {
        assertFalse(PageJumpPolicy.shouldApplyContent(PageJumpAction.IGNORE_STALE_INDEX))
        assertTrue(PageJumpPolicy.shouldApplyContent(PageJumpAction.JUMP_AND_RESET))
        assertTrue(PageJumpPolicy.shouldApplyContent(PageJumpAction.REBIND_SHEET))
        assertTrue(PageJumpPolicy.shouldApplyContent(PageJumpAction.UPDATE_IN_PLACE))
    }

    @Test
    fun flingPolicyStopsAtBoundariesAndSlowTailWithoutBreakingZoomedDiagonalPan() {
        // Vertical non-zoomed hit top/bottom edge
        assertTrue(
            PageFlingPolicy.shouldStopFling(
                dx = 0f, dy = -40f, clampedX = false, clampedY = true,
                horizontal = false, zoomedIn = false, wasAlreadyFlinging = true,
                currVelocityPxPerSec = 1800f, minVelocityPxPerSec = 120f
            )
        )
        // Horizontal non-zoomed hit left/right edge
        assertTrue(
            PageFlingPolicy.shouldStopFling(
                dx = -40f, dy = 0f, clampedX = true, clampedY = false,
                horizontal = true, zoomedIn = false, wasAlreadyFlinging = true,
                currVelocityPxPerSec = 1800f, minVelocityPxPerSec = 120f
            )
        )
        // Mid-notebook fling keeps gliding
        assertFalse(
            PageFlingPolicy.shouldStopFling(
                dx = 0f, dy = -40f, clampedX = false, clampedY = false,
                horizontal = false, zoomedIn = false, wasAlreadyFlinging = true,
                currVelocityPxPerSec = 1800f, minVelocityPxPerSec = 120f
            )
        )
        // Zoomed-in diagonal fling clamped on X only keeps sliding along Y
        assertFalse(
            PageFlingPolicy.shouldStopFling(
                dx = -10f, dy = -25f, clampedX = true, clampedY = false,
                horizontal = false, zoomedIn = true, wasAlreadyFlinging = true,
                currVelocityPxPerSec = 900f, minVelocityPxPerSec = 120f
            )
        )
        // Zoomed-in corner clamp stops fling
        assertTrue(
            PageFlingPolicy.shouldStopFling(
                dx = -10f, dy = -25f, clampedX = true, clampedY = true,
                horizontal = false, zoomedIn = true, wasAlreadyFlinging = true,
                currVelocityPxPerSec = 900f, minVelocityPxPerSec = 120f
            )
        )
        // Slow exponential velocity tail stops immediately
        assertTrue(
            PageFlingPolicy.shouldStopFling(
                dx = 0f, dy = -1f, clampedX = false, clampedY = false,
                horizontal = false, zoomedIn = false, wasAlreadyFlinging = true,
                currVelocityPxPerSec = 40f, minVelocityPxPerSec = 120f
            )
        )
        // First tick does not abort before scroller ramps
        assertFalse(
            PageFlingPolicy.shouldStopFling(
                dx = 0f, dy = 0f, clampedX = false, clampedY = false,
                horizontal = false, zoomedIn = false, wasAlreadyFlinging = false,
                currVelocityPxPerSec = 0f, minVelocityPxPerSec = 120f
            )
        )
    }

    @Test
    fun scrollRenderPolicyDistinguishesFastScrollFromSlowZoomedReading() {
        val density = 2f
        // Fast fling above 180 dp/s (360 px/s) triggers proxy
        assertTrue(
            ScrollRenderPolicy.isFastScrolling(
                isFlinging = true, flingVelocityPxPerSec = 500f,
                isDragging = false, dragVelocityPxPerSec = 0f, density = density
            )
        )
        // Slow fling tail below 180 dp/s snaps sharp
        assertFalse(
            ScrollRenderPolicy.isFastScrolling(
                isFlinging = true, flingVelocityPxPerSec = 200f,
                isDragging = false, dragVelocityPxPerSec = 0f, density = density
            )
        )
        // Fast drag above 550 dp/s (1100 px/s) triggers proxy
        assertTrue(
            ScrollRenderPolicy.isFastScrolling(
                isFlinging = false, flingVelocityPxPerSec = 0f,
                isDragging = true, dragVelocityPxPerSec = 1300f, density = density
            )
        )
        // Slow zoomed reading drag (250 dp/s = 500 px/s) stays sharp
        assertFalse(
            ScrollRenderPolicy.isFastScrolling(
                isFlinging = false, flingVelocityPxPerSec = 0f,
                isDragging = true, dragVelocityPxPerSec = 500f, density = density
            )
        )
        // Idle never triggers proxy
        assertFalse(
            ScrollRenderPolicy.isFastScrolling(
                isFlinging = false, flingVelocityPxPerSec = 2000f,
                isDragging = false, dragVelocityPxPerSec = 2000f, density = density
            )
        )
    }

    @Test
    fun scrollRenderPolicyAllowsProxyAbove115OnlyDuringFastScrollOrPendingLoad() {
        assertTrue(ScrollRenderPolicy.allowRasterForActivePage(viewScale = 1.0f, contentPendingLoad = false, fastScrolling = false))
        assertTrue(ScrollRenderPolicy.allowRasterForActivePage(viewScale = 1.15f, contentPendingLoad = false, fastScrolling = false))
        assertFalse(ScrollRenderPolicy.allowRasterForActivePage(viewScale = 1.5f, contentPendingLoad = false, fastScrolling = false))
        assertTrue(ScrollRenderPolicy.allowRasterForActivePage(viewScale = 1.5f, contentPendingLoad = false, fastScrolling = true))
        assertTrue(ScrollRenderPolicy.allowRasterForActivePage(viewScale = 2.0f, contentPendingLoad = true, fastScrolling = false))

        assertFalse(ScrollRenderPolicy.allowPooledNodeForActivePage(activelyScrolling = false, viewScale = 1.0f, fastScrolling = false))
        assertTrue(ScrollRenderPolicy.allowPooledNodeForActivePage(activelyScrolling = true, viewScale = 1.0f, fastScrolling = false))
        assertFalse(ScrollRenderPolicy.allowPooledNodeForActivePage(activelyScrolling = true, viewScale = 1.8f, fastScrolling = false))
        assertTrue(ScrollRenderPolicy.allowPooledNodeForActivePage(activelyScrolling = true, viewScale = 1.8f, fastScrolling = true))

        assertFalse(ScrollRenderPolicy.shouldRequestPdfTiles(fastScrolling = true))
        assertTrue(ScrollRenderPolicy.shouldRequestPdfTiles(fastScrolling = false))
    }
}
