package com.noteit.app

import com.noteit.app.data.local.DAILY_NOTE_TITLE_PREFIX
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.isCalendarDailyNote
import com.noteit.app.data.local.isHiddenFromHome
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.model.FolderSyncRecord
import com.noteit.app.model.SyncStatus
import com.noteit.app.sync.DriveSyncManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryAndFolderLogicTest {

    @Test
    fun calendarDailyNotesAreHiddenFromHomeRootButKeptInFolders() {
        val dailyRoot = NotebookEntity(
            id = "d1",
            title = "${DAILY_NOTE_TITLE_PREFIX}2026-12-22",
            folderId = null,
            isDatabaseNotebook = false
        )
        val dailyInFolder = dailyRoot.copy(id = "d2", folderId = "f1")
        val dbNote = NotebookEntity(
            id = "db1",
            title = "Task Row",
            folderId = null,
            isDatabaseNotebook = true
        )
        val normalNote = NotebookEntity(
            id = "n1",
            title = "Lecture 1",
            folderId = null,
            isDatabaseNotebook = false
        )

        assertTrue(dailyRoot.isCalendarDailyNote())
        assertTrue(dailyRoot.isHiddenFromHome())
        assertFalse(dailyInFolder.isHiddenFromHome())
        assertTrue(dbNote.isHiddenFromHome())
        assertFalse(normalNote.isCalendarDailyNote())
        assertFalse(normalNote.isHiddenFromHome())
    }

    @Test
    fun folderMovePreventsCyclesAndComputesExcludedDescendants() {
        val root = FolderEntity(id = "f-root", name = "Root", parentFolderId = null)
        val child = FolderEntity(id = "f-child", name = "Child", parentFolderId = "f-root")
        val grandChild = FolderEntity(id = "f-grand", name = "GrandChild", parentFolderId = "f-child")
        val sibling = FolderEntity(id = "f-sibling", name = "Sibling", parentFolderId = null)
        val all = listOf(root, child, grandChild, sibling)

        assertTrue(NoteRepository.canMoveFolder("f-root", null, all))
        assertTrue(NoteRepository.canMoveFolder("f-root", "f-sibling", all))
        assertTrue(NoteRepository.canMoveFolder("f-grand", "f-sibling", all))
        assertTrue(NoteRepository.canMoveFolder("f-grand", null, all))

        assertFalse(NoteRepository.canMoveFolder("f-root", "f-root", all))
        assertFalse(NoteRepository.canMoveFolder("f-root", "f-child", all))
        assertFalse(NoteRepository.canMoveFolder("f-root", "f-grand", all))
        assertFalse(NoteRepository.canMoveFolder("f-child", "f-grand", all))

        assertEquals(
            setOf("f-root", "f-child", "f-grand"),
            NoteRepository.invalidMoveTargetFolderIds(setOf("f-root"), all)
        )
        assertEquals(
            setOf("f-child", "f-grand", "f-sibling"),
            NoteRepository.invalidMoveTargetFolderIds(setOf("f-child", "f-sibling"), all)
        )
    }

    @Test
    fun mergeFolderSyncRecordsPreservesLocalDeleteAndAppliesNewerRemoteDelete() {
        val localDeleted = FolderEntity(id = "f1", name = "Old", isDeleted = true, updatedAt = 200L)
        val localActive = FolderEntity(id = "f2", name = "Active", isDeleted = false, updatedAt = 100L)
        val localRebuilt = FolderEntity(id = "f3", name = "DelLocal", isDeleted = true, updatedAt = 150L)

        val remoteRecords = listOf(
            FolderSyncRecord(id = "f1", name = "Old", isDeleted = false, updatedAt = 200L), // equal ts must NOT resurrect local delete
            FolderSyncRecord(id = "f2", name = "Active", isDeleted = true, updatedAt = 300L), // newer remote delete wins
            FolderSyncRecord(id = "f3", name = "Recreated", isDeleted = false, updatedAt = 400L) // monotone delete: newer non-deleted remote must NOT resurrect local delete
        )

        val merged = DriveSyncManager.mergeFolderSyncRecords(
            localFolders = listOf(localDeleted, localActive, localRebuilt),
            remoteRecords = remoteRecords
        )

        assertTrue(merged["f1"]!!.isDeleted)
        assertTrue(merged["f2"]!!.isDeleted)
        assertTrue(merged["f3"]!!.isDeleted)
        assertEquals("PENDING_DELETE", SyncStatus.PENDING_DELETE.name)
    }
}
