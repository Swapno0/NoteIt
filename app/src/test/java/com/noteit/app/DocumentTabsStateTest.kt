package com.noteit.app

import com.noteit.app.documents.DocumentTabsState
import com.noteit.app.model.PageContentSerializer
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentTabsStateTest {

    @Test
    fun openSelectReorderCloseAndPruneWorkIndependently() {
        var state = DocumentTabsState()
            .openTab("d1")
            .openTab("d2")
            .openTab("d3")
            .openTab("d1") // deduplicates and activates
        assertEquals(listOf("d1", "d2", "d3"), state.tabs.map { it.docId })
        assertEquals("d1", state.activeDocId)

        state = state.reorderTab(0, 2)
        assertEquals(listOf("d2", "d3", "d1"), state.tabs.map { it.docId })
        assertEquals("d1", state.activeDocId)

        state = state.selectTab("d3").closeTab("d3")
        assertEquals(listOf("d2", "d1"), state.tabs.map { it.docId })
        assertEquals("d1", state.activeDocId)

        val encoded = PageContentSerializer.json.encodeToString(state)
        assertEquals(state, PageContentSerializer.json.decodeFromString<DocumentTabsState>(encoded))

        val pruned = state.pruneMissing(setOf("d2"))
        assertEquals(listOf("d2"), pruned.tabs.map { it.docId })
        assertEquals("d2", pruned.activeDocId)

        val empty = pruned.pruneMissing(emptySet())
        assertEquals(emptyList<String>(), empty.tabs.map { it.docId })
        assertNull(empty.activeDocId)
    }
}
