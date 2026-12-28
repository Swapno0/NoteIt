package com.noteit.app.sync

import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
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

    private fun toManifest(bundle: NotebookExportBundle, images: List<String> = emptyList()): NotebookManifestV2 {
        val entries = bundle.pages.map { p ->
            val hash = NotebookFingerprint.pageHash(p)
            PageManifestEntry(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                updatedAt = p.updatedAt,
                pageHash = hash,
                pageBlobName = NotebookFingerprint.pageBlobName(bundle.id, p.id, hash),
                contentHash = NotebookFingerprint.pageContentHash(p)
            )
        }
        return NotebookManifestV2(
            schemaVersion = 2,
            id = bundle.id,
            title = bundle.title,
            folderId = bundle.folderId,
            coverColorHex = bundle.coverColorHex,
            coverStyle = bundle.coverStyle,
            defaultTemplate = bundle.defaultTemplate,
            defaultPaperColorHex = bundle.defaultPaperColorHex,
            isFavorite = bundle.isFavorite,
            hasPdfBackground = bundle.hasPdfBackground,
            pdfFileName = bundle.pdfFileName,
            createdAt = bundle.createdAt,
            updatedAt = bundle.updatedAt,
            isDatabaseNotebook = bundle.isDatabaseNotebook,
            pages = entries,
            images = images
        )
    }

    @Test fun manifestV2FingerprintMatchesV1Exactly() {
        val v1Fp = NotebookFingerprint.of(original)
        val v2Fp = NotebookFingerprint.of(toManifest(original))
        assertEquals(v1Fp.metadata, v2Fp.metadata)
        assertEquals(v1Fp.pages, v2Fp.pages)
        assertEquals(v1Fp.digest(), v2Fp.digest())
    }

    @Test fun mergeManifestsMergesDisjointEditsAndFailsClosedOnConflicts() {
        val mBase = NotebookFingerprint.of(original)
        val mLeft = toManifest(left, images = listOf("a.png"))
        val mRight = toManifest(right, images = listOf("b.png"))

        val merged = mergeManifests(mBase, mLeft, mRight)!!
        assertEquals("Renamed", merged.title)
        assertEquals("Here", merged.pages.first { it.id == "page0" }.bookmarkLabel)
        assertEquals("BLANK", merged.pages.first { it.id == "page1" }.template)
        assertEquals(listOf("a.png", "b.png"), merged.images)

        val competingSamePage = toManifest(original.copy(pages = listOf(pages[0].copy(bookmarkLabel = "There"), pages[1])))
        assertNull(mergeManifests(mBase, mLeft, competingSamePage))
        assertNull(mergeManifests(mBase, toManifest(left.copy(title = "Other")), mRight))

        // Deleting an untouched page on one device while editing another page now merges cleanly.
        val deletedUntouched = mergeManifests(mBase, mLeft, toManifest(right.copy(pages = pages.take(1))))!!
        assertEquals(listOf("page0"), deletedUntouched.pages.map { it.id })
        assertEquals("Here", deletedUntouched.pages.single().bookmarkLabel)
        assertEquals("Renamed", deletedUntouched.title)
    }

    @Test fun deltaUploadAndOrphanCleanupOnlyTouchChangedOrUnusedBlobs() {
        val m = toManifest(original, images = listOf("keep.png"))
        val p0Blob = RemoteDriveItem("b0", m.pages[0].pageBlobName!!, "application/gzip", null, 1, false, "a", DriveSyncPlanner.KIND_NOTEBOOK_PAGE)
        val staleBlob = RemoteDriveItem("bs", "page.a.page0.deadbeef.nbin.gz", "application/gzip", null, 1, false, "a", DriveSyncPlanner.KIND_NOTEBOOK_PAGE)
        val keepImg = RemoteDriveItem("i0", NotebookFingerprint.imageBlobName("a", "keep.png"), "image/png", null, 1, false, "a", DriveSyncPlanner.KIND_NOTEBOOK_IMAGE)
        val staleImg = RemoteDriveItem("is", NotebookFingerprint.imageBlobName("a", "old.png"), "image/png", null, 1, false, "a", DriveSyncPlanner.KIND_NOTEBOOK_IMAGE)

        val toUploadPages = computePagesToUpload(m, setOf(p0Blob.name))
        assertEquals(listOf("page1"), toUploadPages.map { it.id })

        val toUploadImages = computeImagesToUpload("a", listOf("keep.png", "new.png", "new.png"), setOf(keepImg.name))
        assertEquals(listOf("new.png"), toUploadImages)

        val orphans = computeOrphanBlobsToDelete(m, listOf(p0Blob, staleBlob), listOf(keepImg, staleImg), listOf(file))
        assertEquals(setOf("bs", "is", file.id), orphans.map { it.id }.toSet())
    }

    @Test fun selectCanonicalRemoteNotebookHandlesMigrationAndDuplicates() {
        val manifest1 = RemoteDriveItem("m1", "a.manifest.gz", "application/gzip", null, 20, false, "a", DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST)
        val manifest2 = manifest1.copy(id = "m2")
        val v1b = file.copy(id = "v1b")

        val migrated = selectCanonicalRemoteNotebook(listOf(file, manifest1))
        assertEquals(manifest1, migrated.primary)
        assertEquals(listOf(file), migrated.supersededV1)
        assertFalse(migrated.hasDuplicateConflict)

        assertTrue(selectCanonicalRemoteNotebook(listOf(manifest1, manifest2)).hasDuplicateConflict)
        assertTrue(selectCanonicalRemoteNotebook(listOf(file, v1b)).hasDuplicateConflict)
        assertEquals(file, selectCanonicalRemoteNotebook(listOf(file)).primary)
    }

    private fun sampleStroke(id: String = "s1") = InkStroke(
        id = id,
        toolType = ToolType.BALLPOINT,
        colorArgb = 0xFF1E293B,
        strokeWidth = 3f,
        points = listOf(StrokePoint(10f, 10f, 0.5f, 1L), StrokePoint(30f, 30f, 0.5f, 2L))
    )

    private fun toSparseManifest(bundle: NotebookExportBundle, images: List<String> = emptyList()): NotebookManifestV2 {
        val entries = bundle.pages.map { p ->
            val hash = NotebookFingerprint.pageHash(p)
            PageManifestEntry(
                id = p.id,
                pageIndex = p.pageIndex,
                widthPt = p.widthPt,
                heightPt = p.heightPt,
                template = p.template,
                paperColorHex = p.paperColorHex,
                pdfPageIndex = p.pdfPageIndex,
                pdfFileName = p.pdfFileName,
                bookmarkLabel = p.bookmarkLabel,
                bookmarkColorHex = p.bookmarkColorHex,
                updatedAt = p.updatedAt,
                pageHash = hash,
                pageBlobName = if (p.content.isEmpty) null else NotebookFingerprint.pageBlobName(bundle.id, p.id, hash),
                contentHash = NotebookFingerprint.pageContentHash(p)
            )
        }
        return toManifest(bundle, images).copy(pages = entries)
    }

    @Test fun sparseManifestSkipsBlankPageUploadsAndCleansClearedBlobs() {
        val drawnBundle = original.copy(
            pages = listOf(
                pages[0].copy(content = PageContent(strokes = listOf(sampleStroke()))),
                pages[1] // blank
            )
        )
        val sparse = toSparseManifest(drawnBundle)
        assertNotNull(sparse.pages[0].pageBlobName)
        assertNull(sparse.pages[1].pageBlobName)
        assertFalse(sparse.pages[0].isSparseEmpty())
        assertTrue(sparse.pages[1].isSparseEmpty())

        assertEquals(listOf("page0"), computePagesToUpload(sparse, emptySet()).map { it.id })

        // Clearing page 0 back to blank removes its blob from the manifest and marks the remote blob as orphan
        val oldRemoteBlob = RemoteDriveItem(
            "old0", sparse.pages[0].pageBlobName!!, "application/gzip", null, 1, false, "a",
            DriveSyncPlanner.KIND_NOTEBOOK_PAGE
        )
        val clearedManifest = toSparseManifest(original)
        assertEquals(emptyList<PageManifestEntry>(), computePagesToUpload(clearedManifest, emptySet()))
        val orphans = computeOrphanBlobsToDelete(clearedManifest, listOf(oldRemoteBlob), emptyList(), emptyList())
        assertEquals(listOf("old0"), orphans.map { it.id })
    }

    @Test fun blankPageMetadataEditUpdatesHashWithoutRequiringBlobUpload() {
        val ruledManifest = toSparseManifest(original)
        val gridBundle = original.copy(pages = listOf(pages[0].copy(template = "GRID"), pages[1]))
        val gridManifest = toSparseManifest(gridBundle)

        val p0Ruled = ruledManifest.pages[0]
        val p0Grid = gridManifest.pages[0]
        assertNotEquals(p0Ruled.pageHash, p0Grid.pageHash)
        assertTrue(p0Ruled.isSparseEmpty())
        assertTrue(p0Grid.isSparseEmpty())
        assertEquals(NotebookFingerprint.emptyPageHash(p0Ruled), p0Ruled.pageHash)
        assertEquals(NotebookFingerprint.emptyPageHash(p0Grid), p0Grid.pageHash)
        assertNull(p0Grid.pageBlobName)
        assertTrue(computePagesToUpload(gridManifest, emptySet()).isEmpty())
    }

    @Test fun manifestJsonHandlesNullOmittedAndNonNullPageBlobName() {
        val mixed = original.copy(
            pages = listOf(
                pages[0].copy(content = PageContent(strokes = listOf(sampleStroke()))),
                pages[1]
            )
        )
        val manifest = toSparseManifest(mixed)
        val encoded = PageContentSerializer.json.encodeToString(manifest)
        val decoded = PageContentSerializer.json.decodeFromString<NotebookManifestV2>(encoded)
        assertEquals(manifest.pages[0].pageBlobName, decoded.pages[0].pageBlobName)
        assertNull(decoded.pages[1].pageBlobName)

        // Legacy or compact JSON with omitted pageBlobName key
        val omittedJson = encoded.replace("\"pageBlobName\":null,", "").replace(",\"pageBlobName\":null", "")
        val decodedOmitted = PageContentSerializer.json.decodeFromString<NotebookManifestV2>(omittedJson)
        assertNull(decodedOmitted.pages[1].pageBlobName)
        assertEquals(manifest.pages[0].pageBlobName, decodedOmitted.pages[0].pageBlobName)
    }

    @Test fun mergeManifestsSupportsSparseAndNonBlankPages() {
        val drawnLeft = original.copy(
            pages = listOf(pages[0].copy(content = PageContent(strokes = listOf(sampleStroke()))), pages[1])
        )
        val metaRight = original.copy(
            pages = listOf(pages[0], pages[1].copy(template = "DOT_GRID"))
        )
        val mLeft = toSparseManifest(drawnLeft)
        val mRight = toSparseManifest(metaRight)
        val merged = mergeManifests(base, mLeft, mRight)!!

        assertEquals(mLeft.pages[0].pageBlobName, merged.pages.first { it.id == "page0" }.pageBlobName)
        assertNull(merged.pages.first { it.id == "page1" }.pageBlobName)
        assertEquals("DOT_GRID", merged.pages.first { it.id == "page1" }.template)
    }

    @Test fun remoteRevisionPrefersMd5ChecksumOverVersionBump() {
        val v8 = RemoteDriveItem(
            id = "m1",
            name = "nb.manifest.gz",
            mimeType = "application/gzip",
            parentId = null,
            modifiedTimeMs = 1_000L,
            trashed = false,
            noteItId = "a",
            itemKind = DriveSyncPlanner.KIND_NOTEBOOK_MANIFEST,
            version = "8",
            md5Checksum = "abc123"
        )
        val v9SameMd5 = v8.copy(version = "9", modifiedTimeMs = 2_000L)
        val v9NewMd5 = v8.copy(version = "9", md5Checksum = "def456")

        val localV8 = synced.copy(driveFileId = v8.id, remoteRevision = v8.revision, lastSyncedAt = v8.modifiedTimeMs)

        assertEquals(v8.revision, v9SameMd5.revision)
        assertEquals(ContentAction.SKIP, DriveSyncPlanner.contentAction(localV8, v9SameMd5, NotebookState.ACTIVE))

        assertNotEquals(v8.revision, v9NewMd5.revision)
        assertEquals(ContentAction.DOWNLOAD, DriveSyncPlanner.contentAction(localV8, v9NewMd5, NotebookState.ACTIVE))

        val noMd5V8 = v8.copy(md5Checksum = null, version = "8")
        val noMd5V9 = v8.copy(md5Checksum = null, version = "9")
        assertNotEquals(noMd5V8.revision, noMd5V9.revision)
        val noMd5NoVerA = v8.copy(md5Checksum = null, version = null, modifiedTimeMs = 100L)
        val noMd5NoVerB = v8.copy(md5Checksum = null, version = null, modifiedTimeMs = 200L)
        assertNotEquals(noMd5NoVerA.revision, noMd5NoVerB.revision)
    }

    @Test fun pageHashesMatchesIndividualPageHashAndPageContentHash() {
        val cases = listOf(
            pages[0].copy(pageIndex = 0),
            pages[1].copy(pageIndex = 489),
            pages[0].copy(pageIndex = 489, content = PageContent(strokes = listOf(sampleStroke()))),
            pages[0].copy(id = "page\"with\\special:chars", pageIndex = 12, content = PageContent(strokes = listOf(sampleStroke())))
        )
        for (bundle in cases) {
            assertEquals(
                NotebookFingerprint.pageHash(bundle) to NotebookFingerprint.pageContentHash(bundle),
                NotebookFingerprint.pageHashes(bundle)
            )
        }
    }

    @Test fun sortNotebookIdsLightFirstOrdersSmallNotebooksBeforePdfsAndLargeBooks() {
        fun nb(id: String, pageCount: Int, pdfFileName: String? = null) = NotebookEntity(
            id = id,
            title = id,
            folderId = null,
            coverColorHex = "#000000",
            pageCount = pageCount,
            pdfFileName = pdfFileName
        )
        val localById = mapOf(
            "big-notes" to nb("big-notes", pageCount = 120),
            "small-pdf" to nb("small-pdf", pageCount = 3, pdfFileName = "a.pdf"),
            "tiny-notes" to nb("tiny-notes", pageCount = 4),
            "medium-notes" to nb("medium-notes", pageCount = 15),
            "inserted-pdf" to nb("inserted-pdf", pageCount = 8)
        )
        val ids = listOf("big-notes", "remote-pdf", "small-pdf", "remote-notes", "medium-notes", "inserted-pdf", "tiny-notes")
        val sorted = sortNotebookIdsLightFirst(ids, localById, remotePdfNotebookIds = setOf("inserted-pdf", "remote-pdf"))

        assertEquals(
            listOf("tiny-notes", "medium-notes", "remote-notes", "remote-pdf", "small-pdf", "inserted-pdf", "big-notes"),
            sorted
        )
    }
}
