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
    indices = [Index("folderId"), Index("isDeleted"), Index("isFavorite")]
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
    val driveFileId: String? = null,
    val drivePdfFileId: String? = null,
    val driveSourcePdfFileId: String? = null,
    val syncStatus: String = SyncStatus.LOCAL_ONLY.name,
    val thumbnailPath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val lastOpenedAt: Long = System.currentTimeMillis(),
    val lastSyncedAt: Long = 0L
)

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
    val pdfPageIndex: Int? = null,
    val contentJson: String = "",
    val strokeCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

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
