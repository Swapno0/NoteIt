package com.noteit.app

import com.noteit.app.model.EditorTabsState
import com.noteit.app.model.PageContentSerializer
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorTabsStateTest {

    @Test
    fun openTabAppendsDeduplicatesAndActivates() {
        var state = EditorTabsState()
        state = state.openTab("n1")
        state = state.openTab("n2")
        state = state.openTab("n1") // already open -> activates without duplicating

        assertEquals(listOf("n1", "n2"), state.tabs.map { it.notebookId })
        assertEquals("n1", state.activeNotebookId)
    }

    @Test
    fun updatePageIndexTracksPerTabAndClampsNegative() {
        val state = EditorTabsState()
            .openTab("n1")
            .openTab("n2")
            .updatePageIndex("n1", 4)
            .updatePageIndex("n2", -3)

        assertEquals(4, state.pageIndexFor("n1"))
        assertEquals(0, state.pageIndexFor("n2"))
        assertEquals(0, state.pageIndexFor("missing"))
    }

    @Test
    fun closeTabSelectsAdjacentOrClearsWhenLast() {
        val initial = EditorTabsState()
            .openTab("n1")
            .openTab("n2")
            .openTab("n3")
            .selectTab("n2")

        // Closing active middle tab activates the next tab ("n3")
        val afterCloseActive = initial.closeTab("n2")
        assertEquals(listOf("n1", "n3"), afterCloseActive.tabs.map { it.notebookId })
        assertEquals("n3", afterCloseActive.activeNotebookId)

        // Closing inactive tab keeps current active
        val afterCloseInactive = afterCloseActive.closeTab("n1")
        assertEquals(listOf("n3"), afterCloseInactive.tabs.map { it.notebookId })
        assertEquals("n3", afterCloseInactive.activeNotebookId)

        // Closing last tab clears activeNotebookId
        val empty = afterCloseInactive.closeTab("n3")
        assertEquals(emptyList<String>(), empty.tabs.map { it.notebookId })
        assertNull(empty.activeNotebookId)
    }

    @Test
    fun pruneMissingRemovesDeletedNotebooksSafely() {
        val state = EditorTabsState()
            .openTab("n1")
            .openTab("n2")
            .openTab("n3")
            .selectTab("n2")

        val pruned = state.pruneMissing(setOf("n1", "n3"))
        assertEquals(listOf("n1", "n3"), pruned.tabs.map { it.notebookId })
        assertEquals("n3", pruned.activeNotebookId)

        val allGone = pruned.pruneMissing(emptySet())
        assertEquals(emptyList<String>(), allGone.tabs.map { it.notebookId })
        assertNull(allGone.activeNotebookId)
    }

    @Test
    fun editorTabsStateSerializesRoundTrip() {
        val original = EditorTabsState()
            .openTab("n1")
            .updatePageIndex("n1", 7)
            .openTab("pdf-1")
            .updatePageIndex("pdf-1", 12)
            .selectTab("n1")

        val encoded = PageContentSerializer.json.encodeToString(original)
        val decoded = PageContentSerializer.json.decodeFromString<EditorTabsState>(encoded)
        assertEquals(original, decoded)
    }
}
