package com.noteit.app

import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.repository.RecentPageWrite
import com.noteit.app.model.PageContent
import com.noteit.app.ui.editor.PageRead
import org.junit.Assert.*
import org.junit.Test

class SplitPageRefreshTest {
    @Test fun liveUpdatesKeepTheReadableSheetVisible() {
        val update = PageRead.READY.beginRead(samePage = true)
        assertEquals(PageRead.REFRESHING, update)
        assertFalse(update.showOverlay)
        assertTrue(PageRead.FAILED.showOverlay)
    }

    @Test fun openingSwitchingAndRetryingStillCoverTheCanvas() {
        assertTrue(PageRead.LOADING.beginRead(samePage = true).showOverlay)
        assertTrue(PageRead.READY.beginRead(samePage = false).showOverlay)
        assertTrue(PageRead.REFRESHING.beginRead(samePage = false).showOverlay)
        assertTrue(PageRead.FAILED.beginRead(samePage = true).showOverlay)
    }

    @Test fun onlyTheExactSavedRevisionCanBeReused() {
        val content = PageContent()
        for (stored in listOf("{}", "@file:page.json.gz?v=42")) {
            val page = PageEntity("page", "book", 0, updatedAt = 42, contentJson = stored)
            val write = RecentPageWrite(page.notebookId, page.id, page.updatedAt, stored, content)
            assertSame(content, write.matchingContent(page))
            assertNull(write.matchingContent(page.copy(id = "other")))
            assertNull(write.matchingContent(page.copy(notebookId = "other")))
            assertNull(write.matchingContent(page.copy(updatedAt = 43)))
            assertNull(write.matchingContent(page.copy(contentJson = "@file:page.json.gz?v=43")))
        }
    }
}
