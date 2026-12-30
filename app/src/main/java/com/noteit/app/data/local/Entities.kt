package com.noteit.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.PageSizes
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.ToolType

@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val parentFolderId: String? = null,
    val colorHex: String = "#4F46E5",
    val iconName: String = "folder",
    val isDeleted: Boolean = false,
    val driveFolderId: String? = null,
    val syncStatus: String = SyncStatus.LOCAL_ONLY.name,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long = 0L
)

@Entity(
    tableName = "notebooks",
    indices = [Index("folderId"), Index("isDeleted"), Index("isFavorite"), Index("isDatabaseNotebook")]
)
data class NotebookEntity(
    @PrimaryKey val id: String,
    val title: String,
    val folderId: String? = null,
    val coverColorHex: String = "#4F46E5",
    val coverStyle: String = CoverStyle.MINIMAL.name,
    val defaultTemplate: String = PaperTemplate.RULED.name,
    val defaultPaperColorHex: String = "#FFFFFF",
    val pdfFileName: String? = null,
    val pageCount: Int = 1,
    val isFavorite: Boolean = false,
    val isDeleted: Boolean = false,
    val isDatabaseNotebook: Boolean = false,
    val driveFileId: String? = null,
    val drivePdfFileId: String? = null,
    val driveSourcePdfFileId: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val localRevision: Long = 0,
    val remoteRevision: String? = null,
    val syncStatus: String = SyncStatus.LOCAL_ONLY.name,
    val thumbnailPath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastOpenedAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long = 0L
)

const val DAILY_NOTE_TITLE_PREFIX = "Daily Note — "

fun NotebookEntity.isCalendarDailyNote(): Boolean =
    title.startsWith(DAILY_NOTE_TITLE_PREFIX)

/** Notebooks hidden from the Home root view (still visible in All Notes, Search, Favorites, etc.). */
fun NotebookEntity.isHiddenFromHome(): Boolean =
    isDatabaseNotebook || (isCalendarDailyNote() && folderId == null)

@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = NotebookEntity::class,
            parentColumns = ["id"],
            childColumns = ["notebookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("notebookId"), Index(value = ["notebookId", "pageIndex"])]
)
data class PageEntity(
    @PrimaryKey val id: String,
    val notebookId: String,
    val pageIndex: Int,
    val widthPt: Float = PageSizes.A4_WIDTH,
    val heightPt: Float = PageSizes.A4_HEIGHT,
    val template: String = PaperTemplate.RULED.name,
    val paperColorHex: String = "#FFFFFF",
    val pdfFileName: String? = null,
    val pdfPageIndex: Int? = null,
    val contentJson: String = "",
    val strokeCount: Int = 0,
    val bookmarkLabel: String? = null,
    val bookmarkColorHex: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

fun PageEntity.effectivePdfFileName(notebookPdfFileName: String?): String? =
    if (pdfPageIndex != null) (pdfFileName ?: notebookPdfFileName) else null

@Entity(tableName = "pen_presets")
data class PenPresetEntity(
    @PrimaryKey val id: String,
    val label: String,
    val toolType: String = ToolType.FOUNTAIN.name,
    val colorArgb: Long = 0xFF1E293B,
    val strokeWidth: Float = 4.5f,
    val opacity: Float = 1f,
    val pressureSensitivity: Float = 0.7f,
    val smoothing: Float = 0.45f,
    val sortOrder: Int = 0
)

@Entity(tableName = "synced_blocks")
data class SyncedBlockEntity(
    @PrimaryKey val syncGroupId: String,
    val payloadJson: String,
    val updatedAt: Long
)

@Entity(
    tableName = "user_databases",
    indices = [Index("isDeleted")]
)
data class UserDatabaseEntity(
    @PrimaryKey val id: String,
    val name: String,
    val icon: String = "📋",
    val colorHex: String = "#4F46E5",
    val folderId: String? = null,
    val schemaJson: String,
    val viewsJson: String,
    val showInCalendar: Boolean = true,
    val isDeleted: Boolean = false,
    val driveFileId: String? = null,
    val syncStatus: String = SyncStatus.LOCAL_ONLY.name,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long = 0L
)

@Entity(
    tableName = "database_rows",
    foreignKeys = [
        ForeignKey(
            entity = UserDatabaseEntity::class,
            parentColumns = ["id"],
            childColumns = ["databaseId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("databaseId"),
        Index(value = ["databaseId", "isDeleted", "sortOrder"]),
        Index(value = ["primaryDateEpochDay", "isDeleted"])
    ]
)
data class DatabaseRowEntity(
    @PrimaryKey val id: String,
    val databaseId: String,
    val title: String,
    val propsJson: String = "{}",
    val primaryDateEpochDay: Long? = null,
    val primaryEndDateEpochDay: Long? = null,
    val primaryStartTimeMinutes: Int? = null,
    val primaryEndTimeMinutes: Int? = null,
    val sortOrder: Int = 0,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "calendar_events",
    indices = [
        Index("isDeleted"),
        Index(value = ["startDateEpochDay", "endDateEpochDay", "isDeleted"])
    ]
)
data class CalendarEventEntity(
    @PrimaryKey val id: String,
    val title: String,
    val description: String = "",
    val location: String = "",
    val colorHex: String = "#4F46E5",
    val startDateEpochDay: Long,
    val endDateEpochDay: Long,
    val startTimeMinutes: Int? = null,
    val endTimeMinutes: Int? = null,
    val isAllDay: Boolean = true,
    val recurrenceRule: String = com.noteit.app.model.RecurrenceRule.NONE.name,
    val linkedNotebookId: String? = null,
    val linkedPageIndex: Int? = null,
    val isDeleted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

// Deliberately independent of notebook lifetime. A purge must survive deleting the row.
@Entity(tableName = "notebook_events", primaryKeys = ["notebookId", "operation", "tag"])
data class NotebookEvent(val notebookId: String, val operation: String, val tag: String)

@Entity(tableName = "notebook_bases")
data class NotebookBase(@PrimaryKey val notebookId: String, val fingerprints: String)

@Entity(tableName = "sync_metadata")
data class SyncMetadataEntity(
    @PrimaryKey val key: String,
    val value: String
)
