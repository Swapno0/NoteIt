package com.noteit.app.ink

/**
 * Decision returned by [PageJumpPolicy.decide] when Compose calls `HandwritingCanvasView.setPages`.
 */
enum class PageJumpAction {
    /** Initial bind or explicit programmatic jump: switch page and reset zoom / stop fling. */
    JUMP_AND_RESET,

    /** Compose recomposition delivered an older page index while the canvas already flung ahead. */
    IGNORE_STALE_INDEX,

    /** Same page index, but the underlying page entity changed (e.g., page inserted/deleted). */
    REBIND_SHEET,

    /** Same page index and same pageId: update page metadata in place without disturbing scroll. */
    UPDATE_IN_PLACE
}

/**
 * Prevents fast-fling snap-back by distinguishing explicit programmatic page jumps (which bump
 * [jumpToken]) from lagging Compose recompositions after scroll-driven `focusSheet` calls.
 */
object PageJumpPolicy {

    fun decide(
        requestedIndex: Int,
        requestedPageId: String,
        currentPageIndex: Int,
        currentPageId: String?,
        jumpToken: Int,
        lastAppliedJumpToken: Int
    ): PageJumpAction {
        if (currentPageId == null || jumpToken != lastAppliedJumpToken) {
            return PageJumpAction.JUMP_AND_RESET
        }
        if (requestedIndex != currentPageIndex) {
            return PageJumpAction.IGNORE_STALE_INDEX
        }
        if (requestedPageId != currentPageId) {
            return PageJumpAction.REBIND_SHEET
        }
        return PageJumpAction.UPDATE_IN_PLACE
    }

    fun shouldApplyContent(action: PageJumpAction): Boolean =
        action != PageJumpAction.IGNORE_STALE_INDEX
}

object PageFlingPolicy {
    fun shouldStopFling(
        dx: Float,
        dy: Float,
        clampedX: Boolean,
        clampedY: Boolean,
        horizontal: Boolean,
        zoomedIn: Boolean,
        wasAlreadyFlinging: Boolean,
        currVelocityPxPerSec: Float,
        minVelocityPxPerSec: Float
    ): Boolean {
        if (wasAlreadyFlinging && currVelocityPxPerSec < minVelocityPxPerSec) {
            return true
        }
        if (dx == 0f && dy == 0f) return false
        return if (!zoomedIn) {
            if (horizontal) dx != 0f && clampedX else dy != 0f && clampedY
        } else {
            val xBlocked = dx == 0f || clampedX
            val yBlocked = dy == 0f || clampedY
            xBlocked && yBlocked
        }
    }
}

/**
 * Separates fast scrolling / flinging from slow zoomed reading pans so pages above 115% zoom
 * can reuse cached raster / pooled snapshots while flying past and immediately snap back to
 * crisp vectors and high-resolution PDF tiles as soon as scrolling slows or stops.
 */
object ScrollRenderPolicy {
    const val CRISP_RASTER_MAX_SCALE = 1.15f
    const val FAST_FLING_MIN_DP_PER_SEC = 180f
    const val FAST_DRAG_MIN_DP_PER_SEC = 550f

    fun isFastScrolling(
        isFlinging: Boolean,
        flingVelocityPxPerSec: Float,
        isDragging: Boolean,
        dragVelocityPxPerSec: Float,
        density: Float
    ): Boolean {
        val d = density.coerceAtLeast(1f)
        return (isFlinging && flingVelocityPxPerSec >= FAST_FLING_MIN_DP_PER_SEC * d) ||
            (isDragging && dragVelocityPxPerSec >= FAST_DRAG_MIN_DP_PER_SEC * d)
    }

    fun allowRasterForActivePage(
        viewScale: Float,
        contentPendingLoad: Boolean,
        fastScrolling: Boolean
    ): Boolean = viewScale <= CRISP_RASTER_MAX_SCALE || contentPendingLoad || fastScrolling

    fun allowPooledNodeForActivePage(
        activelyScrolling: Boolean,
        viewScale: Float,
        fastScrolling: Boolean
    ): Boolean = activelyScrolling && (viewScale <= CRISP_RASTER_MAX_SCALE || fastScrolling)

    fun shouldRequestPdfTiles(fastScrolling: Boolean): Boolean = !fastScrolling
}
