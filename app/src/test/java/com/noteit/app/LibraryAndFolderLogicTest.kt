package com.noteit.app

import com.noteit.app.data.local.DAILY_NOTE_TITLE_PREFIX
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.isCalendarDailyNote
import com.noteit.app.data.local.isHiddenFromHome
import com.noteit.app.data.repository.NoteRepository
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
}
