package com.noteit.app

import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.EditorTabsState
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.TabSplitConfig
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

    @Test
    fun reorderTabMovesForwardBackwardAndPreservesActive() {
        val initial = EditorTabsState()
            .openTab("n1")
            .openTab("n2")
            .openTab("n3")
            .selectTab("n2")

        // Move forward: n1 (0) -> index 2
        val movedForward = initial.reorderTab(0, 2)
        assertEquals(listOf("n2", "n3", "n1"), movedForward.tabs.map { it.notebookId })
        assertEquals("n2", movedForward.activeNotebookId)

        // Move backward: n1 (2) -> index 0
        val movedBackward = movedForward.reorderTab(2, 0)
        assertEquals(listOf("n1", "n2", "n3"), movedBackward.tabs.map { it.notebookId })
        assertEquals("n2", movedBackward.activeNotebookId)

        // No-op on same index or out-of-bounds
        assertEquals(initial, initial.reorderTab(1, 1))
        assertEquals(initial, initial.reorderTab(-1, 1))
        assertEquals(initial, initial.reorderTab(0, 99))
    }

    @Test
    fun mixedNotebookAndDocumentTabsPreserveKindAndPruneIndependently() {
        val initial = EditorTabsState()
            .openTab("n1", EditorTabKind.NOTEBOOK)
            .openTab("d1", EditorTabKind.DOCUMENT)
            .openTab("d2", EditorTabKind.DOCUMENT)
            .selectTab("d1", EditorTabKind.DOCUMENT)

        assertEquals(EditorTabKind.NOTEBOOK, initial.tabKindFor("n1"))
        assertEquals(EditorTabKind.DOCUMENT, initial.tabKindFor("d1"))
        assertEquals("d1", initial.activeTab()?.notebookId)
        assertEquals(EditorTabKind.DOCUMENT, initial.activeTab()?.kind)

        // When document IDs haven't loaded yet (null), document tabs are preserved.
        val notebooksOnly = initial.pruneMissing(setOf("n1"), validDocumentIds = null)
        assertEquals(listOf("n1", "d1", "d2"), notebooksOnly.tabs.map { it.notebookId })

        // When document IDs are provided, deleted document tabs are pruned cleanly.
        val pruned = initial.pruneMissing(setOf("n1"), validDocumentIds = setOf("d2"))
        assertEquals(listOf("n1", "d2"), pruned.tabs.map { it.notebookId })
        assertEquals("d2", pruned.activeTab()?.notebookId)

        val encoded = PageContentSerializer.json.encodeToString(initial)
        val decoded = PageContentSerializer.json.decodeFromString<EditorTabsState>(encoded)
        assertEquals(initial, decoded)
        assertEquals(EditorTabKind.DOCUMENT, decoded.tabKindFor("d1"))

        val stripped = decoded.notebooksOnly()
        assertEquals(listOf("n1"), stripped.tabs.map { it.notebookId })
        assertEquals("n1", stripped.activeNotebookId)
    }

    @Test
    fun perTabSplitConfigsPersistRoundTripAndPruneSafely() {
        val splitDoc = TabSplitConfig(secondaryId = "d1", secondaryKind = EditorTabKind.DOCUMENT, splitRatio = 0.6f, swapped = true)
        val splitNb = TabSplitConfig(secondaryId = "n2", secondaryKind = EditorTabKind.NOTEBOOK, splitRatio = 0.45f, swapped = false)

        val state = EditorTabsState()
            .openTab("n1", EditorTabKind.NOTEBOOK)
            .openTab("d2", EditorTabKind.DOCUMENT)
            .updateSplit("n1", splitDoc)
            .updateSplit("d2", splitNb)

        assertEquals(splitDoc, state.splitFor("n1"))
        assertEquals(splitNb, state.splitFor("d2"))

        // Round-trip JSON with splits preserved
        val encoded = PageContentSerializer.json.encodeToString(state)
        val decoded = PageContentSerializer.json.decodeFromString<EditorTabsState>(encoded)
        assertEquals(state, decoded)

        // Legacy JSON without "split" field decodes safely with split == null
        val legacyJson = """{"tabs":[{"notebookId":"legacy-1","lastPageIndex":2,"kind":"NOTEBOOK"}],"activeNotebookId":"legacy-1"}"""
        val legacyDecoded = PageContentSerializer.json.decodeFromString<EditorTabsState>(legacyJson)
        assertNull(legacyDecoded.splitFor("legacy-1"))
        assertEquals(2, legacyDecoded.pageIndexFor("legacy-1"))

        // When document IDs haven't loaded yet (null), document splits stay intact
        val beforeDocsLoaded = state.pruneMissing(validNotebookIds = setOf("n1", "n2"), validDocumentIds = null)
        assertEquals(splitDoc, beforeDocsLoaded.splitFor("n1"))
        assertEquals(splitNb, beforeDocsLoaded.splitFor("d2"))

        // Deleting secondary document clears n1's split without removing n1's tab
        val afterDocDeleted = state.pruneMissing(validNotebookIds = setOf("n1", "n2"), validDocumentIds = setOf("d2"))
        assertNull(afterDocDeleted.splitFor("n1"))
        assertEquals(listOf("n1", "d2"), afterDocDeleted.tabs.map { it.notebookId })
        assertEquals(splitNb, afterDocDeleted.splitFor("d2"))

        // Deleting secondary notebook clears d2's split without removing d2's tab
        val afterNbDeleted = afterDocDeleted.pruneMissing(validNotebookIds = setOf("n1"), validDocumentIds = setOf("d2"))
        assertNull(afterNbDeleted.splitFor("d2"))
        assertEquals(listOf("n1", "d2"), afterNbDeleted.tabs.map { it.notebookId })

        // Clearing split explicitly
        val cleared = state.updateSplit("n1", null)
        assertNull(cleared.splitFor("n1"))
        assertEquals(splitNb, cleared.splitFor("d2"))
    }
}
