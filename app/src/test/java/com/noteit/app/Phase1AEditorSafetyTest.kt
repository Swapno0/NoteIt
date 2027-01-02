package com.noteit.app

import com.noteit.app.data.repository.PageSaveRevisionGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1AEditorSafetyTest {

    @Test
    fun pageSaveRevisionGuardSkipsStaleAndDuplicateRevisions() {
        val guard = PageSaveRevisionGuard()
        assertFalse(guard.shouldSkip("p1", 1L))
        assertFalse(guard.shouldSkip("p1", 2L))

        guard.recordPersisted("p1", 2L)
        assertTrue(guard.shouldSkip("p1", 1L))
        assertTrue(guard.shouldSkip("p1", 2L))
        assertFalse(guard.shouldSkip("p1", 3L))
    }

    @Test
    fun pageSaveRevisionGuardAllowsRetryWhenWriteFailedBeforeRecord() {
        val guard = PageSaveRevisionGuard()
        assertFalse(guard.shouldSkip("p1", 5L))
        // Simulate IO/DB error: recordPersisted is NOT called.
        assertFalse(guard.shouldSkip("p1", 5L))
        guard.recordPersisted("p1", 5L)
        assertTrue(guard.shouldSkip("p1", 5L))
    }

    @Test
    fun pageSaveRevisionGuardIgnoresNullRevisionAndClearsPerPage() {
        val guard = PageSaveRevisionGuard()
        guard.recordPersisted("p1", 10L)
        guard.recordPersisted("p2", 10L)

        // Direct non-editor write (revision == null) is never skipped and does not block editor revisions.
        assertFalse(guard.shouldSkip("p1", null))
        guard.recordPersisted("p1", null)
        assertFalse(guard.shouldSkip("p1", 11L))

        // Clearing p1 resets only p1.
        guard.clear("p1")
        assertFalse(guard.shouldSkip("p1", 1L))
        assertTrue(guard.shouldSkip("p2", 1L))
    }
}
