package com.noteit.app

import com.noteit.app.documents.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DocumentMilestone3Test {

    @Test
    fun foldersJsonAndNonDocumentFilesAreExcludedFromDocumentScan() {
        val tempDir = kotlin.io.path.createTempDirectory(prefix = "noteit-doc-test").toFile()
        try {
            val foldersFile = File(tempDir, "folders.json").apply { writeText("""{"folders":[]}""") }
            val docFile = File(tempDir, "abc-123.json").apply { writeText("""{"id":"abc-123"}""") }
            val badName = File(tempDir, "weird_name.json").apply { writeText("{}") }
            val txtFile = File(tempDir, "abc-123.txt").apply { writeText("hi") }

            assertFalse(DocumentStore.isDocumentJsonFile(foldersFile))
            assertTrue(DocumentStore.isDocumentJsonFile(docFile))
            assertFalse(DocumentStore.isDocumentJsonFile(badName))
            assertFalse(DocumentStore.isDocumentJsonFile(txtFile))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun legacyTableJsonLoadsSafelyAndIsHiddenFromVisibleBlocks() {
        val legacyJson = """
            {
              "id": "legacy-doc",
              "title": "Old Note",
              "blocks": [
                {"id": "b1", "kind": "TEXT", "text": "Before"},
                {"id": "t1", "kind": "TABLE", "tableRows": [["H1", "H2"], ["A", "B"]]},
                {"id": "b2", "kind": "TEXT", "text": "After"}
              ]
            }
        """.trimIndent()
        val parser = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val doc = parser.decodeFromString<TextDocument>(legacyJson)
        assertEquals(3, doc.blocks.size)
        val visible = TextEditing.visible(doc.blocks)
        assertEquals(listOf("b1", "b2"), visible.map { it.id })
        assertTrue(TextEditing.slashCommands.none { it.key == "table" })
        assertFalse("table" in TextEditing.commands)
    }

    @Test
    fun documentIndexTracksBacklinksOutgoingLinksAndNestedTagsExcludingTrashAndCode() {
        val target = TextDocument(
            id = "target-1",
            title = "Project Alpha",
            properties = listOf(DocumentProperty(key = "tags", value = "work/alpha, planning", type = DocumentPropertyType.LIST)),
            blocks = listOf(TextBlock(id = "t1", text = "Main spec for #roadmap"))
        )
        val source = TextDocument(
            id = "source-1",
            title = "Meeting Notes",
            blocks = listOf(
                TextBlock(
                    id = "s1",
                    text = "Discussed Project Alpha milestone and https://example.com/page#anchor with #work/meetings",
                    spans = listOf(InlineSpan(10, 23, linkedDocId = "target-1"))
                ),
                TextBlock(id = "s2", kind = TextBlockKind.CODE, text = "#notATagInCode")
            )
        )
        val trashed = TextDocument(
            id = "trashed-1",
            title = "Deleted Draft",
            deleted = true,
            blocks = listOf(
                TextBlock(
                    id = "d1",
                    text = "Project Alpha #trashedTag",
                    spans = listOf(InlineSpan(0, 13, linkedDocId = "target-1"))
                )
            )
        )

        val builder = DocumentIndexBuilder()
        var snap = builder.replaceAll(listOf(target, source, trashed))

        val backlinks = snap.backlinksFor("target-1")
        assertEquals(1, backlinks.size)
        assertEquals("source-1", backlinks[0].sourceDocId)
        assertEquals("Meeting Notes", backlinks[0].sourceTitle)
        assertTrue(backlinks[0].snippet.contains("Project Alpha"))

        val outgoing = snap.outgoingFor("source-1")
        assertEquals(1, outgoing.size)
        assertEquals("target-1", outgoing[0].targetDocId)
        assertTrue(outgoing[0].exists)
        assertEquals("Project Alpha", outgoing[0].displayLabel)

        // Nested prefix matching finds both work/alpha and work/meetings.
        assertEquals(setOf("target-1", "source-1"), snap.docIdsForTagPrefix("work"))
        assertEquals(setOf("target-1"), snap.docIdsForTagPrefix("work/alpha"))
        assertFalse(snap.docIdsByTag.containsKey("trashedtag"))
        assertFalse(snap.docIdsByTag.containsKey("notatagincode"))
        assertFalse(snap.docIdsByTag.containsKey("anchor"))

        // Incremental removal clears backlinks cleanly.
        snap = builder.remove("source-1")
        assertTrue(snap.backlinksFor("target-1").isEmpty())
    }

    @Test
    fun wikilinkDetectionInsertionAndCursorLookupWorkCleanly() {
        val blocks = listOf(TextBlock(id = "b1", text = "See [[Pro"))
        val trigger = ContinuousRunCodec.detectWikilinkQuery(blocks, 9)
        assertNotNull(trigger)
        assertEquals("b1", trigger!!.blockId)
        assertEquals(4, trigger.globalStart)
        assertEquals(9, trigger.globalEnd)
        assertEquals("Pro", trigger.query)

        val inserted = ContinuousRunCodec.insertWikilink(
            blocks = blocks,
            globalStart = trigger.globalStart,
            globalEnd = trigger.globalEnd,
            targetDocId = "doc-alpha",
            targetTitle = "Project Alpha"
        )
        assertTrue(inserted.resetTypingStyle)
        assertEquals("See Project Alpha", inserted.blocks[0].text)
        assertEquals(listOf(InlineSpan(4, 17, linkedDocId = "doc-alpha")), inserted.blocks[0].spans)
        assertEquals(17..17, inserted.newSelection)

        val lookup = ContinuousRunCodec.wikilinkAtOffset(inserted.blocks, 8)
        assertNotNull(lookup)
        assertEquals(4..17, lookup!!.first)
        assertEquals("doc-alpha", lookup.second)

        // Code blocks never trigger wikilink autocomplete.
        val codeBlocks = listOf(TextBlock(id = "c1", kind = TextBlockKind.CODE, text = "arr[[0"))
        assertNull(ContinuousRunCodec.detectWikilinkQuery(codeBlocks, 6))
    }

    @Test
    fun undoRedoSafeFocusedSyncRespectsDirtyEditsAndPreservesUndoStack() {
        val v1 = TextDocument(id = "doc-1", title = "Note", blocks = listOf(TextBlock(id = "p1", text = "v1")))
        val v2 = v1.copy(blocks = listOf(TextBlock(id = "p1", text = "v2")), revision = "rev-2")
        val remoteV3 = v2.copy(blocks = listOf(TextBlock(id = "p1", text = "remote v3")), revision = "rev-3")
        val sameContentNewRev = v2.copy(revision = "rev-ack")

        // Same content with new revision ack is a no-op for full content replace,
        // while revision-only refresh is allowed only when idle and non-deleted.
        assertFalse(DocumentSyncUndoLogic.shouldApplyRemote(v2, sameContentNewRev, hasPendingLocalEdits = false))
        assertTrue(DocumentSyncUndoLogic.shouldRefreshRevisionOnly(v2, sameContentNewRev, hasPendingLocalEdits = false))
        assertFalse(DocumentSyncUndoLogic.shouldRefreshRevisionOnly(v2, sameContentNewRev, hasPendingLocalEdits = true))
        assertFalse(DocumentSyncUndoLogic.shouldRefreshRevisionOnly(v2, sameContentNewRev.copy(deleted = true), hasPendingLocalEdits = false))
        assertFalse(DocumentSyncUndoLogic.shouldRefreshRevisionOnly(v2, remoteV3, hasPendingLocalEdits = false))

        // Pending local edits block incoming remote overwrite.
        assertFalse(DocumentSyncUndoLogic.shouldApplyRemote(v2, remoteV3, hasPendingLocalEdits = true))

        // Genuine remote change while idle applies AND preserves prior undo history.
        assertTrue(DocumentSyncUndoLogic.shouldApplyRemote(v2, remoteV3, hasPendingLocalEdits = false))
        val history = ArrayDeque<TextDocument>().apply { addLast(v1) }
        val redo = ArrayDeque<TextDocument>().apply { addLast(v2) }

        val applied = DocumentSyncUndoLogic.applyRemote(v2, remoteV3, history, redo)
        assertEquals("remote v3", applied.blocks[0].text)
        assertTrue(redo.isEmpty())
        assertEquals(2, history.size)
        assertEquals("v1", history[0].blocks[0].text)
        assertEquals("v2", history[1].blocks[0].text)
    }
}
