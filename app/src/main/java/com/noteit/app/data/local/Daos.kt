package com.noteit.app.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
    @Query("UPDATE folders SET name = :name, colorHex = :color, syncStatus = :status, updatedAt = :now WHERE id = :id AND isDeleted = 0")
    suspend fun setAppearance(id: String, name: String, color: String, status: String, now: Long)

    @Query("SELECT * FROM folders WHERE isDeleted = 0 ORDER BY name COLLATE NOCASE ASC")
    fun observeAllActive(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE isDeleted = 0")
    suspend fun getAllActive(): List<FolderEntity>

    @Query("SELECT * FROM folders")
    suspend fun getAllIncludingDeleted(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): FolderEntity?

    @Query("SELECT * FROM folders WHERE driveFolderId = :driveFolderId LIMIT 1")
    suspend fun getByDriveId(driveFolderId: String): FolderEntity?

    @Upsert
    suspend fun upsert(folder: FolderEntity)

    @Update
    suspend fun update(folder: FolderEntity)

    @Query("UPDATE folders SET isDeleted = 1, syncStatus = :status, updatedAt = :now WHERE id = :id")
    suspend fun markDeleted(id: String, status: String, now: Long)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun hardDelete(id: String)

    @Query("UPDATE folders SET driveFolderId = NULL, lastSyncedAt = 0, syncStatus = 'LOCAL_ONLY'")
    suspend fun clearSyncBindings()
}

@Dao
interface NotebookDao {
    @Query("UPDATE notebooks SET title = :title, coverColorHex = :color, localRevision = localRevision + 1, syncStatus = :status, updatedAt = :now WHERE id = :id AND isDeleted = 0")
    suspend fun setAppearance(id: String, title: String, color: String, status: String, now: Long)

    @Query("SELECT * FROM notebooks WHERE isDeleted = 0 ORDER BY updatedAt DESC")
    fun observeAllActive(): Flow<List<NotebookEntity>>

    @Query("SELECT * FROM notebooks WHERE isDeleted = 0 AND isDatabaseNotebook = 0 ORDER BY updatedAt DESC")
    fun observeLibraryActive(): Flow<List<NotebookEntity>>

    @Query("SELECT * FROM notebooks WHERE isDeleted = 1 AND syncStatus != 'PENDING_DELETE' ORDER BY updatedAt DESC")
    fun observeTrash(): Flow<List<NotebookEntity>>

    @Query("SELECT * FROM notebooks WHERE isDeleted = 1 AND isDatabaseNotebook = 0 AND syncStatus != 'PENDING_DELETE' ORDER BY updatedAt DESC")
    fun observeLibraryTrash(): Flow<List<NotebookEntity>>

    @Query("SELECT * FROM notebooks WHERE isDeleted = 0")
    suspend fun getAllActive(): List<NotebookEntity>

    @Query("SELECT * FROM notebooks WHERE isDeleted = 0 AND isDatabaseNotebook = 0")
    suspend fun getLibraryActive(): List<NotebookEntity>

    @Query("SELECT * FROM notebooks")
    suspend fun getAllIncludingDeleted(): List<NotebookEntity>

    @Query("SELECT * FROM notebooks WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<NotebookEntity?>

    @Query("SELECT * FROM notebooks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): NotebookEntity?

    @Query("SELECT * FROM notebooks WHERE driveFileId = :driveFileId LIMIT 1")
    suspend fun getByDriveFileId(driveFileId: String): NotebookEntity?

    @Upsert
    suspend fun upsert(notebook: NotebookEntity)

    @Query("SELECT * FROM notebook_events")
    suspend fun events(): List<NotebookEvent>

    @Query("SELECT * FROM notebook_events WHERE notebookId = :id")
    suspend fun eventsFor(id: String): List<NotebookEvent>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun appendEvents(events: List<NotebookEvent>)

    @Query("DELETE FROM notebook_events WHERE notebookId = :notebookId")
    suspend fun deleteEventsFor(notebookId: String)

    @Query("DELETE FROM notebook_events WHERE notebookId = :notebookId AND tag = :tag AND operation IN ('TRASH', 'RESTORE')")
    suspend fun deleteResolvedEventsForTag(notebookId: String, tag: String)

    @Query("SELECT fingerprints FROM notebook_bases WHERE notebookId = :id")
    suspend fun base(id: String): String?

    @Upsert
    suspend fun putBase(base: NotebookBase)

    @Query("DELETE FROM notebook_bases WHERE notebookId = :id")
    suspend fun deleteBase(id: String)

    @Query("UPDATE notebooks SET drivePdfFileId = :drivePdfFileId WHERE id = :id")
    suspend fun updateDrivePdfFileId(id: String, drivePdfFileId: String?)

    @Query(
        "UPDATE notebooks SET driveFileId = :driveFileId, remoteRevision = :remoteRevision, " +
            "driveSourcePdfFileId = COALESCE(:driveSourcePdfFileId, driveSourcePdfFileId), " +
            "lastSyncedAt = :lastSyncedAt, syncStatus = :syncStatus WHERE id = :id"
    )
    suspend fun updateSyncMetadata(
        id: String,
        driveFileId: String,
        remoteRevision: String,
        driveSourcePdfFileId: String?,
        lastSyncedAt: Long,
        syncStatus: String
    )

    @Update
    suspend fun update(notebook: NotebookEntity)

    @Query("UPDATE notebooks SET isDeleted = :deleted, localRevision = localRevision + 1 WHERE id = :id AND isDeleted != :deleted")
    suspend fun setTrashed(id: String, deleted: Boolean)

    @Query("UPDATE notebooks SET isFavorite = :favorite, localRevision = localRevision + 1, syncStatus = :status, updatedAt = :now WHERE id = :id AND isDeleted = 0")
    suspend fun setFavorite(id: String, favorite: Boolean, status: String, now: Long)

    @Query("UPDATE notebooks SET folderId = :folderId, localRevision = localRevision + 1, syncStatus = :status, updatedAt = :now WHERE id = :id AND isDeleted = 0")
    suspend fun moveToFolder(id: String, folderId: String?, status: String, now: Long)

    @Query("UPDATE notebooks SET lastOpenedAt = :now WHERE id = :id")
    suspend fun touchLastOpened(id: String, now: Long)

    @Query("UPDATE notebooks SET pageCount = :count, localRevision = localRevision + 1, syncStatus = :status, updatedAt = :now WHERE id = :id")
    suspend fun updatePageCountAndDirty(id: String, count: Int, status: String, now: Long)

    @Query("UPDATE notebooks SET localRevision = localRevision + 1, syncStatus = :status, updatedAt = :now WHERE id = :id")
    suspend fun markDirty(id: String, status: String, now: Long)

    @Query("UPDATE notebooks SET isDeleted = 1, folderId = NULL, localRevision = localRevision + 1, syncStatus = :status, updatedAt = :now, pageCount = 0, pdfFileName = NULL, thumbnailPath = NULL WHERE id = :id")
    suspend fun markPendingDelete(id: String, status: String, now: Long)

    @Query("DELETE FROM notebooks WHERE id = :id")
    suspend fun hardDelete(id: String)

    @Query("DELETE FROM notebooks WHERE isDeleted = 1 AND syncStatus != 'PENDING_DELETE'")
    suspend fun emptyTrash()

    @Query("UPDATE notebooks SET driveFileId = NULL, remoteRevision = NULL, drivePdfFileId = NULL, driveSourcePdfFileId = NULL, lastSyncedAt = 0, syncStatus = 'LOCAL_ONLY'")
    suspend fun clearSyncBindings()

    @Query("DELETE FROM notebook_bases")
    suspend fun clearAllBases()

    @Query("DELETE FROM notebook_events")
    suspend fun clearAllEvents()
}

data class PageDimensions(
    val widthPt: Float,
    val heightPt: Float
)

@Dao
interface PageDao {
    @Query("UPDATE pages SET bookmarkLabel = :label, bookmarkColorHex = :color, updatedAt = :now WHERE id = :pageId AND notebookId = :notebookId AND EXISTS (SELECT 1 FROM notebooks WHERE id = :notebookId AND isDeleted = 0)")
    suspend fun setBookmark(notebookId: String, pageId: String, label: String?, color: String?, now: Long): Int

    @Query("SELECT * FROM pages WHERE notebookId = :notebookId ORDER BY pageIndex ASC")
    fun observePages(notebookId: String): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE notebookId = :notebookId ORDER BY pageIndex ASC")
    suspend fun getPages(notebookId: String): List<PageEntity>

    @Query("SELECT * FROM pages WHERE id = :pageId LIMIT 1")
    suspend fun getById(pageId: String): PageEntity?

    @Query("SELECT contentJson FROM pages WHERE contentJson LIKE '@file:sync-%'")
    suspend fun stagedPageReferences(): List<String>

    @Query("SELECT contentJson FROM pages WHERE contentJson LIKE '@file:%'")
    suspend fun allExternalPageReferences(): List<String>

    @Query("SELECT DISTINCT notebookId FROM pages")
    suspend fun notebookIdsWithPages(): List<String>

    @Insert
    suspend fun insertDownloaded(pages: List<PageEntity>)

    @Query("SELECT COUNT(*) FROM pages WHERE notebookId = :notebookId")
    suspend fun countPages(notebookId: String): Int

    @Query("SELECT widthPt, heightPt FROM pages WHERE notebookId = :notebookId ORDER BY pageIndex DESC LIMIT 1")
    suspend fun getLastPageDimensions(notebookId: String): PageDimensions?

    @Query("SELECT id FROM pages WHERE notebookId = :notebookId AND pageIndex = :pageIndex LIMIT 1")
    suspend fun getPageIdAtIndex(notebookId: String, pageIndex: Int): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(page: PageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(pages: List<PageEntity>)

    @Query("UPDATE pages SET contentJson = :contentJson, strokeCount = :strokeCount, updatedAt = :now WHERE id = :pageId")
    suspend fun updateContent(pageId: String, contentJson: String, strokeCount: Int, now: Long)

    @Query("UPDATE pages SET strokeCount = :strokeCount WHERE id = :pageId")
    suspend fun updateStrokeCount(pageId: String, strokeCount: Int)

    @Query("UPDATE pages SET template = :template, paperColorHex = :paperColorHex, updatedAt = :now WHERE id = :pageId")
    suspend fun updateStyle(pageId: String, template: String, paperColorHex: String, now: Long)

    @Query("UPDATE pages SET pageIndex = pageIndex + 1 WHERE notebookId = :notebookId AND pageIndex >= :fromIndex")
    suspend fun shiftPageIndicesUp(notebookId: String, fromIndex: Int)

    @Query("UPDATE pages SET pageIndex = pageIndex + :delta WHERE notebookId = :notebookId AND pageIndex >= :fromIndex")
    suspend fun shiftPageIndicesUpBy(notebookId: String, fromIndex: Int, delta: Int)

    @Query("UPDATE pages SET pageIndex = pageIndex - 1 WHERE notebookId = :notebookId AND pageIndex > :afterIndex")
    suspend fun shiftPageIndicesDown(notebookId: String, afterIndex: Int)

    @Query("UPDATE pages SET pageIndex = pageIndex + 1 WHERE notebookId = :notebookId AND pageIndex >= :startIndex AND pageIndex <= :endIndex")
    suspend fun shiftPageRangeUp(notebookId: String, startIndex: Int, endIndex: Int)

    @Query("UPDATE pages SET pageIndex = pageIndex - 1 WHERE notebookId = :notebookId AND pageIndex >= :startIndex AND pageIndex <= :endIndex")
    suspend fun shiftPageRangeDown(notebookId: String, startIndex: Int, endIndex: Int)

    @Query("UPDATE pages SET pageIndex = :newIndex, updatedAt = :now WHERE id = :pageId")
    suspend fun updatePageIndex(pageId: String, newIndex: Int, now: Long)

    @Query("DELETE FROM pages WHERE id = :pageId")
    suspend fun deleteById(pageId: String)

    @Query("DELETE FROM pages WHERE notebookId = :notebookId")
    suspend fun deleteByNotebookId(notebookId: String)
}

@Dao
interface PenPresetDao {
    @Query("SELECT * FROM pen_presets ORDER BY sortOrder ASC")
    fun observeAll(): Flow<List<PenPresetEntity>>

    @Query("SELECT * FROM pen_presets ORDER BY sortOrder ASC")
    suspend fun getAll(): List<PenPresetEntity>

    @Query("SELECT COUNT(*) FROM pen_presets")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(preset: PenPresetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(presets: List<PenPresetEntity>)

    @Delete
    suspend fun delete(preset: PenPresetEntity)

    @Query("DELETE FROM pen_presets WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM pen_presets")
    suspend fun clearAll()
}

@Dao
interface SyncedBlockDao {
    @Query("SELECT * FROM synced_blocks")
    fun observeAll(): Flow<List<SyncedBlockEntity>>

    @Query("SELECT * FROM synced_blocks")
    suspend fun getAll(): List<SyncedBlockEntity>

    @Query("SELECT * FROM synced_blocks WHERE syncGroupId = :id LIMIT 1")
    suspend fun getById(id: String): SyncedBlockEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SyncedBlockEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<SyncedBlockEntity>)
}

@Dao
interface UserDatabaseDao {
    @Query("UPDATE user_databases SET folderId = :folderId, syncStatus = :status, updatedAt = :now WHERE id = :id AND isDeleted = 0")
    suspend fun moveToFolder(id: String, folderId: String?, status: String, now: Long)

    @Query("UPDATE user_databases SET folderId = NULL, syncStatus = :status, updatedAt = :now WHERE folderId = :folderId AND isDeleted = 0")
    suspend fun moveChildrenToRoot(folderId: String, status: String, now: Long)

    @Query("SELECT * FROM user_databases WHERE isDeleted = 0 ORDER BY createdAt ASC")
    fun observeAllActive(): Flow<List<UserDatabaseEntity>>

    @Query("SELECT * FROM user_databases WHERE id = :id AND isDeleted = 0 LIMIT 1")
    fun observeById(id: String): Flow<UserDatabaseEntity?>

    @Query("SELECT * FROM user_databases WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): UserDatabaseEntity?

    @Query("SELECT * FROM user_databases")
    suspend fun getAllIncludingDeleted(): List<UserDatabaseEntity>

    @Query("SELECT * FROM user_databases WHERE isDeleted = 0")
    suspend fun getAllActive(): List<UserDatabaseEntity>

    @Upsert
    suspend fun upsert(database: UserDatabaseEntity)

    @Query(
        "UPDATE user_databases SET driveFileId = :driveFileId, syncStatus = :syncStatus, " +
            "lastSyncedAt = :lastSyncedAt WHERE id = :id"
    )
    suspend fun updateSyncMetadata(id: String, driveFileId: String?, syncStatus: String, lastSyncedAt: Long)

    @Query("UPDATE user_databases SET syncStatus = :syncStatus, updatedAt = :now WHERE id = :id")
    suspend fun markDirty(id: String, syncStatus: String, now: Long)

    @Query("UPDATE user_databases SET isDeleted = 1, syncStatus = :syncStatus, updatedAt = :now WHERE id = :id")
    suspend fun markDeleted(id: String, syncStatus: String, now: Long)

    @Query("DELETE FROM user_databases WHERE id = :id")
    suspend fun hardDelete(id: String)

    @Query("UPDATE user_databases SET driveFileId = NULL, lastSyncedAt = 0, syncStatus = 'LOCAL_ONLY'")
    suspend fun clearSyncBindings()
}

@Dao
interface DatabaseRowDao {
    @Query("SELECT * FROM database_rows WHERE databaseId = :databaseId AND isDeleted = 0 ORDER BY sortOrder ASC, createdAt ASC")
    fun observeActiveByDatabase(databaseId: String): Flow<List<DatabaseRowEntity>>

    @Query("SELECT * FROM database_rows WHERE databaseId = :databaseId AND isDeleted = 0 ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getActiveByDatabase(databaseId: String): List<DatabaseRowEntity>

    @Query("SELECT * FROM database_rows WHERE databaseId = :databaseId")
    suspend fun getAllByDatabaseIncludingDeleted(databaseId: String): List<DatabaseRowEntity>

    @Query("SELECT * FROM database_rows WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DatabaseRowEntity?

    @Query(
        "SELECT r.* FROM database_rows r " +
            "INNER JOIN user_databases d ON d.id = r.databaseId " +
            "WHERE r.isDeleted = 0 AND d.isDeleted = 0 AND d.showInCalendar = 1 " +
            "AND r.primaryDateEpochDay IS NOT NULL " +
            "AND r.primaryDateEpochDay <= :endEpochDay " +
            "AND COALESCE(r.primaryEndDateEpochDay, r.primaryDateEpochDay) >= :startEpochDay"
    )
    fun observeDatedRowsInWindow(startEpochDay: Long, endEpochDay: Long): Flow<List<DatabaseRowEntity>>

    @Query("SELECT MAX(sortOrder) FROM database_rows WHERE databaseId = :databaseId")
    suspend fun maxSortOrder(databaseId: String): Int?

    @Upsert
    suspend fun upsert(row: DatabaseRowEntity)

    @Upsert
    suspend fun upsertAll(rows: List<DatabaseRowEntity>)

    @Query("UPDATE database_rows SET isDeleted = 1, updatedAt = :now WHERE id = :id")
    suspend fun markDeleted(id: String, now: Long)

    @Query("DELETE FROM database_rows WHERE id = :id")
    suspend fun hardDelete(id: String)

    @Query("DELETE FROM database_rows WHERE databaseId = :databaseId")
    suspend fun deleteByDatabaseId(databaseId: String)
}

@Dao
interface CalendarEventDao {
    @Query(
        "SELECT * FROM calendar_events WHERE isDeleted = 0 AND recurrenceRule = 'NONE' " +
            "AND startDateEpochDay <= :endEpochDay AND endDateEpochDay >= :startEpochDay " +
            "ORDER BY startDateEpochDay ASC, COALESCE(startTimeMinutes, -1) ASC"
    )
    fun observeInWindow(startEpochDay: Long, endEpochDay: Long): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_events WHERE isDeleted = 0 AND recurrenceRule != 'NONE'")
    fun observeRecurringActive(): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_events")
    suspend fun getAllIncludingDeleted(): List<CalendarEventEntity>

    @Query("SELECT * FROM calendar_events WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CalendarEventEntity?

    @Upsert
    suspend fun upsert(event: CalendarEventEntity)

    @Upsert
    suspend fun upsertAll(events: List<CalendarEventEntity>)

    @Query("UPDATE calendar_events SET isDeleted = 1, updatedAt = :now WHERE id = :id")
    suspend fun markDeleted(id: String, now: Long)

    @Query("DELETE FROM calendar_events WHERE id = :id")
    suspend fun hardDelete(id: String)
}

@Dao
interface SyncMetadataDao {
    @Query("SELECT value FROM sync_metadata WHERE key = :key LIMIT 1")
    suspend fun getValue(key: String): String?

    @Query("SELECT * FROM sync_metadata")
    suspend fun getAll(): List<SyncMetadataEntity>

    @Upsert
    suspend fun upsert(entry: SyncMetadataEntity)

    @Upsert
    suspend fun upsertAll(entries: List<SyncMetadataEntity>)

    @Query("DELETE FROM sync_metadata WHERE key = :key")
    suspend fun deleteKey(key: String)

    @Query("DELETE FROM sync_metadata")
    suspend fun clearAll()
}
