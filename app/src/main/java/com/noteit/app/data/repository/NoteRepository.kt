package com.noteit.app.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.withTransaction
import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.data.local.NotebookBase
import com.noteit.app.sync.NotebookHistory
import com.noteit.app.sync.NotebookState
import com.noteit.app.sync.SyncHistoryArchivePayload
import com.noteit.app.sync.SyncMetadataStore
import com.noteit.app.sync.dirty
import kotlinx.coroutines.Job
import com.noteit.app.data.local.FolderEntity
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.local.PageEntity
import com.noteit.app.data.local.PenPresetEntity
import com.noteit.app.data.local.SyncedBlockEntity
import com.noteit.app.model.CanvasBlock
import com.noteit.app.model.CanvasImage
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.NotionPageTemplate
import com.noteit.app.model.NotionTemplates
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PageSizes
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.SyncedBlockPayload
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.ToolType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// Reuse a live editor's immutable snapshot only when Room reports that exact write.
// Keep one entry, without pinning either the ink or the serialized page in memory.
internal class RecentPageWrite(
    private val notebookId: String,
    private val pageId: String,
    private val updatedAt: Long,
    stored: String,
    content: PageContent
) {
    private val stored = WeakReference(stored)
    private val content = WeakReference(content)

    fun matchingContent(page: PageEntity): PageContent? =
        if (page.id == pageId && page.notebookId == notebookId && page.updatedAt == updatedAt &&
            page.contentJson == stored.get()
        ) content.get() else null
}

internal class PageSaveRevisionGuard {
    private val persistedRevisions = ConcurrentHashMap<String, Long>()

    fun shouldSkip(pageId: String, revision: Long?): Boolean {
        if (revision == null) return false
        val last = persistedRevisions[pageId]
        return last != null && revision <= last
    }

    fun recordPersisted(pageId: String, revision: Long?) {
        if (revision == null) return
        persistedRevisions.compute(pageId) { _, prev ->
            if (prev == null || revision > prev) revision else prev
        }
    }

    fun clear(pageId: String) {
        persistedRevisions.remove(pageId)
    }
}

class NoteRepository(
    private val context: Context,
    private val db: NoteItDatabase,
    private val syncMeta: SyncMetadataStore? = null
) {
    private val folderDao = db.folderDao()
    private val notebookDao = db.notebookDao()
    private val pageDao = db.pageDao()
    private val penPresetDao = db.penPresetDao()
    private val syncedBlockDao = db.syncedBlockDao()
    private val persistScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            android.util.Log.e("NoteRepository", "Detached persist error", t)
        }
    )
    private val externalizeMutex = Mutex()
    private val pageSaveMutexes = ConcurrentHashMap<String, Mutex>()
    private val saveRevisionGuard = PageSaveRevisionGuard()
    private fun pageMutex(pageId: String): Mutex = pageSaveMutexes.computeIfAbsent(pageId) { Mutex() }

    var onLocalDataChanged: (() -> Unit)? = null
    var onFolderDeleted: (suspend (String) -> Unit)? = null

    internal fun notifyChanged() {
        onLocalDataChanged?.invoke()
    }

    val pdfDir: File get() = File(context.filesDir, "pdfs").apply { mkdirs() }
    val imageDir: File get() = File(context.filesDir, "images").apply { mkdirs() }
    val thumbnailDir: File get() = File(context.filesDir, "thumbnails").apply { mkdirs() }

    fun observeFolders(): Flow<List<FolderEntity>> = folderDao.observeAllActive()
    fun observeNotebooks(): Flow<List<NotebookEntity>> = notebookDao.observeAllActive()
    fun observeLibraryNotebooks(): Flow<List<NotebookEntity>> = notebookDao.observeLibraryActive()
    fun observeTrash(): Flow<List<NotebookEntity>> = notebookDao.observeTrash()
    fun observeLibraryTrash(): Flow<List<NotebookEntity>> = notebookDao.observeLibraryTrash()
    fun observeNotebook(id: String): Flow<NotebookEntity?> = notebookDao.observeById(id)
    fun observePages(notebookId: String): Flow<List<PageEntity>> = pageDao.observePages(notebookId)
    fun observePenPresets(): Flow<List<PenPresetEntity>> = penPresetDao.observeAll()

    suspend fun getAllFoldersIncludingDeleted(): List<FolderEntity> = folderDao.getAllIncludingDeleted()
    suspend fun getAllNotebooksIncludingDeleted(): List<NotebookEntity> = notebookDao.getAllIncludingDeleted()
    suspend fun getFolderById(id: String): FolderEntity? = folderDao.getById(id)
    suspend fun getNotebookById(id: String): NotebookEntity? = notebookDao.getById(id)
    suspend fun getPages(notebookId: String): List<PageEntity> = pageDao.getPages(notebookId)

    suspend fun createFolder(
        name: String,
        parentFolderId: String? = null,
        colorHex: String = "#4F46E5"
    ): FolderEntity {
        val now = System.currentTimeMillis()
        val folder = FolderEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { "Untitled Folder" },
            parentFolderId = parentFolderId,
            colorHex = colorHex,
            syncStatus = SyncStatus.DIRTY.name,
            createdAt = now,
            updatedAt = now
        )
        db.withTransaction {
            folderDao.upsert(folder)
            syncMeta?.markFoldersDirty()
        }
        notifyChanged()
        return folder
    }

    suspend fun updateFolderAppearance(id: String, name: String, color: String) {
        db.withTransaction {
            folderDao.setAppearance(id, name, color, SyncStatus.DIRTY.name, System.currentTimeMillis())
            syncMeta?.markFoldersDirty()
        }
        notifyChanged()
    }

    suspend fun updateNotebookAppearance(id: String, name: String, color: String) {
        notebookDao.setAppearance(id, name, color, SyncStatus.DIRTY.name, System.currentTimeMillis())
        notifyChanged()
    }

    // A null label removes the bookmark. An empty label uses the current page number.
    fun setBookmark(notebookId: String, pageId: String, label: String?, color: String?) = persistScope.launch {
        val changed = db.withTransaction {
            val now = System.currentTimeMillis()
            val affected = pageDao.setBookmark(notebookId, pageId, label?.trim(), color?.takeIf { label != null }, now)
            if (affected > 0) notebookDao.markDirty(notebookId, SyncStatus.DIRTY.name, now)
            affected > 0
        }
        if (changed) notifyChanged()
    }

    suspend fun moveFolderToFolder(folderId: String, targetParentId: String?): Boolean {
        val result = db.withTransaction {
            val allFolders = folderDao.getAllActive()
            val folder = allFolders.firstOrNull { it.id == folderId } ?: return@withTransaction null
            if (!canMoveFolder(folderId, targetParentId, allFolders)) return@withTransaction null
            if (folder.parentFolderId == targetParentId) return@withTransaction false
            folderDao.update(
                folder.copy(
                    parentFolderId = targetParentId,
                    syncStatus = SyncStatus.DIRTY.name,
                    updatedAt = System.currentTimeMillis()
                )
            )
            syncMeta?.markFoldersDirty()
            true
        } ?: return false
        if (result) notifyChanged()
        return true
    }

    suspend fun deleteFolder(id: String) {
        db.withTransaction {
            val target = folderDao.getById(id)
            val now = maxOf(
                System.currentTimeMillis(),
                (target?.updatedAt ?: 0L) + 1L,
                (target?.lastSyncedAt ?: 0L) + 1L
            )
            // Move active child notebooks to root safely before soft-deleting folder
            val notebooks = selectNotebooksToReparentOnFolderDelete(notebookDao.getAllActive(), id)
            notebooks.forEach {
                notebookDao.moveToFolder(it.id, null, SyncStatus.DIRTY.name, now)
            }
            val childFolders = folderDao.getAllActive().filter { it.parentFolderId == id }
            childFolders.forEach {
                folderDao.update(it.copy(parentFolderId = null, syncStatus = SyncStatus.DIRTY.name, updatedAt = now))
            }
            val childDatabases = db.userDatabaseDao().getAllActive().filter { it.folderId == id }
            db.userDatabaseDao().moveChildrenToRoot(id, SyncStatus.DIRTY.name, now)
            childDatabases.forEach { childDb ->
                syncMeta?.bumpDatabaseMetaUpdatedAt(childDb.id, now)
            }
            folderDao.markDeleted(id, SyncStatus.DIRTY.name, now)
            syncMeta?.markFoldersDirty()
        }
        onFolderDeleted?.invoke(id)
        notifyChanged()
    }

    suspend fun importLegacyDocumentFolders(folders: List<FolderEntity>): Int {
        if (folders.isEmpty()) return 0
        val inserted = db.withTransaction {
            val existingIds = folderDao.getAllIncludingDeleted().mapTo(HashSet()) { it.id }
            val candidates = folders.filter { !it.isDeleted && it.id !in existingIds }
            if (candidates.isEmpty()) return@withTransaction 0
            val candidateIds = candidates.mapTo(HashSet()) { it.id }
            val validIds = existingIds + candidateIds
            val sanitized = candidates.map { folder ->
                val safeParent = folder.parentFolderId?.takeIf { it in validIds && it != folder.id }
                if (safeParent == folder.parentFolderId) folder else folder.copy(parentFolderId = safeParent)
            }
            val ordered = com.noteit.app.model.FolderTreeSanitizer.topologicalParentFirst(
                sanitized,
                idOf = { it.id },
                parentIdOf = { it.parentFolderId },
                tieBreaker = compareBy { it.name.lowercase() }
            )
            val now = System.currentTimeMillis()
            ordered.forEach { folder ->
                folderDao.upsert(
                    folder.copy(
                        isDeleted = false,
                        driveFolderId = null,
                        syncStatus = SyncStatus.DIRTY.name,
                        createdAt = folder.createdAt.takeIf { it > 0L } ?: now,
                        updatedAt = folder.updatedAt.takeIf { it > 0L } ?: now
                    )
                )
            }
            syncMeta?.markFoldersDirty()
            ordered.size
        }
        if (inserted > 0) notifyChanged()
        return inserted
    }

    internal suspend fun createNotebookInTransaction(
        title: String,
        folderId: String? = null,
        coverColorHex: String = "#4F46E5",
        coverStyle: CoverStyle = CoverStyle.MINIMAL,
        template: PaperTemplate = PaperTemplate.RULED,
        paperColorHex: String = "#FFFFFF",
        widthPt: Float = PageSizes.A4_WIDTH,
        heightPt: Float = PageSizes.A4_HEIGHT,
        initialPageCount: Int = 1,
        notionStarter: NotionPageTemplate? = null,
        isDatabaseNotebook: Boolean = false
    ): NotebookEntity {
        val now = System.currentTimeMillis()
        val notebookId = UUID.randomUUID().toString()
        val count = initialPageCount.coerceAtLeast(1)
        val effectivePaperHex = notionStarter?.paperColorHex ?: paperColorHex
        val effectiveTemplate = if (notionStarter != null) PaperTemplate.BLANK else template
        val notebook = NotebookEntity(
            id = notebookId,
            title = title.trim().ifEmpty { "Untitled Note" },
            folderId = if (isDatabaseNotebook) null else folderId,
            coverColorHex = coverColorHex,
            coverStyle = coverStyle.name,
            defaultTemplate = effectiveTemplate.name,
            defaultPaperColorHex = effectivePaperHex,
            pageCount = count,
            isDatabaseNotebook = isDatabaseNotebook,
            syncStatus = SyncStatus.DIRTY.name,
            createdAt = now,
            updatedAt = now,
            lastOpenedAt = now
        )
        notebookDao.upsert(notebook)
        val starterJson = notionStarter?.let {
            PageContentSerializer.encode(NotionTemplates.createTemplateContent(it))
        }
        val pages = (0 until count).map { idx ->
            PageEntity(
                id = UUID.randomUUID().toString(),
                notebookId = notebookId,
                pageIndex = idx,
                widthPt = widthPt,
                heightPt = heightPt,
                template = effectiveTemplate.name,
                paperColorHex = effectivePaperHex,
                contentJson = if (idx == 0 && starterJson != null) starterJson else "",
                updatedAt = now
            )
        }
        pageDao.upsertAll(pages)
        return notebook
    }

    suspend fun createNotebook(
        title: String,
        folderId: String? = null,
        coverColorHex: String = "#4F46E5",
        coverStyle: CoverStyle = CoverStyle.MINIMAL,
        template: PaperTemplate = PaperTemplate.RULED,
        paperColorHex: String = "#FFFFFF",
        widthPt: Float = PageSizes.A4_WIDTH,
        heightPt: Float = PageSizes.A4_HEIGHT,
        initialPageCount: Int = 1,
        notionStarter: NotionPageTemplate? = null,
        isDatabaseNotebook: Boolean = false
    ): NotebookEntity {
        val notebook = db.withTransaction {
            createNotebookInTransaction(
                title = title,
                folderId = folderId,
                coverColorHex = coverColorHex,
                coverStyle = coverStyle,
                template = template,
                paperColorHex = paperColorHex,
                widthPt = widthPt,
                heightPt = heightPt,
                initialPageCount = initialPageCount,
                notionStarter = notionStarter,
                isDatabaseNotebook = isDatabaseNotebook
            )
        }
        if (!isDatabaseNotebook) {
            notifyChanged()
        }
        return notebook
    }

    suspend fun duplicateNotebook(notebookId: String): NotebookEntity? = withContext(Dispatchers.IO) {
        db.withTransaction { copyNotebook(notebookId, null) }.also { if (it != null) notifyChanged() }
    }

    private suspend fun copyNotebook(notebookId: String, title: String?, recovery: Boolean = false): NotebookEntity? {
        val src = notebookDao.getById(notebookId) ?: return null
        val srcPages = pageDao.getPages(notebookId)
        val now = System.currentTimeMillis()
        val newId = UUID.randomUUID().toString()
        val copiedPdfFiles = mutableListOf<File>()
        val copiedPageRefs = mutableListOf<String>()
        try {
            val newPdfName = if (src.pdfFileName != null) {
                val srcFile = File(pdfDir, src.pdfFileName)
                if (srcFile.exists()) {
                    val targetName = "$newId.pdf"
                    val targetFile = File(pdfDir, targetName)
                    srcFile.copyTo(targetFile, overwrite = true)
                    copiedPdfFiles.add(targetFile)
                    targetName
                } else null
            } else null

            val pagePdfMap = mutableMapOf<String, String>()
            srcPages.mapNotNull { it.pdfFileName }.distinct().forEach { origName ->
                if (origName == src.pdfFileName && newPdfName != null) {
                    pagePdfMap[origName] = newPdfName
                } else {
                    val srcFile = File(pdfDir, origName)
                    if (srcFile.exists()) {
                        val targetName = "${newId}_pdf_${UUID.randomUUID()}.pdf"
                        val targetFile = File(pdfDir, targetName)
                        srcFile.copyTo(targetFile, overwrite = true)
                        copiedPdfFiles.add(targetFile)
                        pagePdfMap[origName] = targetName
                    }
                }
            }

            if (title != null) {
                check(src.pdfFileName == null || newPdfName != null) { "Missing source PDF. Original kept." }
                check(srcPages.all { it.pdfFileName == null || it.pdfFileName in pagePdfMap }) { "Missing inserted PDF. Original kept." }
            }
            val copy = src.copy(
                id = newId,
                title = title ?: "${src.title} (Copy)",
                isDeleted = recovery,
                isDatabaseNotebook = if (title != null) false else src.isDatabaseNotebook,
                thumbnailPath = null,
                localRevision = 0,
                remoteRevision = null,
                pdfFileName = newPdfName,
                driveFileId = null,
                drivePdfFileId = null,
                driveSourcePdfFileId = null,
                syncStatus = if (recovery) RECOVERY else SyncStatus.DIRTY.name,
                createdAt = now,
                updatedAt = now,
                lastOpenedAt = now,
                lastSyncedAt = 0L
            )
            notebookDao.upsert(copy)
            pageDao.upsertAll(
                srcPages.map { p ->
                    val newPageId = UUID.randomUUID().toString()
                    val clonedRef = PageContentStorage.cloneExternalIfNeeded(p.contentJson, newPageId).also {
                        check(it.isNotEmpty() || p.contentJson.isEmpty()) { "Could not copy page. Original kept." }
                    }
                    if (PageContentStorage.isExternalRef(clonedRef)) {
                        copiedPageRefs.add(clonedRef)
                    }
                    p.copy(
                        id = newPageId,
                        notebookId = newId,
                        pdfFileName = p.pdfFileName?.let { pagePdfMap[it] },
                        contentJson = clonedRef,
                        updatedAt = now
                    )
                }
            )
            return copy
        } catch (t: Throwable) {
            copiedPdfFiles.forEach { runCatching { it.delete() } }
            copiedPageRefs.forEach { PageContentStorage.deleteExternalFile(it) }
            throw t
        }
    }

    suspend fun moveNotebookToFolder(id: String, folderId: String?) {
        notebookDao.moveToFolder(id, folderId, SyncStatus.DIRTY.name, System.currentTimeMillis())
        notifyChanged()
    }

    suspend fun setFavorite(id: String, favorite: Boolean) {
        notebookDao.setFavorite(id, favorite, SyncStatus.DIRTY.name, System.currentTimeMillis())
        notifyChanged()
    }

    var onHistoryChanged: (() -> Unit)? = null

    internal suspend fun moveToTrashInTransaction(id: String): Boolean {
        val nb = notebookDao.getById(id) ?: return false
        if (nb.isDeleted) return false
        notebookDao.appendEvents(listOf(NotebookHistory.trash(id)))
        notebookDao.setTrashed(id, true)
        return true
    }

    suspend fun moveToTrash(id: String) {
        val moved = db.withTransaction { moveToTrashInTransaction(id) }
        if (moved) onHistoryChanged?.invoke()
    }

    suspend fun restoreFromTrash(id: String) {
        db.withTransaction {
            val nb = notebookDao.getById(id) ?: return@withTransaction
            val history = notebookDao.eventsFor(id)
            if (!nb.isDeleted || NotebookHistory.state(history) == NotebookState.PURGED) return@withTransaction
            val restores = NotebookHistory.outstanding(history).map { it.copy(operation = NotebookHistory.RESTORE) }
            if (restores.isNotEmpty()) notebookDao.appendEvents(restores)
            notebookDao.setTrashed(id, false)
            if (nb.folderId != null && folderDao.getById(nb.folderId)?.isDeleted != false) {
                notebookDao.moveToFolder(id, null, SyncStatus.DIRTY.name, System.currentTimeMillis())
            }
            if (nb.syncStatus == RECOVERY) notebookDao.markDirty(id, SyncStatus.DIRTY.name, System.currentTimeMillis())
        }
        onHistoryChanged?.invoke()
    }

    suspend fun notebookEvents() = notebookDao.events().toSet()
    suspend fun notebookBase(id: String) = notebookDao.base(id)
    suspend fun notebookIdsWithPages() = pageDao.notebookIdsWithPages().toSet()

    internal suspend fun pruneArchivedNotebookEvents(archive: SyncHistoryArchivePayload) {
        if (archive.purgedNotebookIds.isEmpty() && archive.resolvedNotebookRestores.isEmpty()) return
        val localEvents = notebookDao.events()
        if (localEvents.isEmpty()) return
        val purgedIdsToPrune = localEvents
            .asSequence()
            .map { it.notebookId }
            .filter { it != "notebook-welcome" && it in archive.purgedNotebookIds }
            .distinct()
            .toList()
        val resolvedPairsToPrune = localEvents
            .asSequence()
            .filter { ev ->
                ev.notebookId != "notebook-welcome" &&
                    ev.notebookId !in archive.purgedNotebookIds &&
                    (ev.operation == NotebookHistory.TRASH || ev.operation == NotebookHistory.RESTORE) &&
                    ev.tag in archive.resolvedNotebookRestores[ev.notebookId].orEmpty()
            }
            .map { it.notebookId to it.tag }
            .distinct()
            .toList()
        if (purgedIdsToPrune.isEmpty() && resolvedPairsToPrune.isEmpty()) return
        db.withTransaction {
            for (nbId in purgedIdsToPrune) {
                if (notebookDao.getById(nbId) == null) {
                    notebookDao.deleteEventsFor(nbId)
                }
            }
            for ((nbId, tag) in resolvedPairsToPrune) {
                notebookDao.deleteResolvedEventsForTag(nbId, tag)
            }
        }
    }

    /** Persist the union before applying it. Never overwrite a restore issued during a network wait. */
    internal suspend fun applyHistory(events: Set<NotebookEvent>, canApply: () -> Boolean): Int {
        val incoming = events - notebookEvents()
        if (incoming.isEmpty()) return 0
        var recovered = 0
        for ((id, additions) in incoming.groupBy { it.notebookId }) {
            db.withTransaction {
                check(canApply()) { "Notebook sync deferred while editing." }
                notebookDao.appendEvents(additions)
                val state = NotebookHistory.state(notebookDao.eventsFor(id))
                val nb = notebookDao.getById(id) ?: return@withTransaction
                if ((state == NotebookState.PURGED || (state == NotebookState.TRASHED && !nb.isDeleted)) &&
                    nb.dirty && pageDao.countPages(id) > 0) {
                    copyNotebook(id, "${nb.title} (Offline edits)", recovery = true)
                    // Fetch the shared version into Trash. The local edits have a separate identity.
                    notebookDao.update(nb.copy(syncStatus = SyncStatus.SYNCED.name, remoteRevision = "recover"))
                    notebookDao.deleteBase(id)
                    recovered++
                }
                notebookDao.setTrashed(id, state != NotebookState.ACTIVE)
            }
        }
        return recovered
    }

    suspend fun deletePermanently(
        id: String,
        keepCloudTombstone: Boolean = false
    ) = deletePermanentlyBatch(id, keepCloudTombstone, collectedImageCandidates = null)

    private suspend fun deletePermanentlyBatch(
        id: String,
        keepCloudTombstone: Boolean,
        collectedImageCandidates: MutableSet<String>?
    ) = withContext(Dispatchers.IO) {
        val (nb, pages) = db.withTransaction {
            val existing = notebookDao.getById(id) ?: return@withTransaction null
            val pages = pageDao.getPages(id)
            if (keepCloudTombstone && existing.syncStatus != RECOVERY) {
                notebookDao.appendEvents(listOf(NotebookHistory.purge(id)))
            }
            notebookDao.deleteBase(id)
            notebookDao.hardDelete(id)
            existing to pages
        } ?: return@withContext
        if (keepCloudTombstone && collectedImageCandidates == null) onHistoryChanged?.invoke()
        val candidates = collectedImageCandidates ?: mutableSetOf()
        pages.forEach { p ->
            PageContentSerializer.decodeOrNull(p.contentJson)?.images?.forEach { candidates.add(it.fileName) }
            PageContentStorage.deleteExternalFile(p.contentJson)
        }
        (pages.mapNotNull { it.pdfFileName } + listOfNotNull(nb.pdfFileName)).distinct().forEach { pdfName ->
            if (!isPdfReferencedAnywhere(pdfName)) {
                File(pdfDir, pdfName).delete()
                File(pdfDir, "$pdfName.part").delete()
                File(pdfDir, "$pdfName.part.meta").delete()
            }
        }
        com.noteit.app.sync.RestoreStagingCache(context.filesDir).clearNotebook(id)
        nb.thumbnailPath?.let { File(it).delete() }
        if (collectedImageCandidates == null && candidates.isNotEmpty()) {
            deleteUnreferencedImages(candidates)
        }
    }

    private fun isPdfReferencedAnywhere(fileName: String): Boolean {
        return runCatching {
            val sqlDb = db.openHelper.readableDatabase
            val nbCount = sqlDb.query(
                "SELECT COUNT(*) FROM notebooks WHERE pdfFileName = ?",
                arrayOf(fileName)
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            if (nbCount > 0) return@runCatching true
            val pageCount = sqlDb.query(
                "SELECT COUNT(*) FROM pages WHERE pdfFileName = ?",
                arrayOf(fileName)
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            pageCount > 0
        }.getOrDefault(true) // Fail safe: assume referenced on query error.
    }

    suspend fun emptyTrash() = withContext(Dispatchers.IO) {
        val trashed = notebookDao.getAllIncludingDeleted()
            .filter { it.isDeleted && it.syncStatus != SyncStatus.PENDING_DELETE.name }
        if (trashed.isEmpty()) return@withContext
        val allImageCandidates = mutableSetOf<String>()
        trashed.forEach { nb ->
            deletePermanentlyBatch(nb.id, keepCloudTombstone = true, collectedImageCandidates = allImageCandidates)
        }
        onHistoryChanged?.invoke()
        if (allImageCandidates.isNotEmpty()) {
            deleteUnreferencedImages(allImageCandidates)
        }
    }

    private suspend fun deleteUnreferencedImages(candidates: Set<String>) = withContext(Dispatchers.IO) {
        if (candidates.isEmpty()) return@withContext
        val referenced = collectAllReferencedImageFileNames() ?: return@withContext
        candidates.forEach { name ->
            if (name !in referenced) {
                runCatching { File(imageDir, name).delete() }
            }
        }
    }

    private fun collectAllReferencedImageFileNames(): Set<String>? {
        val referenced = HashSet<String>()
        runCatching {
            val sqlDb = db.openHelper.readableDatabase
            sqlDb.query("SELECT contentJson FROM pages WHERE contentJson != '' AND contentJson != '{}'").use { cursor ->
                while (cursor.moveToNext()) {
                    val raw = cursor.getString(0) ?: continue
                    val page = PageContentSerializer.decodeOrNull(raw) ?: return null
                    page.images.forEach { img -> referenced.add(img.fileName) }
                }
            }
        }.getOrElse { return null }
        return referenced
    }

    /**
     * Deletes image files in [imageDir] not referenced by any page.
     * Run only on app startup (before any Editor Undo/Clipboard stack exists) and skips files
     * modified in the last 5 minutes as an extra safety guard.
     */
    suspend fun cleanupOrphanedImages(
        protectedFileNames: Set<String> = emptySet(),
        isSafeToRun: () -> Boolean = { true }
    ): Int = withContext(Dispatchers.IO) {
        if (!isSafeToRun()) return@withContext 0
        val files = imageDir.listFiles() ?: return@withContext 0
        if (files.isEmpty()) return@withContext 0
        val cutoffMs = System.currentTimeMillis() - 5 * 60 * 1000L
        val referenced = collectAllReferencedImageFileNames() ?: return@withContext 0
        val partCutoffMs = System.currentTimeMillis() - com.noteit.app.sync.RestoreStagingCache.DEFAULT_MAX_AGE_MS
        var deleted = 0
        for (file in files) {
            if (!isSafeToRun()) break
            if (!file.isFile) continue
            if (file.name in protectedFileNames) continue
            if ((file.name.endsWith(".part") || file.name.endsWith(".part.meta")) && file.lastModified() >= partCutoffMs) {
                continue
            }
            if (file.lastModified() < cutoffMs && file.name !in referenced) {
                if (file.delete()) deleted++
            }
        }
        deleted
    }

    /**
     * Deletes PDF files in [pdfDir] no longer referenced by any notebook or page row.
     * Skips `.part`/`.part.meta` partial downloads (managed separately by TTL pruning).
     */
    suspend fun cleanupOrphanedPdfs(
        isSafeToRun: () -> Boolean = { true }
    ): Int = withContext(Dispatchers.IO) {
        if (!isSafeToRun()) return@withContext 0
        val files = pdfDir.listFiles() ?: return@withContext 0
        if (files.isEmpty()) return@withContext 0
        val cutoffMs = System.currentTimeMillis() - 5 * 60 * 1000L
        val referenced = HashSet<String>()
        runCatching {
            val sqlDb = db.openHelper.readableDatabase
            sqlDb.query("SELECT DISTINCT pdfFileName FROM notebooks WHERE pdfFileName IS NOT NULL AND pdfFileName != ''").use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let { referenced.add(it) }
                }
            }
            sqlDb.query("SELECT DISTINCT pdfFileName FROM pages WHERE pdfFileName IS NOT NULL AND pdfFileName != ''").use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let { referenced.add(it) }
                }
            }
        }.getOrElse { return@withContext 0 }
        var deleted = 0
        for (file in files) {
            if (!isSafeToRun()) break
            if (!file.isFile) continue
            if (file.name.endsWith(".part") || file.name.endsWith(".part.meta")) continue
            if (file.lastModified() < cutoffMs && file.name !in referenced) {
                if (file.delete()) deleted++
            }
        }
        deleted
    }

    suspend fun cleanupOrphanedPageFiles(maxAgeMs: Long = 15L * 60L * 1000L): Int = withContext(Dispatchers.IO) {
        PageContentStorage.collectOrphanedPageFiles(
            liveRefs = { pageDao.allExternalPageReferences() },
            maxAgeMs = maxAgeMs
        )
    }

    suspend fun countPages(notebookId: String): Int = pageDao.countPages(notebookId)

    suspend fun touchOpened(notebookId: String) {
        notebookDao.touchLastOpened(notebookId, System.currentTimeMillis())
    }

    /**
     * Automatically recovers any page row whose inline `contentJson` grew past SQLite's
     * ~2 MB `CursorWindow` limit (which crashes every `SELECT * FROM pages` on open).
     * Reads oversized rows in safe 400k-char `SUBSTR` chunks and spills them to GZIP files on disk.
     */
    suspend fun externalizeOversizedPageRows(): Int = withContext(Dispatchers.IO) {
        externalizeMutex.withLock {
            var migrated = 0
            runCatching {
                val sqlDb = db.openHelper.writableDatabase
                val targets = mutableListOf<Triple<String, Int, Long>>()
                sqlDb.query(
                    "SELECT id, LENGTH(contentJson), updatedAt FROM pages WHERE LENGTH(contentJson) >= ?",
                    arrayOf(PageContentStorage.EXTERNALIZE_THRESHOLD_CHARS)
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        targets.add(Triple(cursor.getString(0), cursor.getInt(1), cursor.getLong(2)))
                    }
                }
                val chunkSize = 400_000
                for ((pageId, totalLen, expectedUpdatedAt) in targets) {
                    val sb = StringBuilder(totalLen)
                    var offset = 1 // SQLite SUBSTR is 1-based
                    while (offset <= totalLen) {
                        sqlDb.query(
                            "SELECT SUBSTR(contentJson, ?, ?) FROM pages WHERE id = ?",
                            arrayOf<Any>(offset, chunkSize, pageId)
                        ).use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) {
                                sb.append(c.getString(0))
                            }
                        }
                        offset += chunkSize
                    }
                    val fullJson = sb.toString()
                    if (fullJson.isNotEmpty() && !PageContentStorage.isExternalRef(fullJson)) {
                        val ref = PageContentStorage.writeIfLargeVersioned(pageId, fullJson, expectedUpdatedAt)
                        if (PageContentStorage.isExternalRef(ref)) {
                            val cv = android.content.ContentValues().apply { put("contentJson", ref) }
                            val updated = sqlDb.update(
                                "pages",
                                android.database.sqlite.SQLiteDatabase.CONFLICT_NONE,
                                cv,
                                "id = ? AND updatedAt = ?",
                                arrayOf(pageId, expectedUpdatedAt.toString())
                            )
                            if (updated > 0) {
                                migrated++
                            } else {
                                PageContentStorage.deleteExternalFile(ref)
                            }
                        }
                    }
                }
            }
            migrated
        }
    }

    suspend fun backfillStrokeCountsIfNeeded(): Int = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("noteit_maintenance", Context.MODE_PRIVATE)
        if (prefs.getBoolean("stroke_count_backfill_done_v1", false)) return@withContext 0
        var updated = 0
        val succeeded = runCatching {
            val sqlDb = db.openHelper.readableDatabase
            val targets = mutableListOf<Pair<String, String>>()
            sqlDb.query(
                "SELECT id, contentJson FROM pages WHERE strokeCount = 0 AND contentJson != '' AND contentJson != '{}'"
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    targets.add(cursor.getString(0) to cursor.getString(1))
                }
            }
            for ((pageId, contentJson) in targets) {
                val count = PageContentSerializer.decode(contentJson).strokes.size
                if (count > 0) {
                    pageDao.updateStrokeCount(pageId, count)
                    updated++
                }
            }
        }.isSuccess
        if (succeeded) {
            prefs.edit().putBoolean("stroke_count_backfill_done_v1", true).apply()
        }
        updated
    }

    suspend fun updatePageStrokeCount(pageId: String, strokeCount: Int) {
        pageDao.updateStrokeCount(pageId, strokeCount)
    }

    @Volatile private var recentWrite: RecentPageWrite? = null

    internal fun recentlyWrittenContent(page: PageEntity): PageContent? = recentWrite?.matchingContent(page)

    suspend fun getPageContentRef(pageId: String): String? = pageDao.getById(pageId)?.contentJson

    suspend fun savePageContent(
        notebookId: String,
        pageId: String,
        content: PageContent,
        revision: Long? = null
    ): String? {
        return withContext(Dispatchers.IO) {
            pageMutex(pageId).withLock {
                if (saveRevisionGuard.shouldSkip(pageId, revision)) return@withLock null
                val now = System.currentTimeMillis()
                val stored = PageContentStorage.writeBinaryVersioned(pageId, content, now)
                var previousStored: String? = null
                try {
                    db.withTransaction {
                        previousStored = pageDao.getById(pageId)?.contentJson
                        pageDao.updateContent(pageId, stored, content.strokes.size, now)
                        notebookDao.markDirty(notebookId, SyncStatus.DIRTY.name, now)
                        // Publish before Room dispatches the invalidation to the other pane.
                        recentWrite = RecentPageWrite(notebookId, pageId, now, stored, content)
                    }
                } catch (t: Throwable) {
                    if (PageContentStorage.isExternalRef(stored)) {
                        PageContentStorage.deleteExternalFile(stored)
                    }
                    throw t
                }
                saveRevisionGuard.recordPersisted(pageId, revision)
                PageBinaryCache.delete(pageId)
                val prev = previousStored
                if (prev != null && prev != stored && PageContentStorage.isExternalRef(prev)) {
                    PageContentStorage.deleteExternalFile(prev)
                }
                stored
            }
        }
    }

    /**
     * Persists page content on a repository-scoped IO coroutine so leaving the editor
     * or clearing its ViewModel never cancels an in-flight save.
     */
    fun savePageContentDetached(
        notebookId: String,
        pageId: String,
        content: PageContent,
        revision: Long? = null,
        onStored: ((String) -> Unit)? = null,
        onError: ((Throwable) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        persistScope.launch {
            try {
                val stored = savePageContent(notebookId, pageId, content, revision = revision)
                if (stored != null) {
                    onStored?.invoke(stored)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                android.util.Log.e("NoteRepository", "savePageContentDetached failed for $pageId", t)
                onError?.invoke(t)
            } finally {
                onComplete?.invoke()
            }
        }
    }

    suspend fun updatePageStyle(
        notebookId: String,
        pageId: String,
        template: PaperTemplate,
        paperColorHex: String
    ) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            pageDao.updateStyle(pageId, template.name, paperColorHex, now)
            notebookDao.markDirty(notebookId, SyncStatus.DIRTY.name, now)
        }
    }

    suspend fun addPage(
        notebookId: String,
        afterIndex: Int? = null,
        template: PaperTemplate? = null,
        paperColorHex: String? = null
    ): PageEntity = db.withTransaction {
        val nb = notebookDao.getById(notebookId)
        val count = pageDao.countPages(notebookId)
        val lastDims = pageDao.getLastPageDimensions(notebookId)
        val now = System.currentTimeMillis()
        val insertAt = (afterIndex?.plus(1) ?: count).coerceIn(0, count)
        if (insertAt < count) {
            pageDao.shiftPageIndicesUp(notebookId, insertAt)
        }
        val newPage = PageEntity(
            id = UUID.randomUUID().toString(),
            notebookId = notebookId,
            pageIndex = insertAt,
            widthPt = lastDims?.widthPt ?: PageSizes.A4_WIDTH,
            heightPt = lastDims?.heightPt ?: PageSizes.A4_HEIGHT,
            template = template?.name ?: nb?.defaultTemplate ?: PaperTemplate.RULED.name,
            paperColorHex = paperColorHex ?: nb?.defaultPaperColorHex ?: "#FFFFFF",
            contentJson = "",
            strokeCount = 0,
            updatedAt = now
        )
        pageDao.upsert(newPage)
        notebookDao.updatePageCountAndDirty(notebookId, count + 1, SyncStatus.DIRTY.name, now)
        newPage
    }

    suspend fun duplicatePage(notebookId: String, pageId: String): PageEntity? = db.withTransaction {
        val src = pageDao.getById(pageId) ?: return@withTransaction null
        if (src.notebookId != notebookId) return@withTransaction null
        val count = pageDao.countPages(notebookId)
        val now = System.currentTimeMillis()
        val insertAt = (src.pageIndex + 1).coerceIn(0, count)
        if (insertAt < count) {
            pageDao.shiftPageIndicesUp(notebookId, insertAt)
        }
        val newPageId = UUID.randomUUID().toString()
        val clonedJson = PageContentStorage.cloneExternalIfNeeded(src.contentJson, newPageId)
        check(clonedJson.isNotEmpty() || src.contentJson.isEmpty()) { "Could not copy page file." }
        val copy = src.copy(
            id = newPageId,
            pageIndex = insertAt,
            contentJson = clonedJson,
            strokeCount = src.strokeCount,
            updatedAt = now
        )
        pageDao.upsert(copy)
        notebookDao.updatePageCountAndDirty(notebookId, count + 1, SyncStatus.DIRTY.name, now)
        copy
    }

    suspend fun deletePage(notebookId: String, pageId: String): Boolean {
        var deletedJson: String? = null
        var orphanPdfToDelete: String? = null
        val deleted = db.withTransaction {
            val count = pageDao.countPages(notebookId)
            if (count <= 1) return@withTransaction false
            val target = pageDao.getById(pageId) ?: return@withTransaction false
            if (target.notebookId != notebookId) return@withTransaction false
            val nbPdf = notebookDao.getById(notebookId)?.pdfFileName
            deletedJson = target.contentJson
            val now = System.currentTimeMillis()
            pageDao.deleteById(pageId)
            pageDao.shiftPageIndicesDown(notebookId, target.pageIndex)
            notebookDao.updatePageCountAndDirty(notebookId, count - 1, SyncStatus.DIRTY.name, now)
            val targetPdf = target.pdfFileName
            if (targetPdf != null && targetPdf != nbPdf) {
                val stillUsed = pageDao.getPages(notebookId).any { it.pdfFileName == targetPdf }
                if (!stillUsed) orphanPdfToDelete = targetPdf
            }
            true
        }
        if (deleted) {
            saveRevisionGuard.clear(pageId)
            deletedJson?.let { PageContentStorage.deleteExternalFile(it) }
            PageBinaryCache.delete(pageId)
            orphanPdfToDelete?.let { pdfName ->
                if (!isPdfReferencedAnywhere(pdfName)) {
                    runCatching { File(pdfDir, pdfName).delete() }
                }
            }
        }
        return deleted
    }

    suspend fun reorderPage(notebookId: String, fromIndex: Int, toIndex: Int) = db.withTransaction {
        val count = pageDao.countPages(notebookId)
        if (fromIndex !in 0 until count || toIndex !in 0 until count || fromIndex == toIndex) return@withTransaction
        val movedId = pageDao.getPageIdAtIndex(notebookId, fromIndex) ?: return@withTransaction
        val now = System.currentTimeMillis()
        if (fromIndex < toIndex) {
            pageDao.shiftPageRangeDown(notebookId, fromIndex + 1, toIndex)
        } else {
            pageDao.shiftPageRangeUp(notebookId, toIndex, fromIndex - 1)
        }
        pageDao.updatePageIndex(movedId, toIndex, now)
        notebookDao.markDirty(notebookId, SyncStatus.DIRTY.name, now)
    }

    suspend fun savePenPreset(
        label: String,
        toolType: ToolType,
        colorArgb: Long,
        strokeWidth: Float,
        opacity: Float,
        pressureSensitivity: Float,
        smoothing: Float
    ): PenPresetEntity {
        val nextSortOrder = (penPresetDao.getAll().maxOfOrNull { it.sortOrder } ?: -1) + 1
        val preset = PenPresetEntity(
            id = UUID.randomUUID().toString(),
            label = label.ifBlank { toolType.displayName },
            toolType = toolType.name,
            colorArgb = colorArgb,
            strokeWidth = strokeWidth,
            opacity = opacity,
            pressureSensitivity = pressureSensitivity,
            smoothing = smoothing,
            sortOrder = nextSortOrder
        )
        penPresetDao.upsert(preset)
        notifyChanged()
        return preset
    }

    suspend fun deletePenPreset(id: String) {
        db.withTransaction {
            penPresetDao.deleteById(id)
            val remaining = penPresetDao.getAll().mapIndexed { index, preset ->
                preset.copy(sortOrder = index)
            }
            if (remaining.isNotEmpty()) {
                penPresetDao.upsertAll(remaining)
            }
        }
        notifyChanged()
    }

    suspend fun reorderPenPresets(orderedIds: List<String>) {
        db.withTransaction {
            val all = penPresetDao.getAll()
            if (all.size <= 1) return@withTransaction
            val byId = all.associateBy { it.id }
            val ordered = LinkedHashSet<PenPresetEntity>()
            orderedIds.forEach { id ->
                byId[id]?.let { ordered.add(it) }
            }
            all.forEach { ordered.add(it) }
            val repacked = ordered.toList().mapIndexed { idx, preset ->
                preset.copy(sortOrder = idx)
            }
            penPresetDao.upsertAll(repacked)
        }
        notifyChanged()
    }

    suspend fun getAllPenPresets(): List<PenPresetEntity> = penPresetDao.getAll()

    suspend fun replacePenPresetsFromCloud(presets: List<PenPresetEntity>) {
        if (presets.isEmpty()) return
        db.withTransaction {
            penPresetDao.clearAll()
            penPresetDao.upsertAll(presets)
        }
    }

    // Live Synced Blocks across multiple notebooks
    fun observeSyncedBlocks(): Flow<Map<String, SyncedBlockPayload>> {
        return syncedBlockDao.observeAll().map { rows ->
            rows.mapNotNull { row ->
                runCatching {
                    row.syncGroupId to PageContentSerializer.json.decodeFromString<SyncedBlockPayload>(row.payloadJson)
                }.getOrNull()
            }.toMap()
        }
    }

    suspend fun getAllSyncedBlockEntities(): List<SyncedBlockEntity> = syncedBlockDao.getAll()

    suspend fun upsertSyncedBlock(
        syncGroupId: String,
        payload: SyncedBlockPayload,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        val json = PageContentSerializer.json.encodeToString(payload)
        db.withTransaction {
            syncedBlockDao.upsert(SyncedBlockEntity(syncGroupId, json, updatedAt))
            syncMeta?.markSyncedBlocksDirty()
        }
        notifyChanged()
    }

    suspend fun attachSyncGroupToBlock(
        notebookId: String,
        pageIndex: Int,
        blockId: String,
        syncGroupId: String
    ): Pair<String, PageContent>? {
        val pages = pageDao.getPages(notebookId)
        val target = pages.getOrNull(pageIndex.coerceIn(0, pages.lastIndex)) ?: return null
        val current = withContext(Dispatchers.Default) { PageContentSerializer.decodeOrNull(target.contentJson) } ?: return null
        var changed = false
        val updatedBlocks = current.blocks.map { b ->
            if (b.id == blockId && b.syncGroupId != syncGroupId) {
                changed = true
                b.copy(syncGroupId = syncGroupId)
            } else b
        }
        if (!changed) return null
        val updated = current.copy(blocks = updatedBlocks)
        savePageContent(notebookId, target.id, updated)
        return target.id to updated
    }

    suspend fun upsertSyncedBlockEntities(items: List<SyncedBlockEntity>): Boolean {
        if (items.isEmpty()) return false
        return db.withTransaction {
            val existing = syncedBlockDao.getAll()
            val plan = planSyncedBlockUpsert(existing, items)
            if (plan.itemsToUpsert.isNotEmpty()) {
                syncedBlockDao.upsertAll(plan.itemsToUpsert)
            }
            plan.hasNewerOrAddedLocal
        }
    }

    /**
     * Appends a block (e.g., mirrored synced block or Flexcil reference callout) onto a page in another notebook.
     */
    suspend fun appendBlockToPage(notebookId: String, pageIndex: Int, block: CanvasBlock): Boolean {
        val pages = pageDao.getPages(notebookId)
        if (pages.isEmpty()) return false
        val target = pages.getOrNull(pageIndex.coerceIn(0, pages.lastIndex)) ?: return false
        val current = withContext(Dispatchers.Default) { PageContentSerializer.decodeOrNull(target.contentJson) } ?: return false
        val yOffset = (90f + current.blocks.size * 52f).coerceAtMost(1120f)
        val placed = block.copy(
            id = UUID.randomUUID().toString(),
            x = 70f,
            y = yOffset
        )
        val updated = current.copy(blocks = current.blocks + placed)
        savePageContent(notebookId, target.id, updated)
        return true
    }

    /**
     * Removes the untouched seeded welcome sample when restoring a user's existing Drive library on a fresh install.
     */
    suspend fun removeUntouchedSeededStarter() {
        notebookDao.getById("notebook-welcome")?.let { deletePermanently(it.id) }
        folderDao.getById("folder-getting-started")?.let { folderDao.hardDelete(it.id) }
    }

    internal suspend fun importImageFromUri(uri: Uri) =
        ImageImport.read(context.contentResolver, uri, imageDir)

    internal suspend fun importClipboardImage(uris: List<Uri>) = withContext(Dispatchers.IO) {
        ImageImport.readClipboard(context.contentResolver, uris, context.cacheDir, imageDir)
    }

    suspend fun saveBitmapAsImage(bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = "capture_${UUID.randomUUID()}.png"
            val target = File(imageDir, fileName)
            PageContentStorage.writeAtomically(target) { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
            fileName
        }.getOrNull()
    }

    suspend fun cloneImageFile(sourceFileName: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            if (!PageContentStorage.isSafeFileName(sourceFileName)) return@runCatching null
            val source = File(imageDir, sourceFileName)
            if (!source.exists()) return@runCatching null
            val fileName = "img_${UUID.randomUUID()}.${clonedImageExtension(sourceFileName)}"
            val target = File(imageDir, fileName)
            PageContentStorage.writeAtomically(target) { out ->
                source.inputStream().buffered().use { it.copyTo(out) }
            }
            fileName
        }.getOrNull()
    }

    suspend fun appendImageToPage(notebookId: String, pageIndex: Int, image: CanvasImage): Boolean {
        val pages = pageDao.getPages(notebookId)
        if (pages.isEmpty()) return false
        val target = pages.getOrNull(pageIndex.coerceIn(0, pages.lastIndex)) ?: return false
        val current = withContext(Dispatchers.Default) { PageContentSerializer.decodeOrNull(target.contentJson) } ?: return false
        val updated = current.copy(images = current.images + image)
        savePageContent(notebookId, target.id, updated)
        return true
    }

    fun imageFile(fileName: String): File = File(imageDir, fileName)
    fun pdfFile(fileName: String): File = File(pdfDir, fileName)

    suspend fun upsertSyncedFolder(folder: FolderEntity) = folderDao.upsert(folder)
    suspend fun applySyncedFolders(folders: List<FolderEntity>): SyncedFolderApplyResult = db.withTransaction {
        val existingById = folderDao.getAllIncludingDeleted().associateBy { it.id }
        val plan = planSyncedFolderUpsert(existingById, folders)
        plan.toUpsert.forEach { folderDao.upsert(it) }
        SyncedFolderApplyResult(
            locallyDeleted = plan.locallyDeleted,
            hasNewerLocal = plan.hasNewerLocal
        )
    }
    suspend fun hardDeleteFolder(id: String) = folderDao.hardDelete(id)
    suspend fun awaitPendingSaves() {
        persistScope.coroutineContext[Job]?.children?.toList()?.forEach { it.join() }
    }

    suspend fun acknowledgeUpload(
        expected: NotebookEntity,
        driveFileId: String,
        remoteRevision: String,
        driveSourcePdfFileId: String?,
        lastSyncedAt: Long,
        fingerprints: String
    ) = db.withTransaction {
        val current = notebookDao.getById(expected.id) ?: return@withTransaction
        if (current.remoteRevision != expected.remoteRevision) return@withTransaction
        val unchangedLocally = current.localRevision == expected.localRevision &&
            current.isDeleted == expected.isDeleted &&
            NotebookHistory.state(notebookDao.eventsFor(expected.id)) ==
            (if (expected.isDeleted) NotebookState.TRASHED else NotebookState.ACTIVE)
        notebookDao.updateSyncMetadata(
            id = expected.id,
            driveFileId = driveFileId,
            remoteRevision = remoteRevision,
            driveSourcePdfFileId = driveSourcePdfFileId,
            lastSyncedAt = lastSyncedAt,
            syncStatus = if (unchangedLocally) SyncStatus.SYNCED.name else current.syncStatus
        )
        notebookDao.putBase(NotebookBase(expected.id, fingerprints))
    }

    suspend fun commitSync(
        expected: NotebookEntity?,
        synced: NotebookEntity,
        fingerprints: String,
        pages: List<PageEntity>? = null,
        conflict: Boolean = false,
        canApply: () -> Boolean
    ) {
        val cleanup: Pair<List<String>, Set<String>>? = db.withTransaction {
            val current = notebookDao.getById(synced.id)
            check(canApply() && current?.localRevision == expected?.localRevision &&
                current?.remoteRevision == expected?.remoteRevision &&
                NotebookHistory.state(notebookDao.eventsFor(synced.id)) ==
                    (if (synced.isDeleted) NotebookState.TRASHED else NotebookState.ACTIVE)
            ) { "Notebook changed during sync. Changes remain pending." }
            if (conflict && current != null) {
                if (current.isDeleted) copyNotebook(current.id, "${current.title} (Offline edits)", recovery = true)
                else copyNotebook(current.id, "${current.title} (Conflict)")
            }
            notebookDao.upsert(synced.copy(
                lastOpenedAt = current?.lastOpenedAt ?: synced.lastOpenedAt,
                localRevision = (current?.localRevision ?: 0L) + 1
            ))
            val result = if (pages != null) {
                check(pages.isNotEmpty() && pages.all { it.notebookId == synced.id })
                val previousPages = pageDao.getPages(synced.id)
                pageDao.deleteByNotebookId(synced.id)
                pageDao.insertDownloaded(pages)
                computeReplacedExternalPageFiles(previousPages, pages)
            } else {
                null
            }
            notebookDao.putBase(NotebookBase(synced.id, fingerprints))
            result
        }
        cleanup?.let { (oldRefs, stalePageIds) ->
            oldRefs.forEach { PageContentStorage.deleteExternalFile(it) }
            stalePageIds.forEach { PageBinaryCache.delete(it) }
        }
    }

    suspend fun insertStandaloneConflictCopy(
        notebook: NotebookEntity,
        pages: List<PageEntity>,
        canApply: () -> Boolean
    ) = db.withTransaction {
        check(canApply()) { "Notebook sync deferred while editing." }
        check(pages.isNotEmpty() && pages.all { it.notebookId == notebook.id }) {
            "Invalid conflict copy pages."
        }
        notebookDao.upsert(notebook)
        pageDao.insertDownloaded(pages)
    }

    suspend fun updateNotebookDrivePdfFileId(id: String, drivePdfFileId: String?) {
        notebookDao.updateDrivePdfFileId(id, drivePdfFileId)
    }

    suspend fun clearSyncBindings() = db.withTransaction {
        folderDao.clearSyncBindings()
        notebookDao.clearSyncBindings()
        notebookDao.clearAllBases()
        notebookDao.clearAllEvents()
    }

    internal data class SyncedFolderUpsertPlan(
        val toUpsert: List<FolderEntity>,
        val locallyDeleted: List<FolderEntity>,
        val hasNewerLocal: Boolean
    )

    data class SyncedFolderApplyResult(
        val locallyDeleted: List<FolderEntity>,
        val hasNewerLocal: Boolean
    )

    internal data class SyncedBlockUpsertPlan(
        val itemsToUpsert: List<SyncedBlockEntity>,
        val hasNewerOrAddedLocal: Boolean
    )

    companion object {
        const val RECOVERY = "LOCAL_RECOVERY"

        internal fun planSyncedFolderUpsert(
            existingById: Map<String, FolderEntity>,
            incoming: List<FolderEntity>
        ): SyncedFolderUpsertPlan {
            val toUpsert = mutableListOf<FolderEntity>()
            val locallyDeleted = mutableListOf<FolderEntity>()
            var hasNewerLocal = false
            for (folder in incoming) {
                val existing = existingById[folder.id]
                when {
                    existing == null -> toUpsert.add(folder)
                    existing.isDeleted -> locallyDeleted.add(existing)
                    existing.updatedAt > folder.updatedAt -> hasNewerLocal = true
                    else -> toUpsert.add(folder)
                }
            }
            return SyncedFolderUpsertPlan(
                toUpsert = toUpsert,
                locallyDeleted = locallyDeleted,
                hasNewerLocal = hasNewerLocal
            )
        }

        internal fun planSyncedBlockUpsert(
            existing: List<SyncedBlockEntity>,
            incoming: List<SyncedBlockEntity>
        ): SyncedBlockUpsertPlan {
            val existingById = existing.associateBy { it.syncGroupId }
            val incomingIds = incoming.mapTo(HashSet(incoming.size)) { it.syncGroupId }
            val itemsToUpsert = incoming.filter { inc ->
                val local = existingById[inc.syncGroupId]
                local == null || local.updatedAt <= inc.updatedAt
            }
            val hasNewerExisting = incoming.any { inc ->
                val local = existingById[inc.syncGroupId]
                local != null && local.updatedAt > inc.updatedAt
            }
            val hasAddedLocal = existingById.keys.any { it !in incomingIds }
            return SyncedBlockUpsertPlan(
                itemsToUpsert = itemsToUpsert,
                hasNewerOrAddedLocal = hasNewerExisting || hasAddedLocal
            )
        }
        internal fun selectNotebooksToReparentOnFolderDelete(
            notebooks: List<NotebookEntity>,
            deletedFolderId: String
        ): List<NotebookEntity> = notebooks.filter {
            it.folderId == deletedFolderId &&
                !it.isDeleted &&
                it.syncStatus != RECOVERY &&
                it.syncStatus != SyncStatus.PENDING_DELETE.name
        }

        internal fun computeReplacedExternalPageFiles(
            previousPages: List<PageEntity>,
            newPages: List<PageEntity>
        ): Pair<List<String>, Set<String>> {
            val retainedFileNames = newPages
                .asSequence()
                .filter { PageContentStorage.isExternalRef(it.contentJson) }
                .map { PageContentStorage.fileNameFromRef(it.contentJson) }
                .toHashSet()
            val oldRefsToDelete = previousPages
                .asSequence()
                .map { it.contentJson }
                .filter {
                    PageContentStorage.isExternalRef(it) &&
                        PageContentStorage.fileNameFromRef(it) !in retainedFileNames
                }
                .distinct()
                .toList()
            val oldById = previousPages.associate { it.id to it.contentJson }
            val newById = newPages.associate { it.id to it.contentJson }
            val pageIdsToInvalidate = buildSet {
                for ((id, oldRef) in oldById) {
                    val newRef = newById[id]
                    if (newRef == null || newRef != oldRef) add(id)
                }
                for (p in newPages) {
                    if (oldById[p.id] != p.contentJson) add(p.id)
                }
            }
            return oldRefsToDelete to pageIdsToInvalidate
        }

        internal fun clonedImageExtension(sourceFileName: String): String {
            val ext = sourceFileName.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "jpg", "jpeg", "png", "webp" -> ext
                else -> "png"
            }
        }

        fun canMoveFolder(
            folderId: String,
            targetParentId: String?,
            allFolders: List<FolderEntity>
        ): Boolean {
            if (targetParentId == null) return true
            if (targetParentId == folderId) return false
            val byId = allFolders.associateBy { it.id }
            var curr: String? = targetParentId
            val visited = HashSet<String>()
            while (curr != null && visited.add(curr)) {
                if (curr == folderId) return false
                curr = byId[curr]?.parentFolderId
            }
            return true
        }

        fun invalidMoveTargetFolderIds(
            selectedFolderIds: Set<String>,
            allFolders: List<FolderEntity>
        ): Set<String> {
            if (selectedFolderIds.isEmpty()) return emptySet()
            val childrenByParent = allFolders.groupBy { it.parentFolderId }
            val result = HashSet<String>()
            val queue = ArrayDeque<String>()
            selectedFolderIds.forEach {
                if (result.add(it)) queue.add(it)
            }
            while (queue.isNotEmpty()) {
                val curr = queue.removeFirst()
                childrenByParent[curr].orEmpty().forEach { child ->
                    if (result.add(child.id)) queue.add(child.id)
                }
            }
            return result
        }
    }
}
