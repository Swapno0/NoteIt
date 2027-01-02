package com.noteit.app

import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.preferences.LibraryPreferences
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.documents.DocumentMarkdownExporter
import com.noteit.app.documents.DocumentPdfExporter
import com.noteit.app.documents.DocumentSaveQueue
import com.noteit.app.documents.DocumentStore
import com.noteit.app.documents.DocumentSyncUndoLogic
import com.noteit.app.documents.TextBlock
import com.noteit.app.documents.TextBlockKind
import com.noteit.app.documents.TextDocument
import com.noteit.app.model.FolderOrder
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.SyncStatus
import com.noteit.app.pdf.PdfImportResult
import com.noteit.app.pdf.runWithStagedFileCleanup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Phase1CSafetyTest {

    @Test
    fun shouldEnqueueSaveOnLeave_enqueuesPendingEvenWithoutSuppressingRecording() {
        assertTrue(
            DocumentSyncUndoLogic.shouldEnqueueSaveOnLeave(
                hasDocument = true,
                hasPendingLocalEdits = true,
                dirtyGeneration = 3L,
                lastSavedGeneration = 1L,
                lastEnqueuedSaveGeneration = 2L
            )
        )
        assertFalse(
            DocumentSyncUndoLogic.shouldEnqueueSaveOnLeave(
                hasDocument = false,
                hasPendingLocalEdits = true,
                dirtyGeneration = 3L,
                lastSavedGeneration = 1L,
                lastEnqueuedSaveGeneration = 1L
            )
        )
        assertFalse(
            DocumentSyncUndoLogic.shouldEnqueueSaveOnLeave(
                hasDocument = true,
                hasPendingLocalEdits = false,
                dirtyGeneration = 3L,
                lastSavedGeneration = 1L,
                lastEnqueuedSaveGeneration = 1L
            )
        )
        assertFalse(
            DocumentSyncUndoLogic.shouldEnqueueSaveOnLeave(
                hasDocument = true,
                hasPendingLocalEdits = true,
                dirtyGeneration = 2L,
                lastSavedGeneration = 1L,
                lastEnqueuedSaveGeneration = 2L
            )
        )
        assertFalse(
            DocumentSyncUndoLogic.shouldEnqueueSaveOnLeave(
                hasDocument = true,
                hasPendingLocalEdits = true,
                dirtyGeneration = 2L,
                lastSavedGeneration = 2L,
                lastEnqueuedSaveGeneration = 1L
            )
        )
    }

    @Test
    fun documentSaveQueue_serializesEnqueueAndExecuteInFifoOrderAndRecoversFromError() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val queue = DocumentSaveQueue(scope)
                val order = mutableListOf<String>()
                val gate = CompletableDeferred<Unit>()
                val enqueue1Started = CompletableDeferred<Unit>()
                val errors = mutableListOf<String>()

                queue.enqueue(onError = { errors.add(it.message ?: "err") }) {
                    enqueue1Started.complete(Unit)
                    gate.await()
                    delay(25)
                    order.add("enqueue-1")
                }
                enqueue1Started.await()
                val directDeferred = async {
                    queue.executeSerialized {
                        order.add("direct-2")
                        42
                    }
                }
                // Let executeSerialized chain behind enqueue-1 before enqueue-3 is appended.
                delay(20)
                queue.enqueue(onError = { errors.add(it.message ?: "err") }) {
                    order.add("enqueue-3")
                }
                gate.complete(Unit)
                assertEquals(42, directDeferred.await())
                queue.flush()
                assertEquals(listOf("enqueue-1", "direct-2", "enqueue-3"), order)
                assertTrue(errors.isEmpty())

                // Verify exceptions in executeSerialized propagate without stalling future queued writes
                var failed = false
                try {
                    queue.executeSerialized<Unit> {
                        order.add("direct-boom")
                        throw IllegalStateException("disk full")
                    }
                } catch (e: IllegalStateException) {
                    failed = e.message == "disk full"
                }
                assertTrue(failed)

                queue.enqueue(onError = { errors.add(it.message ?: "err") }) {
                    order.add("enqueue-after-boom")
                }
                queue.flush()
                assertEquals(
                    listOf("enqueue-1", "direct-2", "enqueue-3", "direct-boom", "enqueue-after-boom"),
                    order
                )
                assertTrue(errors.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun prepareBlocksForExportAndRenderMarkdown_preserveCollapsedToggleChildrenAndDropTables() {
        val doc = TextDocument(
            title = "Toggle Export",
            blocks = listOf(
                TextBlock(id = "toggle-1", kind = TextBlockKind.TOGGLE, text = "Outer", collapsed = true),
                TextBlock(id = "child-1", kind = TextBlockKind.TEXT, text = "Outer child", depth = 1),
                TextBlock(id = "toggle-2", kind = TextBlockKind.TOGGLE, text = "Inner", depth = 1, collapsed = true),
                TextBlock(id = "child-2", kind = TextBlockKind.BULLET, text = "Inner leaf", depth = 2),
                TextBlock(id = "legacy-table", kind = TextBlockKind.TABLE),
                TextBlock(id = "after", kind = TextBlockKind.TEXT, text = "After toggle"),
                TextBlock(id = "trailing-blank", kind = TextBlockKind.TEXT, text = "")
            )
        )

        val prepared = DocumentPdfExporter.prepareBlocksForExport(doc.blocks)
        assertEquals(
            listOf("toggle-1", "child-1", "toggle-2", "child-2", "after"),
            prepared.map { it.id }
        )

        val md = DocumentMarkdownExporter.renderMarkdown(doc)
        assertTrue(md.contains("Outer"))
        assertTrue(md.contains("Outer child"))
        assertTrue(md.contains("Inner"))
        assertTrue(md.contains("Inner leaf"))
        assertTrue(md.contains("After toggle"))
    }

    @Test
    fun cleanupStaleRecordingsInDir_deletesOnlyOldRecordingFiles() {
        val tempDir = Files.createTempDirectory("noteit-recordings").toFile()
        try {
            val now = 1_000_000_000L
            val maxAge = 10L * 60L * 1000L

            val oldRec = File(tempDir, "old.recording").apply {
                writeText("stale")
                setLastModified(now - maxAge - 5_000L)
            }
            val recentRec = File(tempDir, "recent.recording").apply {
                writeText("active")
                setLastModified(now - 60_000L)
            }
            val finalized = File(tempDir, "old.m4a").apply {
                writeText("audio")
                setLastModified(now - maxAge - 60_000L)
            }

            val deleted = DocumentStore.cleanupStaleRecordingsInDir(tempDir, nowMs = now, maxAgeMs = maxAge)
            assertEquals(1, deleted)
            assertFalse(oldRec.exists())
            assertTrue(recentRec.exists())
            assertTrue(finalized.exists())

            assertEquals(0, DocumentStore.cleanupStaleRecordingsInDir(File(tempDir, "missing"), nowMs = now, maxAgeMs = maxAge))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun selectNotebooksToReparentOnFolderDelete_excludesPendingDeleteTrashedRecoveryAndOtherFolders() {
        fun nb(id: String, folderId: String?, deleted: Boolean = false, status: String = SyncStatus.SYNCED.name) =
            NotebookEntity(
                id = id,
                title = id,
                folderId = folderId,
                isDeleted = deleted,
                syncStatus = status,
                createdAt = 1L,
                updatedAt = 1L,
                lastOpenedAt = 1L
            )

        val candidates = listOf(
            nb("active-in-folder", "f1", deleted = false, status = SyncStatus.SYNCED.name),
            nb("dirty-in-folder", "f1", deleted = false, status = SyncStatus.DIRTY.name),
            nb("pending-delete", "f1", deleted = true, status = SyncStatus.PENDING_DELETE.name),
            nb("pending-delete-flag-mismatch", "f1", deleted = false, status = SyncStatus.PENDING_DELETE.name),
            nb("trashed", "f1", deleted = true, status = SyncStatus.SYNCED.name),
            nb("recovery", "f1", deleted = false, status = NoteRepository.RECOVERY),
            nb("other-folder", "f2", deleted = false, status = SyncStatus.SYNCED.name),
            nb("root", null, deleted = false, status = SyncStatus.SYNCED.name)
        )

        val result = NoteRepository.selectNotebooksToReparentOnFolderDelete(candidates, "f1")
        assertEquals(listOf("active-in-folder", "dirty-in-folder"), result.map { it.id })
    }

    @Test
    fun decodeFolderOrders_handlesNullBlankCorruptAndValidJson() {
        assertEquals(emptyList<FolderOrder>(), LibraryPreferences.decodeFolderOrders(null))
        assertEquals(emptyList<FolderOrder>(), LibraryPreferences.decodeFolderOrders("   "))
        assertEquals(emptyList<FolderOrder>(), LibraryPreferences.decodeFolderOrders("{corrupt json"))
        assertEquals(emptyList<FolderOrder>(), LibraryPreferences.decodeFolderOrders("[{\"bad\":true}]"))

        val valid = listOf(FolderOrder(parentId = null, ids = listOf("a", "b"), updatedAt = 100L))
        val encoded = PageContentSerializer.json.encodeToString(valid)
        assertEquals(valid, LibraryPreferences.decodeFolderOrders(encoded))
    }

    @Test
    fun computeReplacedExternalPageFiles_protectsRetainedFilesAndInvalidatesChangedPages() {
        fun page(id: String, idx: Int, ref: String) = PageEntity(
            id = id,
            notebookId = "nb1",
            pageIndex = idx,
            contentJson = ref,
            updatedAt = 1L
        )

        val prev = listOf(
            page("p-unchanged", 0, "@file:keep.nbin.gz?v=1"),
            page("p-replaced", 1, "@file:old.nbin.gz?v=1"),
            page("p-version-bump", 2, "@file:same.nbin.gz?v=1"),
            page("p-deleted", 3, "@file:removed.nbin.gz?v=1"),
            page("p-inline", 4, "{\"strokes\":[]}")
        )
        val next = listOf(
            page("p-unchanged", 0, "@file:keep.nbin.gz?v=1"),
            page("p-replaced", 1, "@file:new.nbin.gz?v=2"),
            page("p-version-bump", 2, "@file:same.nbin.gz?v=2"),
            page("p-added", 3, "@file:added.nbin.gz?v=1"),
            page("p-inline", 4, "{\"strokes\":[1]}")
        )

        val (toDelete, toInvalidate) = NoteRepository.computeReplacedExternalPageFiles(prev, next)
        assertEquals(
            listOf("@file:old.nbin.gz?v=1", "@file:removed.nbin.gz?v=1"),
            toDelete
        )
        assertEquals(
            setOf("p-replaced", "p-version-bump", "p-deleted", "p-added", "p-inline"),
            toInvalidate
        )
    }

    @Test
    fun clonedImageExtension_preservesKnownExtensionsAndFallsBackToPng() {
        assertEquals("jpg", NoteRepository.clonedImageExtension("photo.jpg"))
        assertEquals("jpg", NoteRepository.clonedImageExtension("PHOTO.JPG"))
        assertEquals("jpeg", NoteRepository.clonedImageExtension("scan.jpeg"))
        assertEquals("webp", NoteRepository.clonedImageExtension("sticker.webp"))
        assertEquals("png", NoteRepository.clonedImageExtension("drawing.png"))
        assertEquals("png", NoteRepository.clonedImageExtension("mystery.bin"))
        assertEquals("png", NoteRepository.clonedImageExtension("noextension"))
    }

    @Test
    fun runWithStagedFileCleanup_deletesFileOnFailureThrowAndCancelButKeepsOnSuccess() {
        val tempDir = Files.createTempDirectory("noteit-pdf-stage").toFile()
        try {
            val fSuccess = File(tempDir, "ok.pdf").apply { writeText("pdf") }
            val resSuccess = runWithStagedFileCleanup(fSuccess) { PdfImportResult.Success("done") }
            assertEquals(PdfImportResult.Success("done"), resSuccess)
            assertTrue(fSuccess.exists())

            val fFail = File(tempDir, "fail.pdf").apply { writeText("pdf") }
            val resFail = runWithStagedFileCleanup(fFail) { PdfImportResult.Failure("encrypted") }
            assertEquals(PdfImportResult.Failure("encrypted"), resFail)
            assertFalse(fFail.exists())

            val fThrow = File(tempDir, "throw.pdf").apply { writeText("pdf") }
            val resThrow = runWithStagedFileCleanup<String>(fThrow, fallbackError = "fallback") {
                throw IllegalStateException("db transaction failed")
            }
            assertEquals(PdfImportResult.Failure("db transaction failed"), resThrow)
            assertFalse(fThrow.exists())

            val fCancel = File(tempDir, "cancel.pdf").apply { writeText("pdf") }
            var cancelled = false
            try {
                runWithStagedFileCleanup<String>(fCancel) { throw CancellationException("cancelled") }
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            assertFalse(fCancel.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
