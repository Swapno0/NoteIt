package com.noteit.app.sync

import android.content.Context

/**
 * Room v7–safe sync metadata store backed by private SharedPreferences.
 * Stores Drive revision identifiers, explicit local dirty flags, per-database metadata timestamps,
 * and durable database purge tombstones without modifying the Room database schema.
 */
class SyncMetadataStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getFoldersRevision(): String? = prefs.getString(KEY_FOLDERS_REV, null)
    fun setFoldersRevision(rev: String?) {
        prefs.edit().apply {
            if (rev == null) remove(KEY_FOLDERS_REV) else putString(KEY_FOLDERS_REV, rev)
        }.commit()
    }
    fun isFoldersDirty(): Boolean = prefs.getBoolean(KEY_FOLDERS_DIRTY, false)
    fun markFoldersDirty() { prefs.edit().putBoolean(KEY_FOLDERS_DIRTY, true).commit() }
    fun clearFoldersDirty() { prefs.edit().putBoolean(KEY_FOLDERS_DIRTY, false).commit() }

    fun getCalendarRevision(): String? = prefs.getString(KEY_CALENDAR_REV, null)
    fun setCalendarRevision(rev: String?) {
        prefs.edit().apply {
            if (rev == null) remove(KEY_CALENDAR_REV) else putString(KEY_CALENDAR_REV, rev)
        }.commit()
    }
    @Synchronized
    fun getCalendarDirtyGeneration(): Long = prefs.getLong(KEY_CALENDAR_DIRTY_GEN, 0L)
    @Synchronized
    fun isCalendarDirty(): Boolean = prefs.getBoolean(KEY_CALENDAR_DIRTY, false)
    @Synchronized
    fun markCalendarDirty() {
        val nextGen = prefs.getLong(KEY_CALENDAR_DIRTY_GEN, 0L) + 1L
        prefs.edit()
            .putBoolean(KEY_CALENDAR_DIRTY, true)
            .putLong(KEY_CALENDAR_DIRTY_GEN, nextGen)
            .commit()
    }
    @Synchronized
    fun clearCalendarDirty() { prefs.edit().putBoolean(KEY_CALENDAR_DIRTY, false).commit() }
    @Synchronized
    fun clearCalendarDirtyIfUnchanged(expectedGeneration: Long): Boolean {
        val current = prefs.getLong(KEY_CALENDAR_DIRTY_GEN, 0L)
        if (!shouldClearDirty(current, expectedGeneration)) return false
        prefs.edit().putBoolean(KEY_CALENDAR_DIRTY, false).commit()
        return true
    }

    fun getSyncedBlocksRevision(): String? = prefs.getString(KEY_SYNCED_BLOCKS_REV, null)
    fun setSyncedBlocksRevision(rev: String?) {
        prefs.edit().apply {
            if (rev == null) remove(KEY_SYNCED_BLOCKS_REV) else putString(KEY_SYNCED_BLOCKS_REV, rev)
        }.commit()
    }
    fun isSyncedBlocksDirty(): Boolean = prefs.getBoolean(KEY_SYNCED_BLOCKS_DIRTY, false)
    fun markSyncedBlocksDirty() { prefs.edit().putBoolean(KEY_SYNCED_BLOCKS_DIRTY, true).commit() }
    fun clearSyncedBlocksDirty() { prefs.edit().putBoolean(KEY_SYNCED_BLOCKS_DIRTY, false).commit() }

    fun getDatabaseRevision(dbId: String): String? = prefs.getString("$PREFIX_DB_REV$dbId", null)
    fun setDatabaseRevision(dbId: String, rev: String?) {
        val key = "$PREFIX_DB_REV$dbId"
        prefs.edit().apply {
            if (rev == null) remove(key) else putString(key, rev)
        }.commit()
    }
    fun clearDatabaseRevision(dbId: String) {
        prefs.edit().remove("$PREFIX_DB_REV$dbId").commit()
    }

    fun getDatabaseMetaUpdatedAt(dbId: String): Long? {
        val key = "$PREFIX_DB_META_TS$dbId"
        return if (prefs.contains(key)) prefs.getLong(key, 0L) else null
    }
    fun setDatabaseMetaUpdatedAt(dbId: String, ts: Long) {
        prefs.edit().putLong("$PREFIX_DB_META_TS$dbId", ts).commit()
    }
    fun clearDatabaseMetaUpdatedAt(dbId: String) {
        prefs.edit().remove("$PREFIX_DB_META_TS$dbId").commit()
    }

    fun getPurgedDatabaseIds(): Set<String> = parseIdSet(prefs.getString(KEY_PURGED_DB_IDS, null))
    fun markDatabasePurged(dbId: String) {
        val updated = appendId(prefs.getString(KEY_PURGED_DB_IDS, null), dbId)
        prefs.edit().putString(KEY_PURGED_DB_IDS, updated).commit()
    }
    fun removePurgedDatabaseIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        val (updated, changed) = removeIds(prefs.getString(KEY_PURGED_DB_IDS, null), ids)
        if (!changed) return
        prefs.edit().apply {
            if (updated.isEmpty()) remove(KEY_PURGED_DB_IDS) else putString(KEY_PURGED_DB_IDS, updated)
        }.commit()
    }

    fun getHistoryArchiveRevision(): String? = prefs.getString(KEY_HISTORY_ARCHIVE_REV, null)
    fun setHistoryArchiveRevision(rev: String?) {
        prefs.edit().apply {
            if (rev == null) remove(KEY_HISTORY_ARCHIVE_REV) else putString(KEY_HISTORY_ARCHIVE_REV, rev)
        }.commit()
    }

    fun getCleanedVisibleBackupArchiveRev(): String? =
        prefs.getString(KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV, null)
    fun setCleanedVisibleBackupArchiveRev(rev: String?) {
        prefs.edit().apply {
            if (rev == null) {
                remove(KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV)
            } else {
                putString(KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV, rev)
            }
        }.commit()
    }

    fun getDocumentFoldersRevision(): String? = prefs.getString(KEY_DOC_FOLDERS_REV, null)
    fun setDocumentFoldersRevision(rev: String?) {
        prefs.edit().apply {
            if (rev == null) remove(KEY_DOC_FOLDERS_REV) else putString(KEY_DOC_FOLDERS_REV, rev)
        }.commit()
    }
    fun isDocumentFoldersDirty(): Boolean = prefs.getBoolean(KEY_DOC_FOLDERS_DIRTY, false)
    fun markDocumentFoldersDirty() { prefs.edit().putBoolean(KEY_DOC_FOLDERS_DIRTY, true).commit() }
    fun clearDocumentFoldersDirty() { prefs.edit().putBoolean(KEY_DOC_FOLDERS_DIRTY, false).commit() }

    fun getCleanedVisibleBackupPurgeIds(): Set<String> =
        parseIdSet(prefs.getString(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS, null))

    fun markVisibleBackupPurgeIdsCleaned(ids: Set<String>) {
        if (ids.isEmpty()) return
        val (updated, changed) = appendIds(prefs.getString(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS, null), ids)
        if (!changed) return
        prefs.edit().putString(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS, updated).commit()
    }

    fun removeCleanedVisibleBackupPurgeIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        val (updated, changed) = removeIds(prefs.getString(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS, null), ids)
        if (!changed) return
        prefs.edit().apply {
            if (updated.isEmpty()) {
                remove(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS)
            } else {
                putString(KEY_CLEANED_VISIBLE_BACKUP_PURGE_IDS, updated)
            }
        }.commit()
    }

    companion object {
        private const val PREFS_NAME = "noteit_sync_meta"
        private const val KEY_FOLDERS_REV = "folders_rev"
        private const val KEY_FOLDERS_DIRTY = "folders_dirty"
        private const val KEY_CALENDAR_REV = "calendar_rev"
        private const val KEY_CALENDAR_DIRTY = "calendar_dirty"
        private const val KEY_CALENDAR_DIRTY_GEN = "calendar_dirty_gen"
        private const val KEY_SYNCED_BLOCKS_REV = "synced_blocks_rev"
        private const val KEY_SYNCED_BLOCKS_DIRTY = "synced_blocks_dirty"
        private const val KEY_PURGED_DB_IDS = "purged_db_ids"
        private const val KEY_HISTORY_ARCHIVE_REV = "history_archive_rev"
        private const val KEY_CLEANED_VISIBLE_BACKUP_ARCHIVE_REV = "cleaned_visible_backup_archive_rev"
        private const val KEY_DOC_FOLDERS_REV = "doc_folders_rev"
        private const val KEY_DOC_FOLDERS_DIRTY = "doc_folders_dirty"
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
