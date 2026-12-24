package com.noteit.app

import com.noteit.app.data.local.PageEntity
import com.noteit.app.model.*
import com.noteit.app.sync.DriveSyncPlanner
import com.noteit.app.sync.LocalPageSnapshot
import com.noteit.app.ui.editor.EditorUiState
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class WorkspaceFeaturesTest {
    @Test fun splitAndPopupSurviveRepeatedTabSwitchesWithoutCarryingPrimaryPages() {
        for ((split, minimized) in listOf(true to false, false to false, false to true)) {
            var state = EditorUiState(
                pages = listOf(PageEntity("old-page", "old-book", 0)),
                currentContent = PageContent(blocks = listOf(NotionTemplates.createSingleBlock(BlockType.QUOTE))),
                canUndo = true, selectedBlockId = "old-block",
                secondaryNotebookId = "reference", secondaryCurrentPageIndex = 41,
                secondaryJumpToken = 3, secondaryTargetPageIndex = 7,
                isSecondarySplitMode = split, isSecondaryMinimized = minimized
            )
            repeat(50) { index ->
                state = state.forPrimaryTab(index)
                assertEquals(index, state.currentPageIndex)
                assertTrue(state.pages.isEmpty())
                assertTrue(state.currentContent.isEmpty)
                assertNull(state.selectedBlockId)
                assertFalse(state.canUndo)
                assertEquals("reference", state.secondaryNotebookId)
                assertEquals(41, state.secondaryCurrentPageIndex)
                assertEquals(3, state.secondaryJumpToken)
                assertEquals(split, state.isSecondarySplitMode)
                assertEquals(minimized, state.isSecondaryMinimized)
            }
        }
    }

    @Test fun closingPaneDoesNotCreateNewSecondaryOnSwitch() {
        assertNull(EditorUiState().forPrimaryTab(12).secondaryNotebookId)
    }

    @Test fun databaseLocationSurvivesSyncAndMoveBackToHome() {
        val json = PlannerSerializer.json
        val old = json.decodeFromString<UserDatabaseExportBundle>(
            """{"id":"d","name":"Study","schema":{},"views":[]}"""
        )
        assertNull(old.folderId)
        val moved = old.copy(folderId = "nested", updatedAt = 2)
        val downloaded = json.decodeFromString<UserDatabaseExportBundle>(json.encodeToString(moved))
        assertEquals("nested", PlannerEngine.mergeDatabaseBundles(old, downloaded).folderId)
        assertEquals("nested", PlannerEngine.mergeDatabaseBundles(moved, old).folderId)
        assertNull(PlannerEngine.mergeDatabaseBundles(moved, old.copy(updatedAt = 4)).folderId)
    }

    @Test fun bookmarkMetadataSurvivesReorderAndLegacyDownloads() {
        val json = PageContentSerializer.json
        val old = json.decodeFromString<PageExportBundle>(
            """{"id":"p","pageIndex":0,"widthPt":1200,"heightPt":1600,"template":"BLANK","paperColorHex":"#FFFFFF","pdfPageIndex":3,"content":{},"updatedAt":1}"""
        )
        assertNull(old.bookmarkLabel)
        val moved = old.copy(pageIndex = 8, bookmarkLabel = "Diagrams", bookmarkColorHex = "#AB1221")
        assertEquals(moved, json.decodeFromString<PageExportBundle>(json.encodeToString(moved)))
        val remote = NotebookExportBundle(
            id = "n", title = "Book", folderId = null, coverColorHex = "#123456", coverStyle = "MINIMAL",
            defaultTemplate = "BLANK", defaultPaperColorHex = "#FFFFFF", isFavorite = false,
            hasPdfBackground = true, pdfFileName = "book.pdf", createdAt = 1, updatedAt = 2, pages = listOf(moved)
        )
        val local = LocalPageSnapshot(8, "BLANK", "#FFFFFF", "{}", "Diagrams", "#AB1221")
        fun identical(p: LocalPageSnapshot) = DriveSyncPlanner.hasIdenticalNotebookContent("Book", listOf(p), remote)
        assertTrue(identical(local))
        assertFalse(identical(local.copy(bookmarkColorHex = "#000000")))
        assertFalse(identical(local.copy(bookmarkLabel = null, bookmarkColorHex = null)))
    }

    @Test fun slashCommandsFilterAndSelectCorrectBlocks() {
        assertEquals(listOf("h1", "h2", "h3"), BlockShortcuts.matches("/h", null).map { it.name })
        assertEquals(BlockType.CALLOUT, BlockShortcuts.completed("/CALLOUT ", null)?.type)
        assertEquals(BlockType.QUOTE, BlockShortcuts.completed("/quote\n", null)?.type)
        assertEquals(3, BlockShortcuts.completed("/3columns ", null)?.columns)
        assertTrue(BlockShortcuts.matches("https://example.org", null).isEmpty())
        assertNull(BlockShortcuts.completed("/doesnt-exist ", null))
        assertNull(BlockShortcuts.completed("value /h1 ", null))
    }

    @Test fun compoundBlocksKeepTheirTabsAndColumns() {
        for (type in listOf(BlockType.TABS, BlockType.COLUMNS)) {
            assertNull(BlockShortcuts.completed("# ", type))
            assertTrue(BlockShortcuts.matches("/h", type).isEmpty())
            assertEquals("☐ ", BlockShortcuts.completed("/todo ", type)?.prefix)
        }
        assertNull(BlockShortcuts.completed("/tabs ", BlockType.HEADER_1))
    }

    @Test fun markdownTriggersRequireBoundariesAndKeepPreviousLines() {
        assertEquals(BlockType.HEADER_3, BlockShortcuts.completed("### ", null)?.type)
        assertEquals(BlockType.TOGGLE, BlockShortcuts.completed("> ", null)?.type)
        assertEquals(BlockType.QUOTE, BlockShortcuts.completed("\" ", null)?.type)
        assertNull(BlockShortcuts.completed("###", null))
        assertEquals("First\n• ", BlockShortcuts.lineShortcut("First\n- "))
        assertEquals("☐ ", BlockShortcuts.lineShortcut("[] "))
        assertEquals("☑ ", BlockShortcuts.lineShortcut("[x] "))
        assertEquals("1. ", BlockShortcuts.lineShortcut("1. "))
        assertEquals("a - ", BlockShortcuts.lineShortcut("a - "))
        assertEquals("a/b ", BlockShortcuts.lineShortcut("a/b "))
    }

    @Test fun listContinuationOnlyOnTypedNewlines() {
        assertEquals("9. First\n10. ", BlockShortcuts.edit("9. First", "9. First\n"))
        assertEquals("☑ Study\n☐ ", BlockShortcuts.edit("☑ Study", "☑ Study\n"))
        assertEquals("• Text\n", BlockShortcuts.edit("• Text\n• ", "• Text\n• \n"))
        assertEquals("• Text\n", BlockShortcuts.edit("", "• Text\n"))
        assertEquals("[] ", BlockShortcuts.edit("[] a", "[] "))
    }

    @Test fun inlineMarkdownPreservesSourcePunctuationAndStyleRanges() {
        val runs = mutableListOf<Triple<String, Int, Int>>()
        val result = InlineMarkdown.render("**a** *b* ~~c~~ 2*3*4 *unclosed") { marker, start, end ->
            runs += Triple(marker, start, end)
        }
        assertEquals("a b c 2*3*4 *unclosed", result)
        assertEquals(listOf(Triple("**", 0, 1), Triple("*", 2, 3), Triple("~~", 4, 5)), runs)
    }
}
