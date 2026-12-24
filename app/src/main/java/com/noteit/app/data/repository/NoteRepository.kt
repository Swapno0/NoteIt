package com.noteit.app.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import androidx.room.withTransaction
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
import java.util.UUID

class NoteRepository(
    private val context: Context,
    private val db: NoteItDatabase
) {
    private val folderDao = db.folderDao()
    private val notebookDao = db.notebookDao()
    private val pageDao = db.pageDao()
    private val penPresetDao = db.penPresetDao()
    private val syncedBlockDao = db.syncedBlockDao()
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val externalizeMutex = Mutex()

    var onLocalDataChanged: (() -> Unit)? = null

    private fun notifyChanged() {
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
        notifyChanged()
        return folder
    }

    suspend fun updateFolderAppearance(id: String, name: String, color: String) {
        folderDao.setAppearance(id, name, color, SyncStatus.DIRTY.name, System.currentTimeMillis())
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
            val notebooks = notebookDao.getAllIncludingDeleted().filter { it.folderId == id }
            notebooks.forEach {
                notebookDao.moveToFolder(it.id, null, SyncStatus.DIRTY.name, now)
            }
            val childFolders = folderDao.getAllActive().filter { it.parentFolderId == id }
            childFolders.forEach {
                folderDao.update(it.copy(parentFolderId = null, syncStatus = SyncStatus.DIRTY.name, updatedAt = now))
            }
            db.userDatabaseDao().moveChildrenToRoot(id, SyncStatus.DIRTY.name, now)
            folderDao.markDeleted(id, SyncStatus.DIRTY.name, now)
        }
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

    suspend fun duplicateNotebook(notebookId: String): NotebookEntity? {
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

        val copy = src.copy(
            id = newId,
            title = "${src.title} (Copy)",
            pdfFileName = newPdfName,
            driveFileId = null,
            drivePdfFileId = null,
            syncStatus = SyncStatus.DIRTY.name,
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
                    contentJson = PageContentStorage.cloneExternalIfNeeded(p.contentJson, newPageId),
                    updatedAt = now
                )
            }
        )
        notifyChanged()
        return copy
    }

    /**
     * Creates a conflict copy without triggering `notifyChanged()` so an in-flight sync
     * never gets cancelled or re-triggered by its own conflict resolution.
     */
    suspend fun createConflictCopySilent(notebookId: String, conflictTitle: String): NotebookEntity? {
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

        val copy = src.copy(
            id = newId,
            title = conflictTitle.trim().ifEmpty { "${src.title} (Conflict)" },
            pdfFileName = newPdfName,
            driveFileId = null,
            drivePdfFileId = null,
            driveSourcePdfFileId = null,
            syncStatus = SyncStatus.DIRTY.name,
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
                    contentJson = PageContentStorage.cloneExternalIfNeeded(p.contentJson, newPageId),
                    updatedAt = now
                )
            }
        )
        return copy
    }

    /**
     * Removes unsynced accidental `(Conflict)` copies whose pages are 100% identical to an active original notebook.
     */
    suspend fun pruneIdenticalUnsyncedConflictCopies(): Int {
        val active = notebookDao.getAllActive()
        val originalsByTitle = active
            .filterNot { it.title.endsWith(" (Conflict)") }
            .groupBy { it.title }
        val conflictCandidates = active.filter {
            it.title.endsWith(" (Conflict)") && it.driveFileId == null
        }
        var removed = 0
        for (nb in conflictCandidates) {
            val baseTitle = nb.title.removeSuffix(" (Conflict)")
            val matchingOriginals = originalsByTitle[baseTitle]?.filter { it.id != nb.id }.orEmpty()
            if (matchingOriginals.isEmpty()) continue
            val candidatePages = pageDao.getPages(nb.id).sortedBy { it.pageIndex }
            val isExactDuplicate = matchingOriginals.any { orig ->
                val origPages = pageDao.getPages(orig.id).sortedBy { it.pageIndex }
                nb.coverColorHex == orig.coverColorHex && candidatePages.size == origPages.size && candidatePages.indices.all { i ->
                    val a = candidatePages[i]
                    val b = origPages[i]
                    a.pageIndex == b.pageIndex &&
                        a.template == b.template &&
                        a.bookmarkLabel == b.bookmarkLabel && a.bookmarkColorHex == b.bookmarkColorHex &&
                        a.paperColorHex == b.paperColorHex &&
                        PageContentSerializer.decodeOrNull(a.contentJson)?.let { it == PageContentSerializer.decodeOrNull(b.contentJson) } == true
                }
            }
            if (isExactDuplicate) {
                deletePermanently(nb.id)
                removed++
            }
        }
        return removed
    }

    suspend fun moveNotebookToFolder(id: String, folderId: String?) {
        notebookDao.moveToFolder(id, folderId, SyncStatus.DIRTY.name, System.currentTimeMillis())
        notifyChanged()
    }

    suspend fun setFavorite(id: String, favorite: Boolean) {
        notebookDao.setFavorite(id, favorite, SyncStatus.DIRTY.name, System.currentTimeMillis())
        notifyChanged()
    }

    suspend fun moveToTrash(id: String) {
        val existing = notebookDao.getById(id)
        val now = maxOf(
            System.currentTimeMillis(),
            (existing?.updatedAt ?: 0L) + 1L,
            (existing?.lastSyncedAt ?: 0L) + 1L
        )
        notebookDao.moveToTrash(id, SyncStatus.DIRTY.name, now)
        notifyChanged()
    }

    suspend fun restoreFromTrash(id: String) {
        val existing = notebookDao.getById(id)
        val now = maxOf(
            System.currentTimeMillis(),
            (existing?.updatedAt ?: 0L) + 1L,
            (existing?.lastSyncedAt ?: 0L) + 1L
        )
        notebookDao.restoreFromTrash(id, SyncStatus.DIRTY.name, now)
        notifyChanged()
    }

    suspend fun deletePermanently(id: String, keepCloudTombstone: Boolean = false) {
        val nb = notebookDao.getById(id)
        val pdfsToDelete = mutableSetOf<String>()
        nb?.pdfFileName?.let { pdfsToDelete.add(it) }
        nb?.thumbnailPath?.let { File(it).delete() }
        val candidateImageNames = mutableSetOf<String>()
        runCatching {
            pageDao.getPages(id).forEach { p ->
                p.pdfFileName?.let { pdfsToDelete.add(it) }
                runCatching {
                    PageContentSerializer.decode(p.contentJson).images.forEach { img ->
                        candidateImageNames.add(img.fileName)
                    }
                }
                PageContentStorage.deleteExternalFile(p.contentJson)
            }
        }
        pdfsToDelete.forEach { runCatching { File(pdfDir, it).delete() } }
        pageDao.deleteByNotebookId(id)
        val needsCloudDelete = keepCloudTombstone && nb != null && (
            nb.driveFileId != null ||
                nb.driveSourcePdfFileId != null ||
                nb.drivePdfFileId != null ||
                nb.lastSyncedAt > 0L
            )
        if (needsCloudDelete && nb != null) {
            val now = maxOf(System.currentTimeMillis(), nb.updatedAt + 1L, nb.lastSyncedAt + 1L)
            notebookDao.markPendingDelete(id, SyncStatus.PENDING_DELETE.name, now)
            notifyChanged()
        } else {
            notebookDao.hardDelete(id)
        }
        if (candidateImageNames.isNotEmpty()) {
            deleteUnreferencedImages(candidateImageNames)
        }
    }

    suspend fun emptyTrash() {
        val trashed = notebookDao.getAllIncludingDeleted().filter {
            it.isDeleted &&
                it.syncStatus != SyncStatus.PENDING_DELETE.name &&
                (!it.isDatabaseNotebook || it.driveFileId == null)
        }
        trashed.forEach { deletePermanently(it.id, keepCloudTombstone = true) }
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
        var deleted = 0
        for (file in files) {
            if (file.isFile && file.lastModified() < cutoffMs && file.name !in referenced) {
                if (file.delete()) deleted++
            }
        }
        deleted
    }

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

    suspend fun savePageContent(notebookId: String, pageId: String, content: PageContent): String = withContext(Dispatchers.IO) {
        savePageContentEncoded(notebookId, pageId, PageContentSerializer.encode(content), content.strokes.size)
    }

    suspend fun savePageContentEncoded(
        notebookId: String,
        pageId: String,
        encodedJson: String,
        strokeCount: Int = 0
    ): String = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val stored = PageContentStorage.writeIfLarge(pageId, encodedJson, now)
        pageDao.updateContent(pageId, stored, strokeCount, now)
        notebookDao.markDirty(notebookId, SyncStatus.DIRTY.name, now)
        stored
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
        pageDao.updateStyle(pageId, template.name, paperColorHex, now)
        notebookDao.markDirty(notebookId, SyncStatus.DIRTY.name, now)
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

    suspend fun importImageFromUri(uri: Uri, maxDimensionPx: Int = 2560): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            } ?: return@runCatching null

            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return@runCatching null

            val orientation = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    ExifInterface(input).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            // Small, upright images can be copied verbatim without re-encoding.
            if (maxOf(srcW, srcH) <= maxDimensionPx && orientation == ExifInterface.ORIENTATION_NORMAL) {
                val fileName = "img_${UUID.randomUUID()}.png"
                val target = File(imageDir, fileName)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output ->
                        input.copyTo(output)
                    }
                } ?: return@runCatching null
                return@runCatching fileName
            }

            var sampleSize = 1
            val maxSrc = maxOf(srcW, srcH)
            while ((maxSrc / sampleSize) > maxDimensionPx * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawBitmap = context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            } ?: return@runCatching null

            var working: Bitmap = rawBitmap
            var finalBitmap: Bitmap = rawBitmap
            try {
                val matrix = Matrix()
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
                }
                val longest = maxOf(working.width, working.height)
                if (longest > maxDimensionPx) {
                    val scale = maxDimensionPx.toFloat() / longest.toFloat()
                    matrix.postScale(scale, scale)
                }
                if (!matrix.isIdentity) {
                    finalBitmap = Bitmap.createBitmap(working, 0, 0, working.width, working.height, matrix, true)
                }
                val hasAlpha = finalBitmap.hasAlpha()
                val ext = if (hasAlpha) "png" else "jpg"
                val fileName = "img_${UUID.randomUUID()}.$ext"
                val target = File(imageDir, fileName)
                target.outputStream().use { out ->
                    val ok = if (hasAlpha) {
                        finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    } else {
                        finalBitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    if (!ok) return@runCatching null
                }
                fileName
            } finally {
                if (finalBitmap !== rawBitmap && !finalBitmap.isRecycled) {
                    finalBitmap.recycle()
                }
                if (!rawBitmap.isRecycled) {
                    rawBitmap.recycle()
                }
            }
        }.getOrNull()
    }

    suspend fun saveBitmapAsImage(bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = "capture_${UUID.randomUUID()}.png"
            val target = File(imageDir, fileName)
            target.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return@runCatching null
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
            source.copyTo(target, overwrite = true)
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
    suspend fun upsertSyncedNotebook(notebook: NotebookEntity, pages: List<PageEntity>) {
        notebookDao.upsert(notebook)
        pageDao.deleteByNotebookId(notebook.id)
        pageDao.upsertAll(pages)
    }
    suspend fun updateNotebookSyncState(notebook: NotebookEntity) {
        notebookDao.updateSyncMetadata(
            id = notebook.id,
            driveFileId = notebook.driveFileId,
            drivePdfFileId = notebook.drivePdfFileId,
            driveSourcePdfFileId = notebook.driveSourcePdfFileId,
            syncStatus = notebook.syncStatus,
            lastSyncedAt = notebook.lastSyncedAt
        )
    }
    suspend fun updateNotebookDrivePdfFileId(id: String, drivePdfFileId: String?) {
        notebookDao.updateDrivePdfFileId(id, drivePdfFileId)
    }
    suspend fun updateThumbnail(notebookId: String, path: String?) = notebookDao.updateThumbnail(notebookId, path)

    companion object {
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
