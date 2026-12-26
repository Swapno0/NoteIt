package com.noteit.app

import com.noteit.app.ink.PageJumpAction
import com.noteit.app.ink.PageJumpPolicy
import org.junit.Assert.assertEquals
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
}
