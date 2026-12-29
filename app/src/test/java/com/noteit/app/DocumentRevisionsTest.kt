package com.noteit.app

import com.noteit.app.documents.DocumentRevisions
import com.noteit.app.documents.DocumentSummary
import com.noteit.app.documents.TextBlock
import com.noteit.app.documents.TextDocument
import com.noteit.app.sync.RemoteDriveItem
import org.junit.Assert.*
import org.junit.Test

class DocumentRevisionsTest {
    @Test fun onlyTheCurrentConfirmedRevisionShowsAsSynced() {
        val local = DocumentSummary("doc", "Draft", "v1", deleted = false)
        assertFalse(local.isSynced)
        val uploaded = local.copy(syncedRevision = "v1")
        assertTrue(uploaded.isSynced)
        val edited = uploaded.copy(revision = "v2")
        assertFalse(edited.isSynced)
        assertFalse(edited.copy(syncedRevision = "v1").isSynced)
        assertTrue(edited.copy(syncedRevision = "v2").isSynced)
    }

    private fun rev(id: String, parent: String = "root") = "document.note.$id.$parent.json"
    @Test fun sequentialHistoryOnlyLoadsNewestContent() {
        assertEquals(listOf(rev("c", "b")), DocumentRevisions.heads(listOf(rev("a"), rev("b", "a"), rev("c", "b"))))
    }
    @Test fun simultaneousOfflineEditsBothRemainHeads() {
        val left = rev("left", "base"); val right = rev("right", "base")
        assertEquals(listOf(left, right), DocumentRevisions.heads(listOf(right, rev("base"), left, right)))
    }
    @Test fun conflictResolutionAcknowledgesBothBranches() {
        val merge = rev("merged", "left+right")
        val names = listOf(rev("base"), rev("left", "base"), rev("right", "base"), merge)
        assertEquals(listOf(merge), DocumentRevisions.heads(names))
        assertEquals(listOf(rev("later", "merged")), DocumentRevisions.heads(names + rev("later", "merged")))
    }
    @Test fun retriesHaveStableConflictCopyIdentities() {
        assertEquals(DocumentRevisions.conflictId(rev("a")), DocumentRevisions.conflictId(rev("a")))
        assertNotEquals(DocumentRevisions.conflictId(rev("a")), DocumentRevisions.conflictId(rev("b")))
    }
    @Test fun revisionHistoryDeduplicatesAndBoundsEntries() {
        var csv: String? = null
        for (i in 1..40) csv = DocumentRevisions.appendHistory(csv, "r$i", maxEntries = 32)
        val parsed = DocumentRevisions.parseHistory(csv)
        assertEquals(32, parsed.size)
        assertFalse("r1" in parsed)
        assertFalse("r8" in parsed)
        assertTrue("r9" in parsed)
        assertTrue("r40" in parsed)

        csv = DocumentRevisions.appendHistory(csv, "r10", maxEntries = 32)
        assertEquals(32, DocumentRevisions.parseHistory(csv).size)
        assertTrue(csv.orEmpty().endsWith("r10"))
    }
    @Test fun knownAncestorPreventsFalseConflictsAfterInterruptedSync() {
        val history = setOf("r1", "r2")
        assertTrue(DocumentRevisions.isKnownAncestor(base = "r3", winnerRevision = "r3", localHistory = emptySet()))
        assertTrue(DocumentRevisions.isKnownAncestor(base = null, winnerRevision = "r2", localHistory = history))
        assertFalse(DocumentRevisions.isKnownAncestor(base = "r1", winnerRevision = "remote-new", localHistory = history))
        assertFalse(DocumentRevisions.isKnownAncestor(base = null, winnerRevision = null, localHistory = history))
    }
    @Test fun sameContentAsIgnoresRevisionAndTimestampAndDetectsAllEdits() {
        val base = TextDocument(id = "d1", title = "Note", blocks = listOf(TextBlock(id = "b1", text = "Hello")), revision = "r1", updatedAt = 100L)
        assertTrue(base.sameContentAs(base.copy(revision = "r2", updatedAt = 999L)))
        assertFalse(base.sameContentAs(base.copy(title = "Changed")))
        assertFalse(base.sameContentAs(base.copy(blocks = listOf(TextBlock(id = "b1", text = "World")))))
        assertFalse(base.sameContentAs(base.copy(folderId = "f1")))
        assertFalse(base.sameContentAs(base.copy(deleted = true)))
        assertFalse(base.sameContentAs(base.copy(coverColor = "red")))
        assertFalse(base.sameContentAs(base.copy(background = "yellow")))
        assertFalse(base.sameContentAs(base.copy(favorite = true)))
        assertFalse(base.sameContentAs(base.copy(tags = listOf("study"))))
    }
    @Test fun purgeMarkerNamingParsingAndHeadsIgnorePurges() {
        val purgeName = DocumentRevisions.purgeFileName("doc-1")
        assertEquals("document.doc-1.PURGE.json", purgeName)
        assertEquals("doc-1", DocumentRevisions.parsePurgeDocId(purgeName, null, null))
        assertEquals("doc-2", DocumentRevisions.parsePurgeDocId("anything.json", DocumentRevisions.PURGE_KIND, "doc-2"))
        assertNull(DocumentRevisions.parsePurgeDocId(rev("r1"), "text_document", "note"))
        assertEquals(listOf(rev("r2", "r1")), DocumentRevisions.heads(listOf(rev("r1"), rev("r2", "r1"), purgeName)))
    }
    @Test fun purgedIdsDeduplicateAndIgnoreBlanks() {
        val raw = DocumentRevisions.appendPurgedId(
            DocumentRevisions.appendPurgedId(
                DocumentRevisions.appendPurgedId(" \n", "doc-1"),
                "doc-1"
            ),
            "doc-2"
        )
        assertEquals(setOf("doc-1", "doc-2"), DocumentRevisions.parsePurgedIds(raw))
        assertEquals(listOf("doc-1", "doc-2"), raw.lines())
        assertEquals(raw, DocumentRevisions.appendPurgedId(raw, "  "))
    }
    @Test fun prunableAncestorsKeepsSettledHeadAndImmediateParents() {
        fun item(id: String, revision: String, parent: String) =
            RemoteDriveItem(id, rev(revision, parent), "application/json", null, 100L, false, "note", "text_document")

        val items = listOf(
            item("1", "r1", "root"),
            item("2", "r2a", "r1"),
            item("3", "r2b", "r1"),
            item("4", "r3", "r2a+r2b"),
            item("5", "r4", "r3"),
            RemoteDriveItem("6", "document.note.PURGE.json", "application/json", null, 100L, false, "note", DocumentRevisions.PURGE_KIND)
        )
        val prunableFromR3 = DocumentRevisions.prunableAncestors(items, rev("r3", "r2a+r2b"))
        assertEquals(listOf("1", "5"), prunableFromR3.map { it.id })

        val prunableFromR4 = DocumentRevisions.prunableAncestors(items, rev("r4", "r3"))
        assertEquals(listOf("1", "2", "3"), prunableFromR4.map { it.id })
    }
}
