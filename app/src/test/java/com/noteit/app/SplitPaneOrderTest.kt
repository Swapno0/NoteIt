package com.noteit.app

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.noteit.app.ui.editor.SplitPaneOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SplitPaneOrderTest {
    // Keep an odd available width so a one-pixel rounding change would be visible.
    private val widths = intArrayOf(539, 16, 460)
    private fun positions(order: SplitPaneOrder, direction: LayoutDirection): IntArray {
        val result = IntArray(widths.size)
        with(order) {
            with(Density(1f)) { arrange(widths.sum(), widths, direction, result) }
        }
        return result
    }

    @Test fun swapMovesTheSamePanesWithoutReassigningTheirWidths() {
        val normal = intArrayOf(0, 539, 555)
        val swapped = intArrayOf(476, 460, 0)
        assertArrayEquals(normal, positions(SplitPaneOrder.Normal, LayoutDirection.Ltr))
        assertArrayEquals(swapped, positions(SplitPaneOrder.Swapped, LayoutDirection.Ltr))
        assertArrayEquals(swapped, positions(SplitPaneOrder.Normal, LayoutDirection.Rtl))
        assertArrayEquals(normal, positions(SplitPaneOrder.Swapped, LayoutDirection.Rtl))
        assertArrayEquals(intArrayOf(539, 16, 460), widths)
    }

    @Test fun draggingRightAlwaysGrowsTheLeftPane() {
        for (order in SplitPaneOrder.entries) {
            for (direction in LayoutDirection.entries) {
                val primaryLeft = positions(order, direction)[0] == 0
                assertEquals(if (primaryLeft) 25f else -25f, order.primaryWidthChange(25f, direction), 0f)
                assertEquals(if (primaryLeft) -25f else 25f, order.primaryWidthChange(-25f, direction), 0f)
            }
        }
    }

    @Test fun seamCenterXMatchesActiveSplitSide() {
        val workspaceW = 1001f
        val seamW = 1f
        val ratio = 0.6f
        assertEquals(600.5f, SplitPaneOrder.Normal.seamCenterX(workspaceW, seamW, ratio, LayoutDirection.Ltr), 0.001f)
        assertEquals(400.5f, SplitPaneOrder.Swapped.seamCenterX(workspaceW, seamW, ratio, LayoutDirection.Ltr), 0.001f)
        assertEquals(400.5f, SplitPaneOrder.Normal.seamCenterX(workspaceW, seamW, ratio, LayoutDirection.Rtl), 0.001f)
        assertEquals(600.5f, SplitPaneOrder.Swapped.seamCenterX(workspaceW, seamW, ratio, LayoutDirection.Rtl), 0.001f)
    }
}
