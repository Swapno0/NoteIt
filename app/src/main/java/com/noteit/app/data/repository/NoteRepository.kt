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
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val externalizeMutex = Mutex()

    var onLocalDataChanged: (() -> Unit)? = null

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
        folderDao.upsert(folder)
        syncMeta?.markFoldersDirty()
        notifyChanged()
        return folder
    }

    suspend fun updateFolderAppearance(id: String, name: String, color: String) {
        folderDao.setAppearance(id, name, color, SyncStatus.DIRTY.name, System.currentTimeMillis())
        syncMeta?.markFoldersDirty()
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
        val allFolders = folderDao.getAllActive()
        val folder = allFolders.firstOrNull { it.id == folderId } ?: return false
        if (!canMoveFolder(folderId, targetParentId, allFolders)) return false
        if (folder.parentFolderId == targetParentId) return true
        folderDao.update(
            folder.copy(
                parentFolderId = targetParentId,
                syncStatus = SyncStatus.DIRTY.name,
                updatedAt = System.currentTimeMillis()
            )
        )
        syncMeta?.markFoldersDirty()
        notifyChanged()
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
            // Move child notebooks to root safely before soft-deleting folder
            val notebooks = notebookDao.getAllIncludingDeleted().filter { it.folderId == id && it.syncStatus != RECOVERY }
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
                val prevMeta = syncMeta?.getDatabaseMetaUpdatedAt(childDb.id)
                syncMeta?.setDatabaseMetaUpdatedAt(
                    childDb.id,
                    SyncMetadataStore.nextMonotonicTimestamp(now, prevMeta)
                )
            }
            folderDao.markDeleted(id, SyncStatus.DIRTY.name, now)
        }
        syncMeta?.markFoldersDirty()
        notifyChanged()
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
        val newPdfName = if (src.pdfFileName != null) {
            val srcFile = File(pdfDir, src.pdfFileName)
            if (srcFile.exists()) {
                val targetName = "$newId.pdf"
                srcFile.copyTo(File(pdfDir, targetName), overwrite = true)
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
                    srcFile.copyTo(File(pdfDir, targetName), overwrite = true)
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
                p.copy(
                    id = newPageId,
                    notebookId = newId,
                    pdfFileName = p.pdfFileName?.let { pagePdfMap[it] },
                    contentJson = PageContentStorage.cloneExternalIfNeeded(p.contentJson, newPageId).also {
                        check(it.isNotEmpty() || p.contentJson.isEmpty()) { "Could not copy page. Original kept." }
                    },
                    updatedAt = now
                )
            }
        )
        return copy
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

    suspend fun moveToTrash(id: String) {
        db.withTransaction {
            val nb = notebookDao.getById(id) ?: return@withTransaction
            if (nb.isDeleted) return@withTransaction
            notebookDao.appendEvents(listOf(NotebookHistory.trash(id)))
            notebookDao.setTrashed(id, true)
        }
        onHistoryChanged?.invoke()
    }

    suspend fun restoreFromTrash(id: String) {
        db.withTransaction {
            val nb = notebookDao.getById(id) ?: return@withTransaction
            val history = notebookDao.eventsFor(id)
            if (!nb.isDeleted || NotebookHistory.state(history) == NotebookState.PURGED) return@withTransaction
            val restores = NotebookHistory.outstanding(history).map { it.copy(operation = NotebookHistory.RESTORE) }
            if (restores.isNotEmpty()) notebookDao.appendEvents(restores)
            notebookDao.setTrashed(id, false)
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
                    recovered++
                }
                notebookDao.setTrashed(id, state != NotebookState.ACTIVE)
            }
        }
        return recovered
    }

    suspend fun deletePermanently(id: String, keepCloudTombstone: Boolean = false) = withContext(Dispatchers.IO) {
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
        if (keepCloudTombstone) onHistoryChanged?.invoke()
        val candidates = mutableSetOf<String>()
        pages.forEach { p ->
            PageContentSerializer.decodeOrNull(p.contentJson)?.images?.forEach { candidates.add(it.fileName) }
            PageContentStorage.deleteExternalFile(p.contentJson)
        }
        (pages.mapNotNull { it.pdfFileName } + listOfNotNull(nb.pdfFileName)).distinct().forEach {
            File(pdfDir, it).delete()
            File(pdfDir, "$it.part").delete()
            File(pdfDir, "$it.part.meta").delete()
        }
        com.noteit.app.sync.RestoreStagingCache(context.filesDir).clearNotebook(id)
        nb.thumbnailPath?.let { File(it).delete() }
        if (candidates.isNotEmpty()) deleteUnreferencedImages(candidates)
    }

    suspend fun emptyTrash() {
        notebookDao.getAllIncludingDeleted().filter { it.isDeleted && it.syncStatus != SyncStatus.PENDING_DELETE.name }
            .forEach { deletePermanently(it.id, keepCloudTombstone = true) }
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
    suspend fun cleanupOrphanedImages(): Int = withContext(Dispatchers.IO) {
        val files = imageDir.listFiles() ?: return@withContext 0
        if (files.isEmpty()) return@withContext 0
        val cutoffMs = System.currentTimeMillis() - 5 * 60 * 1000L
        val referenced = collectAllReferencedImageFileNames() ?: return@withContext 0
        val partCutoffMs = System.currentTimeMillis() - com.noteit.app.sync.RestoreStagingCache.DEFAULT_MAX_AGE_MS
        var deleted = 0
        for (file in files) {
            if (!file.isFile) continue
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
    suspend fun cleanupOrphanedPdfs(): Int = withContext(Dispatchers.IO) {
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
                val targets = mutableListOf<Pair<String, Int>>()
                sqlDb.query(
                    "SELECT id, LENGTH(contentJson) FROM pages WHERE LENGTH(contentJson) >= ?",
                    arrayOf(PageContentStorage.EXTERNALIZE_THRESHOLD_CHARS)
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        targets.add(cursor.getString(0) to cursor.getInt(1))
                    }
                }
                val chunkSize = 400_000
                for ((pageId, totalLen) in targets) {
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
                        val ref = PageContentStorage.writeIfLarge(pageId, fullJson)
                        if (PageContentStorage.isExternalRef(ref)) {
                            sqlDb.execSQL(
                                "UPDATE pages SET contentJson = ? WHERE id = ?",
                                arrayOf(ref, pageId)
                            )
                            migrated++
                        }
                    }
                }
            }
            migrated
        }
    }

    suspend fun backfillStrokeCountsIfNeeded(): Int = withContext(Dispatchers.IO) {
        var updated = 0
        runCatching {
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
        }
        updated
    }

    suspend fun updatePageStrokeCount(pageId: String, strokeCount: Int) {
        pageDao.updateStrokeCount(pageId, strokeCount)
    }

    @Volatile private var recentWrite: RecentPageWrite? = null

    internal fun recentlyWrittenContent(page: PageEntity): PageContent? = recentWrite?.matchingContent(page)

    suspend fun savePageContent(notebookId: String, pageId: String, content: PageContent): String {
        return withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val stored = PageContentStorage.writeBinary(pageId, content, now)
            PageBinaryCache.delete(pageId)
            db.withTransaction {
                pageDao.updateContent(pageId, stored, content.strokes.size, now)
                notebookDao.markDirty(notebookId, SyncStatus.DIRTY.name, now)
                // Publish before Room dispatches the invalidation to the other pane.
                recentWrite = RecentPageWrite(notebookId, pageId, now, stored, content)
            }
            stored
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
        onStored: ((String) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        persistScope.launch {
            val stored = savePageContent(notebookId, pageId, content)
            onStored?.invoke(stored)
            onComplete?.invoke()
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
        val copy = src.copy(
            id = newPageId,
            pageIndex = insertAt,
            contentJson = PageContentStorage.cloneExternalIfNeeded(src.contentJson, newPageId),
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
            deletedJson?.let { PageContentStorage.deleteExternalFile(it) }
            PageBinaryCache.delete(pageId)
            orphanPdfToDelete?.let { runCatching { File(pdfDir, it).delete() } }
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
        penPresetDao.clearAll()
        penPresetDao.upsertAll(presets)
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
        syncedBlockDao.upsert(SyncedBlockEntity(syncGroupId, json, updatedAt))
        syncMeta?.markSyncedBlocksDirty()
        notifyChanged()
    }

    suspend fun upsertSyncedBlockEntities(items: List<SyncedBlockEntity>) {
        if (items.isEmpty()) return
        syncedBlockDao.upsertAll(items)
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
            val source = File(imageDir, sourceFileName)
            if (!source.exists()) return@runCatching null
            val fileName = "img_${UUID.randomUUID()}.png"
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
    ) = db.withTransaction {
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
        if (pages != null) {
            check(pages.isNotEmpty() && pages.all { it.notebookId == synced.id })
            pageDao.deleteByNotebookId(synced.id)
            pageDao.insertDownloaded(pages)
        }
        notebookDao.putBase(NotebookBase(synced.id, fingerprints))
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
    suspend fun updateThumbnail(notebookId: String, path: String?) = notebookDao.updateThumbnail(notebookId, path)

    companion object {
        const val RECOVERY = "LOCAL_RECOVERY"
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
