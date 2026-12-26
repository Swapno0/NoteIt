package com.noteit.app

import com.noteit.app.ui.editor.PagePrefetchPlanner
import com.noteit.app.ui.editor.PageRead
import com.noteit.app.ui.editor.ScrollDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PagePrefetchPlannerTest {

    @Test
    fun planDecodeWindow_putsActivePageFirstAndPrioritizesForwardDirection() {
        val window = PagePrefetchPlanner.planDecodeWindow(
            totalPages = 30,
            activeIndex = 10,
            direction = ScrollDirection.FORWARD,
            aheadRadius = 5,
            behindRadius = 2
        )

        assertEquals(listOf(10, 11, 12, 13, 14, 15, 9, 8), window)
    }

    @Test
    fun planDecodeWindow_prioritizesBackwardDirectionWhenScrollingUp() {
        val window = PagePrefetchPlanner.planDecodeWindow(
            totalPages = 30,
            activeIndex = 10,
            direction = ScrollDirection.BACKWARD,
            aheadRadius = 5,
            behindRadius = 2
        )

        assertEquals(listOf(10, 9, 8, 7, 6, 5, 11, 12), window)
    }

    @Test
    fun planDecodeWindow_interleavesSymmetricallyWhenDirectionIsNone() {
        val window = PagePrefetchPlanner.planDecodeWindow(
            totalPages = 30,
            activeIndex = 10,
            direction = ScrollDirection.NONE,
            aheadRadius = 3,
            behindRadius = 2
        )

        assertEquals(listOf(10, 11, 9, 12, 8, 13), window)
    }

    @Test
    fun planDecodeWindow_clampsToDocumentBoundsWithoutDuplicates() {
        assertEquals(
            listOf(0, 1, 2, 3),
            PagePrefetchPlanner.planDecodeWindow(
                totalPages = 4,
                activeIndex = 0,
                direction = ScrollDirection.FORWARD,
                aheadRadius = 5,
                behindRadius = 2
            )
        )
        assertEquals(
            listOf(2, 1, 0),
            PagePrefetchPlanner.planDecodeWindow(
                totalPages = 3,
                activeIndex = 2,
                direction = ScrollDirection.BACKWARD,
                aheadRadius = 5,
                behindRadius = 2
            )
        )
        assertTrue(
            PagePrefetchPlanner.planDecodeWindow(
                totalPages = 0,
                activeIndex = 0,
                direction = ScrollDirection.FORWARD,
                aheadRadius = 5,
                behindRadius = 2
            ).isEmpty()
        )
    }

    @Test
    fun computeDirection_detectsForwardBackwardAndNone() {
        assertEquals(ScrollDirection.FORWARD, PagePrefetchPlanner.computeDirection(3, 4))
        assertEquals(ScrollDirection.BACKWARD, PagePrefetchPlanner.computeDirection(4, 2))
        assertEquals(ScrollDirection.NONE, PagePrefetchPlanner.computeDirection(4, 4))
    }

    @Test
    fun pageRead_onlyFailedBlocksCanvasWhileLoadingRemainsNonBlocking() {
        assertFalse(PageRead.LOADING.blocksCanvas)
        assertFalse(PageRead.READY.blocksCanvas)
        assertFalse(PageRead.REFRESHING.blocksCanvas)
        assertTrue(PageRead.FAILED.blocksCanvas)
    }
}
