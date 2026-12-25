package com.noteit.app.sync

import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NotebookProtocolTest {
    private val file = RemoteDriveItem("drive", "a.noteit.gz", "application/gzip", null,
        10, false, "a", "notebook", version = "3")
    private val synced = NotebookEntity("a", "Title", driveFileId = file.id, lastSyncedAt = 10,
        remoteRevision = file.revision, syncStatus = SyncStatus.SYNCED.name)
    private val dirty = synced.copy(syncStatus = SyncStatus.DIRTY.name)
    private val trash = NotebookHistory.trash("a")
    private val restore = trash.copy(operation = NotebookHistory.RESTORE)
    private val purge = NotebookHistory.purge("a")
    private fun marker(e: NotebookEvent) = file.copy(id = e.operation + e.tag,
        name = NotebookHistory.name(e), noteItId = e.notebookId, itemKind = NotebookHistory.KIND)

    @Test fun restoresCancelOnlyObservedTrashRegardlessOfOrder() {
        val second = NotebookHistory.trash("a")
        for (events in listOf(listOf(trash, restore), listOf(restore, trash, restore, trash))) {
            assertEquals(NotebookState.ACTIVE, NotebookHistory.state(events))
            assertEquals(listOf(second), NotebookHistory.outstanding(listOf(second) + events))
            assertEquals(NotebookState.PURGED, NotebookHistory.state(listOf(purge, second) + events))
        }
    }

    @Test fun interruptedPublicationIsIdempotentAndKeepsUndoneTrashHiddenFromPeers() = runBlocking {
        val drive = mutableListOf(file)
        val local = setOf(trash, restore)
        val result = runCatching {
            NotebookHistory.reconcile(local, drive) {
                if (it == trash) error("disconnected")
                drive += marker(it)
            }
        }
        assertTrue(result.isFailure)
        assertEquals(restore, NotebookHistory.parse(drive.last()))
        NotebookHistory.reconcile(local, drive) { drive += marker(it) }
        val phone = NotebookHistory.reconcile(emptySet(), drive + drive) { fail("unexpected publish") }
        assertEquals(local, phone)
        assertEquals(NotebookState.ACTIVE, NotebookHistory.state(phone))
        assertEquals(3, drive.size)
    }

    @Test fun purgeSurvivesStaleUploadAndOfflineRestore() = runBlocking {
        val drive = mutableListOf(file, marker(trash), marker(purge))
        val history = NotebookHistory.reconcile(setOf(trash, restore), drive) { drive += marker(it) }
        for (local in listOf(null, dirty, synced)) {
            assertEquals(ContentAction.SKIP, DriveSyncPlanner.contentAction(local, file, NotebookHistory.state(history)))
        }
    }

    @Test fun unreadableHistoryStopsBeforePublishing() = runBlocking {
        var published = false
        val result = runCatching {
            NotebookHistory.reconcile(setOf(trash), listOf(marker(purge).copy(noteItId = null))) { published = true }
        }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertFalse(published)
    }

    private fun action(nb: NotebookEntity, remote: RemoteDriveItem?) =
        DriveSyncPlanner.contentAction(nb, remote, NotebookState.ACTIVE)

    @Test fun missingRemoteDoesNotRecreateSyncedNotebook() {
        for (local in listOf(dirty, synced, dirty.copy(remoteRevision = null, driveFileId = null))) {
            assertEquals(ContentAction.MISSING, action(local, null))
        }
        assertEquals(ContentAction.UPLOAD, action(NotebookEntity("b", "New"), null))
    }

    @Test fun driveVersionsOverrideSkewedTimestamps() {
        val changed = file.copy(version = "4", modifiedTimeMs = 1)
        assertEquals(ContentAction.COMPARE, action(dirty, changed))
        assertEquals(ContentAction.DOWNLOAD, action(synced, changed))
        assertEquals(ContentAction.SKIP, action(synced, file.copy(modifiedTimeMs = 999)))
        assertEquals(ContentAction.UPLOAD, action(dirty, file))
        assertEquals(ContentAction.DOWNLOAD, DriveSyncPlanner.contentAction(synced, file, NotebookState.ACTIVE, true))
    }

    private val pages = List(2) { PageExportBundle("page$it", it, 400f, 600f, "RULED", "#FFFFFF",
        null, content = PageContent(), updatedAt = 10) }
    private val original = NotebookExportBundle(id = "a", title = "Title", folderId = null, coverColorHex = "#000000",
        coverStyle = "MINIMAL", defaultTemplate = "RULED", defaultPaperColorHex = "#FFFFFF", isFavorite = false,
        hasPdfBackground = false, pdfFileName = null, createdAt = 1, updatedAt = 10, pages = pages)
    private val base = NotebookFingerprint.of(original)
    private val left = original.copy(pages = listOf(pages[0].copy(bookmarkLabel = "Here"), pages[1]))
    private val right = original.copy(title = "Renamed", pages = listOf(pages[0], pages[1].copy(template = "BLANK")))

    @Test fun timestampOnlyDifferencesNeverCreateConflicts() {
        assertEquals(base, NotebookFingerprint.of(original.copy(updatedAt = 55, createdAt = 20,
            pages = pages.map { it.copy(updatedAt = 88) })))
        assertNotEquals(base, NotebookFingerprint.of(left))
        assertNotEquals(base, NotebookFingerprint.of(original.copy(isFavorite = true)))
    }

    @Test fun independentPagesAndRenameMergeInEitherDirection() {
        val merged = mergeIndependentPages(base, left, right)!!
        assertEquals(merged, mergeIndependentPages(base, right, left))
        assertEquals("Here", merged.pages[0].bookmarkLabel)
        assertEquals("BLANK", merged.pages[1].template)
        assertEquals("Renamed", merged.title)
    }

    @Test fun overlappingChangesAndStructuralEditsRequireBothCopies() {
        assertNull(mergeIndependentPages(base, left, original.copy(pages = listOf(pages[0].copy(bookmarkLabel = "There"), pages[1]))))
        assertNull(mergeIndependentPages(base, left, right.copy(pages = pages.take(1))))
        assertNull(mergeIndependentPages(base, left.copy(title = "Different"), right))
    }

    @Test fun fingerprintDigestIsDeterministicAcrossOrderAndTimestamps() {
        val fpA = NotebookFingerprint("meta", linkedMapOf("p2" to "h2", "p1" to "h1"))
        val fpB = NotebookFingerprint("meta", linkedMapOf("p1" to "h1", "p2" to "h2"))
        val fpC = NotebookFingerprint("meta", linkedMapOf("p1" to "h1", "p2" to "h3"))
        assertEquals(fpA.digest(), fpB.digest())
        assertEquals(
            base.digest(),
            NotebookFingerprint.of(
                original.copy(updatedAt = 999, createdAt = 123, pages = pages.reversed().map { it.copy(updatedAt = 777) })
            ).digest()
        )
        assertNotEquals(fpA.digest(), fpC.digest())
    }

    @Test fun pendingUploadHistoryDeduplicatesAndCapsAtMaxEntries() {
        var raw: String? = null
        for (i in 1..20) {
            raw = PendingUploadHistory.append(raw, "d$i")
        }
        val parsed = raw!!.lines()
        assertEquals(PendingUploadHistory.MAX_ENTRIES, parsed.size)
        assertEquals("d5", parsed.first())
        assertEquals("d20", parsed.last())

        val deduped = PendingUploadHistory.append(raw, "d10").lines()
        assertEquals(PendingUploadHistory.MAX_ENTRIES, deduped.size)
        assertEquals("d5", deduped.first())
        assertEquals("d10", deduped.last())
        assertEquals(1, deduped.count { it == "d10" })
    }

    @Test fun resolveCompareHandlesPendingSelfUploadsWithoutConflict() {
        val fpLeft = NotebookFingerprint.of(left)
        val fpRight = NotebookFingerprint.of(right)

        assertEquals(CompareResolution.ACKNOWLEDGE_EQUAL, resolveCompare(fpLeft, fpLeft, base, emptySet()))
        assertEquals(CompareResolution.UPLOAD_LOCAL, resolveCompare(fpLeft, base, base, emptySet()))
        assertEquals(
            CompareResolution.UPLOAD_LOCAL,
            resolveCompare(fpLeft, fpRight, base, setOf(fpRight.digest()))
        )
        assertEquals(
            CompareResolution.UPLOAD_LOCAL,
            resolveCompare(fpLeft, fpRight, null, setOf(fpRight.digest()))
        )
        assertEquals(
            CompareResolution.UPLOAD_LOCAL,
            resolveCompare(base, fpRight, base, setOf(fpRight.digest()))
        )
        assertEquals(CompareResolution.APPLY_REMOTE, resolveCompare(base, fpRight, base, emptySet()))
        assertEquals(CompareResolution.MERGE_OR_CONFLICT, resolveCompare(fpLeft, fpRight, base, emptySet()))
    }
}
