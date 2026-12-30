package com.noteit.app.sync

import android.content.Context
import androidx.room.withTransaction
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.local.SyncMetadataEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Room-backed sync metadata store (`sync_metadata` table in NoteItDatabase v8).
 *
 * All reads/writes are `suspend` so they run off the Main UI thread and automatically participate
 * in any enclosing `db.withTransaction { ... }` (eliminating Room/SharedPreferences split-brain).
 * Performs a one-time idempotent migration from legacy `noteit_sync_meta` SharedPreferences.
 */
class SyncMetadataStore(
    context: Context,
    private val db: NoteItDatabase
) {
    private val legacyPrefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val dao = db.syncMetadataDao()
    private val migrationMutex = Mutex()
    @Volatile private var migrated = false

    private suspend fun ensureMigrated() {
        if (migrated) return
        migrationMutex.withLock {
            if (migrated) return
            db.withTransaction {
                if (dao.getValue(KEY_MIGRATED_FROM_PREFS) == "1") {
                    migrated = true
                    return@withTransaction
                }
                val entries = ArrayList<SyncMetadataEntity>()
                for ((k, v) in legacyPrefs.all) {
                    if (k == KEY_MIGRATED_FROM_PREFS || v == null) continue
                    entries.add(SyncMetadataEntity(k, v.toString()))
                }
                entries.add(SyncMetadataEntity(KEY_MIGRATED_FROM_PREFS, "1"))
                dao.upsertAll(entries)
                migrated = true
            }
        }
    }

    private suspend fun getString(key: String): String? {
        ensureMigrated()
        return dao.getValue(key)
    }

    private suspend fun putString(key: String, value: String?) {
        ensureMigrated()
        if (value == null) dao.deleteKey(key) else dao.upsert(SyncMetadataEntity(key, value))
    }

    private suspend fun getBoolean(key: String): Boolean = getString(key) == "true"

    private suspend fun getLong(key: String): Long? = getString(key)?.toLongOrNull()

    private suspend fun markCategoryDirty(dirtyKey: String, genKey: String) {
        ensureMigrated()
        db.withTransaction {
            val nextGen = (dao.getValue(genKey)?.toLongOrNull() ?: 0L) + 1L
            dao.upsertAll(
                listOf(
                    SyncMetadataEntity(dirtyKey, "true"),
                    SyncMetadataEntity(genKey, nextGen.toString())
                )
            )
        }
    }

    private suspend fun clearCategoryDirtyIfUnchanged(
        dirtyKey: String,
        genKey: String,
        expectedGeneration: Long
    ): Boolean {
        ensureMigrated()
        return db.withTransaction {
            val current = dao.getValue(genKey)?.toLongOrNull() ?: 0L
            if (!shouldClearDirty(current, expectedGeneration)) return@withTransaction false
            dao.upsert(SyncMetadataEntity(dirtyKey, "false"))
            true
        }
    }

    suspend fun getFoldersRevision(): String? = getString(KEY_FOLDERS_REV)
    suspend fun setFoldersRevision(rev: String?) = putString(KEY_FOLDERS_REV, rev)
    suspend fun getFoldersDirtyGeneration(): Long = getLong(KEY_FOLDERS_DIRTY_GEN) ?: 0L
    suspend fun isFoldersDirty(): Boolean = getBoolean(KEY_FOLDERS_DIRTY)
    suspend fun markFoldersDirty() = markCategoryDirty(KEY_FOLDERS_DIRTY, KEY_FOLDERS_DIRTY_GEN)
    suspend fun clearFoldersDirty() = putString(KEY_FOLDERS_DIRTY, "false")
    suspend fun clearFoldersDirtyIfUnchanged(expectedGeneration: Long): Boolean =
        clearCategoryDirtyIfUnchanged(KEY_FOLDERS_DIRTY, KEY_FOLDERS_DIRTY_GEN, expectedGeneration)

    suspend fun getCalendarRevision(): String? = getString(KEY_CALENDAR_REV)
    suspend fun setCalendarRevision(rev: String?) = putString(KEY_CALENDAR_REV, rev)
    suspend fun getCalendarDirtyGeneration(): Long = getLong(KEY_CALENDAR_DIRTY_GEN) ?: 0L
    suspend fun isCalendarDirty(): Boolean = getBoolean(KEY_CALENDAR_DIRTY)
    suspend fun markCalendarDirty() = markCategoryDirty(KEY_CALENDAR_DIRTY, KEY_CALENDAR_DIRTY_GEN)
    suspend fun clearCalendarDirty() = putString(KEY_CALENDAR_DIRTY, "false")
    suspend fun clearCalendarDirtyIfUnchanged(expectedGeneration: Long): Boolean =
        clearCategoryDirtyIfUnchanged(KEY_CALENDAR_DIRTY, KEY_CALENDAR_DIRTY_GEN, expectedGeneration)

    suspend fun getSyncedBlocksRevision(): String? = getString(KEY_SYNCED_BLOCKS_REV)
    suspend fun setSyncedBlocksRevision(rev: String?) = putString(KEY_SYNCED_BLOCKS_REV, rev)
    suspend fun getSyncedBlocksDirtyGeneration(): Long = getLong(KEY_SYNCED_BLOCKS_DIRTY_GEN) ?: 0L
    suspend fun isSyncedBlocksDirty(): Boolean = getBoolean(KEY_SYNCED_BLOCKS_DIRTY)
    suspend fun markSyncedBlocksDirty() = markCategoryDirty(KEY_SYNCED_BLOCKS_DIRTY, KEY_SYNCED_BLOCKS_DIRTY_GEN)
    suspend fun clearSyncedBlocksDirty() = putString(KEY_SYNCED_BLOCKS_DIRTY, "false")
    suspend fun clearSyncedBlocksDirtyIfUnchanged(expectedGeneration: Long): Boolean =
        clearCategoryDirtyIfUnchanged(KEY_SYNCED_BLOCKS_DIRTY, KEY_SYNCED_BLOCKS_DIRTY_GEN, expectedGeneration)

    suspend fun getDatabaseRevision(dbId: String): String? = getString("$PREFIX_DB_REV$dbId")
    suspend fun setDatabaseRevision(dbId: String, rev: String?) = putString("$PREFIX_DB_REV$dbId", rev)
    suspend fun clearDatabaseRevision(dbId: String) = putString("$PREFIX_DB_REV$dbId", null)

    suspend fun getDatabaseMetaUpdatedAt(dbId: String): Long? = getLong("$PREFIX_DB_META_TS$dbId")
    suspend fun setDatabaseMetaUpdatedAt(dbId: String, ts: Long) = putString("$PREFIX_DB_META_TS$dbId", ts.toString())
    suspend fun bumpDatabaseMetaUpdatedAt(dbId: String, now: Long = System.currentTimeMillis()): Long {
        ensureMigrated()
        return db.withTransaction {
            val key = "$PREFIX_DB_META_TS$dbId"
            val prev = dao.getValue(key)?.toLongOrNull()
            val next = nextMonotonicTimestamp(now, prev)
            dao.upsert(SyncMetadataEntity(key, next.toString()))
            next
        }
    }
    suspend fun clearDatabaseMetaUpdatedAt(dbId: String) = putString("$PREFIX_DB_META_TS$dbId", null)

    suspend fun getPurgedDatabaseIds(): Set<String> = parseIdSet(getString(KEY_PURGED_DB_IDS))
    suspend fun markDatabasePurged(dbId: String) {
        ensureMigrated()
        db.withTransaction {
            val updated = appendId(dao.getValue(KEY_PURGED_DB_IDS), dbId)
            dao.upsert(SyncMetadataEntity(KEY_PURGED_DB_IDS, updated))
        }
    }
    suspend fun removePurgedDatabaseIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        ensureMigrated()
        db.withTransaction {
            val (updated, changed) = removeIds(dao.getValue(KEY_PURGED_DB_IDS), ids)
            if (!changed) return@withTransaction
            if (updated.isEmpty()) dao.deleteKey(KEY_PURGED_DB_IDS)
            else dao.upsert(SyncMetadataEntity(KEY_PURGED_DB_IDS, updated))
        }
    }

    suspend fun getHistoryArchiveRevision(): String? = getString(KEY_HISTORY_ARCHIVE_REV)
    suspend fun setHistoryArchiveRevision(rev: String?) = putString(KEY_HISTORY_ARCHIVE_REV, rev)

    suspend fun getCleanedVisibleBackupArchiveRev(): String? =
        getString(KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV)
    suspend fun setCleanedVisibleBackupArchiveRev(rev: String?) =
        putString(KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV, rev)

    suspend fun getDocumentFoldersRevision(): String? = getString(KEY_DOC_FOLDERS_REV)
    suspend fun setDocumentFoldersRevision(rev: String?) = putString(KEY_DOC_FOLDERS_REV, rev)
    suspend fun getDocumentFoldersDirtyGeneration(): Long = getLong(KEY_DOC_FOLDERS_DIRTY_GEN) ?: 0L
    suspend fun isDocumentFoldersDirty(): Boolean = getBoolean(KEY_DOC_FOLDERS_DIRTY)
    suspend fun markDocumentFoldersDirty() = markCategoryDirty(KEY_DOC_FOLDERS_DIRTY, KEY_DOC_FOLDERS_DIRTY_GEN)
    suspend fun clearDocumentFoldersDirty() = putString(KEY_DOC_FOLDERS_DIRTY, "false")
    suspend fun clearDocumentFoldersDirtyIfUnchanged(expectedGeneration: Long): Boolean =
        clearCategoryDirtyIfUnchanged(KEY_DOC_FOLDERS_DIRTY, KEY_DOC_FOLDERS_DIRTY_GEN, expectedGeneration)

    suspend fun getPenPresetsRevision(): String? = getString(KEY_PEN_PRESETS_REV)
    suspend fun setPenPresetsRevision(rev: String?) = putString(KEY_PEN_PRESETS_REV, rev)

    suspend fun getCleanedVisibleBackupPurgeIds(): Set<String> =
        parseIdSet(getString(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS))

    suspend fun markVisibleBackupPurgeIdsCleaned(ids: Set<String>) {
        if (ids.isEmpty()) return
        ensureMigrated()
        db.withTransaction {
            val (updated, changed) = appendIds(dao.getValue(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS), ids)
            if (!changed) return@withTransaction
            dao.upsert(SyncMetadataEntity(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS, updated))
        }
    }

    suspend fun removeCleanedVisibleBackupPurgeIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        ensureMigrated()
        db.withTransaction {
            val (updated, changed) = removeIds(dao.getValue(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS), ids)
            if (!changed) return@withTransaction
            if (updated.isEmpty()) dao.deleteKey(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS)
            else dao.upsert(SyncMetadataEntity(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS, updated))
        }
    }

    suspend fun clearSessionCaches() {
        ensureMigrated()
        db.withTransaction {
            val keysToDelete = mutableListOf(
                KEY_FOLDERS_REV,
                KEY_CALENDAR_REV,
                KEY_SYNCED_BLOCKS_REV,
                KEY_PEN_PRESETS_REV,
                KEY_HISTORY_ARCHIVE_REV,
                KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV,
                KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS,
                KEY_DOC_FOLDERS_REV
            )
            dao.getAll().forEach { entry ->
                if (entry.key.startsWith(PREFIX_DB_REV)) {
                    keysToDelete.add(entry.key)
                }
            }
            keysToDelete.forEach { dao.deleteKey(it) }
        }
    }

    suspend fun clearAll() {
        ensureMigrated()
        db.withTransaction {
            dao.clearAll()
            dao.upsert(SyncMetadataEntity(KEY_MIGRATED_FROM_PREFS, "1"))
        }
    }

    companion object {
        private const val PREFS_NAME = "noteit_sync_meta"
        private const val KEY_MIGRATED_FROM_PREFS = "__migrated_from_prefs_v1"
        private const val KEY_FOLDERS_REV = "folders_rev"
        private const val KEY_FOLDERS_DIRTY = "folders_dirty"
        private const val KEY_FOLDERS_DIRTY_GEN = "folders_dirty_gen"
        private const val KEY_CALENDAR_REV = "calendar_rev"
        private const val KEY_CALENDAR_DIRTY = "calendar_dirty"
        private const val KEY_CALENDAR_DIRTY_GEN = "calendar_dirty_gen"
        private const val KEY_SYNCED_BLOCKS_REV = "synced_blocks_rev"
        private const val KEY_SYNCED_BLOCKS_DIRTY = "synced_blocks_dirty"
        private const val KEY_SYNCED_BLOCKS_DIRTY_GEN = "synced_blocks_dirty_gen"
        private const val KEY_PURGED_DB_IDS = "purged_db_ids"
        private const val KEY_HISTORY_ARCHIVE_REV = "history_archive_rev"
        private const val KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV = "cleaned_visible_backup_archive_rev"
        private const val KEY_DOC_FOLDERS_REV = "doc_folders_rev"
        private const val KEY_DOC_FOLDERS_DIRTY = "doc_folders_dirty"
        private const val KEY_DOC_FOLDERS_DIRTY_GEN = "doc_folders_dirty_gen"
        private const val KEY_PEN_PRESETS_REV = "pen_presets_rev"
        private const val KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS = "cleaned_visible_backup_purge_ids"
        private const val PREFIX_DB_REV = "db_rev_"
        private const val PREFIX_DB_META_TS = "db_meta_ts_"

        fun parseIdSet(raw: String?): Set<String> =
            raw.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toSet()

        fun appendId(existing: String?, id: String): String {
            val trimmed = id.trim()
            val entries = existing.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
            if (trimmed.isNotBlank() && trimmed !in entries) {
                entries.add(trimmed)
            }
            return entries.joinToString("\n")
        }

        fun appendIds(existing: String?, ids: Set<String>): Pair<String, Boolean> {
            val ordered = LinkedHashSet<String>()
            existing.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotBlank() }.forEach { ordered.add(it) }
            val initialSize = ordered.size
            for (id in ids) {
                val trimmed = id.trim()
                if (trimmed.isNotBlank()) ordered.add(trimmed)
            }
            return ordered.joinToString("\n") to (ordered.size != initialSize)
        }

        fun removeIds(existing: String?, toRemove: Set<String>): Pair<String, Boolean> {
            if (existing.isNullOrBlank() || toRemove.isEmpty()) return existing.orEmpty() to false
            val ordered = LinkedHashSet<String>()
            existing.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.forEach { ordered.add(it) }
            val initialSize = ordered.size
            ordered.removeAll(toRemove)
            return ordered.joinToString("\n") to (ordered.size != initialSize)
        }

        fun hasRemoteRevisionChanged(
            lastRev: String?,
            remoteRev: String,
            fallbackChanged: Boolean
        ): Boolean = if (lastRev != null) lastRev != remoteRev else fallbackChanged

        fun shouldClearDirty(currentGeneration: Long, expectedGeneration: Long): Boolean =
            currentGeneration == expectedGeneration

        fun nextMonotonicTimestamp(now: Long, previous: Long?): Long =
            maxOf(now, (previous ?: 0L) + 1L)
    }
}
