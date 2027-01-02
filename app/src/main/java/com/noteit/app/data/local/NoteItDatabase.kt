package com.noteit.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.noteit.app.model.CanvasShape
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageSizes
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ShapeType
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.SyncStatus
import com.noteit.app.model.ToolType
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

@Database(
    entities = [
        FolderEntity::class,
        NotebookEntity::class,
        NotebookEvent::class,
        NotebookBase::class,
        PageEntity::class,
        PenPresetEntity::class,
        SyncedBlockEntity::class,
        UserDatabaseEntity::class,
        DatabaseRowEntity::class,
        CalendarEventEntity::class,
        SyncMetadataEntity::class
    ],
    version = 8,
    exportSchema = true
)
abstract class NoteItDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun notebookDao(): NotebookDao
    abstract fun pageDao(): PageDao
    abstract fun penPresetDao(): PenPresetDao
    abstract fun syncedBlockDao(): SyncedBlockDao
    abstract fun userDatabaseDao(): UserDatabaseDao
    abstract fun databaseRowDao(): DatabaseRowDao
    abstract fun calendarEventDao(): CalendarEventDao
    abstract fun syncMetadataDao(): SyncMetadataDao

    companion object {
        @Volatile
        private var INSTANCE: NoteItDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notebooks ADD COLUMN driveSourcePdfFileId TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS synced_blocks (" +
                        "syncGroupId TEXT NOT NULL PRIMARY KEY, " +
                        "payloadJson TEXT NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pages ADD COLUMN strokeCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notebooks ADD COLUMN isDatabaseNotebook INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notebooks_isDatabaseNotebook ON notebooks (isDatabaseNotebook)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS user_databases (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "name TEXT NOT NULL, " +
                        "icon TEXT NOT NULL, " +
                        "colorHex TEXT NOT NULL, " +
                        "schemaJson TEXT NOT NULL, " +
                        "viewsJson TEXT NOT NULL, " +
                        "showInCalendar INTEGER NOT NULL, " +
                        "isDeleted INTEGER NOT NULL, " +
                        "driveFileId TEXT, " +
                        "syncStatus TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "updatedAt INTEGER NOT NULL, " +
                        "lastSyncedAt INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_user_databases_isDeleted ON user_databases (isDeleted)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS database_rows (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "databaseId TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "propsJson TEXT NOT NULL, " +
                        "primaryDateEpochDay INTEGER, " +
                        "primaryEndDateEpochDay INTEGER, " +
                        "primaryStartTimeMinutes INTEGER, " +
                        "primaryEndTimeMinutes INTEGER, " +
                        "sortOrder INTEGER NOT NULL, " +
                        "isDeleted INTEGER NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "updatedAt INTEGER NOT NULL, " +
                        "FOREIGN KEY(databaseId) REFERENCES user_databases(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_database_rows_databaseId ON database_rows (databaseId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_database_rows_databaseId_isDeleted_sortOrder ON database_rows (databaseId, isDeleted, sortOrder)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_database_rows_primaryDateEpochDay_isDeleted ON database_rows (primaryDateEpochDay, isDeleted)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS calendar_events (" +
                        "id TEXT NOT NULL PRIMARY KEY, " +
                        "title TEXT NOT NULL, " +
                        "description TEXT NOT NULL, " +
                        "location TEXT NOT NULL, " +
                        "colorHex TEXT NOT NULL, " +
                        "startDateEpochDay INTEGER NOT NULL, " +
                        "endDateEpochDay INTEGER NOT NULL, " +
                        "startTimeMinutes INTEGER, " +
                        "endTimeMinutes INTEGER, " +
                        "isAllDay INTEGER NOT NULL, " +
                        "recurrenceRule TEXT NOT NULL, " +
                        "linkedNotebookId TEXT, " +
                        "linkedPageIndex INTEGER, " +
                        "isDeleted INTEGER NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_calendar_events_isDeleted ON calendar_events (isDeleted)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_calendar_events_startDateEpochDay_endDateEpochDay_isDeleted ON calendar_events (startDateEpochDay, endDateEpochDay, isDeleted)")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pages ADD COLUMN pdfFileName TEXT")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE user_databases ADD COLUMN folderId TEXT")
                db.execSQL("ALTER TABLE pages ADD COLUMN bookmarkLabel TEXT")
                db.execSQL("ALTER TABLE pages ADD COLUMN bookmarkColorHex TEXT")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notebooks ADD COLUMN localRevision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notebooks ADD COLUMN remoteRevision TEXT")
                db.execSQL("CREATE TABLE notebook_bases (notebookId TEXT NOT NULL PRIMARY KEY, fingerprints TEXT NOT NULL)")
                db.execSQL("CREATE TABLE notebook_events (notebookId TEXT NOT NULL, operation TEXT NOT NULL, tag TEXT NOT NULL, PRIMARY KEY(notebookId, operation, tag))")
                db.execSQL("""INSERT INTO notebook_events SELECT id,
                    CASE WHEN syncStatus = 'PENDING_DELETE' THEN 'PURGE' ELSE 'TRASH' END,
                    lower(hex(randomblob(16))) FROM notebooks WHERE isDeleted = 1""")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS sync_metadata (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
            }
        }

        fun getInstance(context: Context): NoteItDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    NoteItDatabase::class.java,
                    "noteit.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        suspend fun seedIfNeeded(db: NoteItDatabase) {
            if (db.penPresetDao().count() == 0) {
                db.penPresetDao().upsertAll(
                    listOf(
                        PenPresetEntity(
                            id = "preset-ballpoint-black",
                            label = "Black",
                            toolType = ToolType.BALLPOINT.name,
                            colorArgb = 0xFF1E293B,
                            strokeWidth = 3.6f,
                            opacity = 1f,
                            pressureSensitivity = 0.25f,
                            smoothing = 0.4f,
                            sortOrder = 0
                        ),
                        PenPresetEntity(
                            id = "preset-ballpoint-blue",
                            label = "Blue",
                            toolType = ToolType.BALLPOINT.name,
                            colorArgb = 0xFF2563EB,
                            strokeWidth = 3.6f,
                            opacity = 1f,
                            pressureSensitivity = 0.25f,
                            smoothing = 0.4f,
                            sortOrder = 1
                        ),
                        PenPresetEntity(
                            id = "preset-ballpoint-crimson",
                            label = "Red",
                            toolType = ToolType.BALLPOINT.name,
                            colorArgb = 0xFFDC2626,
                            strokeWidth = 4.0f,
                            opacity = 1f,
                            pressureSensitivity = 0.25f,
                            smoothing = 0.4f,
                            sortOrder = 2
                        ),
                        PenPresetEntity(
                            id = "preset-hl-yellow",
                            label = "Highlight",
                            toolType = ToolType.HIGHLIGHTER.name,
                            colorArgb = 0xFFFDE047,
                            strokeWidth = 28f,
                            opacity = 0.42f,
                            pressureSensitivity = 0.1f,
                            smoothing = 0.35f,
                            sortOrder = 3
                        ),
                        PenPresetEntity(
                            id = "preset-hl-mint",
                            label = "Mint",
                            toolType = ToolType.HIGHLIGHTER.name,
                            colorArgb = 0xFF86EFAC,
                            strokeWidth = 26f,
                            opacity = 0.42f,
                            pressureSensitivity = 0.1f,
                            smoothing = 0.35f,
                            sortOrder = 4
                        )
                    )
                )
            }

            if (db.folderDao().getAllIncludingDeleted().isEmpty() &&
                db.notebookDao().getAllIncludingDeleted().isEmpty() &&
                db.notebookDao().eventsFor("notebook-welcome").isEmpty()
            ) {
                val now = System.currentTimeMillis()
                val folderId = "folder-getting-started"
                db.folderDao().upsert(
                    FolderEntity(
                        id = folderId,
                        name = "Getting Started",
                        colorHex = "#4F46E5",
                        syncStatus = SyncStatus.LOCAL_ONLY.name,
                        createdAt = now,
                        updatedAt = now
                    )
                )

                val notebookId = "notebook-welcome"
                db.notebookDao().upsert(
                    NotebookEntity(
                        id = notebookId,
                        title = "Welcome to NoteIt",
                        folderId = folderId,
                        coverColorHex = "#4F46E5",
                        coverStyle = CoverStyle.GRADIENT.name,
                        defaultTemplate = PaperTemplate.CORNELL.name,
                        defaultPaperColorHex = "#FAF6EE",
                        pageCount = 2,
                        isFavorite = true,
                        syncStatus = SyncStatus.LOCAL_ONLY.name,
                        createdAt = now,
                        updatedAt = now,
                        lastOpenedAt = now
                    )
                )

                val wavePoints = (0..40).map { i ->
                    val t = i / 40f
                    StrokePoint(
                        x = 300f + t * 620f,
                        y = 580f + sin(t * Math.PI * 3).toFloat() * 28f,
                        pressure = 0.35f + 0.55f * (0.5f + 0.5f * cos(t * Math.PI * 2).toFloat()),
                        timestampMs = now + i * 12L
                    )
                }

                val highlightPoints = listOf(
                    StrokePoint(300f, 320f, 0.5f, now),
                    StrokePoint(920f, 320f, 0.5f, now + 100L)
                )

                val page1Content = PageContent(
                    strokes = listOf(
                        InkStroke(
                            id = UUID.randomUUID().toString(),
                            toolType = ToolType.HIGHLIGHTER,
                            colorArgb = 0xFFFDE047,
                            strokeWidth = 34f,
                            opacity = 0.45f,
                            pressureSensitivity = 0.1f,
                            smoothing = 0.35f,
                            points = highlightPoints
                        ),
                        InkStroke(
                            id = UUID.randomUUID().toString(),
                            toolType = ToolType.FOUNTAIN,
                            colorArgb = 0xFF4F46E5,
                            strokeWidth = 5.5f,
                            opacity = 1f,
                            pressureSensitivity = 0.78f,
                            smoothing = 0.5f,
                            points = wavePoints
                        )
                    ),
                    shapes = listOf(
                        CanvasShape(
                            id = UUID.randomUUID().toString(),
                            shapeType = ShapeType.ROUNDED_RECT,
                            startX = 290f,
                            startY = 720f,
                            endX = 1040f,
                            endY = 980f,
                            strokeColorArgb = 0xFF2563EB,
                            fillColorArgb = 0x182563EB,
                            strokeWidth = 3.5f
                        )
                    ),
                    textBoxes = listOf(
                        CanvasTextBox(
                            id = UUID.randomUUID().toString(),
                            x = 300f,
                            y = 265f,
                            width = 760f,
                            text = "Welcome to NoteIt",
                            fontSizeSp = 40f,
                            colorArgb = 0xFF1E293B,
                            isBold = true
                        ),
                        CanvasTextBox(
                            id = UUID.randomUUID().toString(),
                            x = 320f,
                            y = 755f,
                            width = 680f,
                            text = "Quick Tips:\n• Pick a pen preset or drag the floating toolbar anywhere\n• Hold your stroke steady at the end to snap into shapes\n• Open the Split / Popup Note icon to study two notes side by side\n• Connect Google Drive in Settings to sync privately with your Google Drive",
                            fontSizeSp = 22f,
                            colorArgb = 0xFF334155
                        )
                    )
                )

                val page2Content = PageContent(
                    textBoxes = listOf(
                        CanvasTextBox(
                            id = UUID.randomUUID().toString(),
                            x = 120f,
                            y = 140f,
                            width = 960f,
                            text = "Scratchpad Page — Try sketching with Fountain, Brush, Pencil, Highlighter, Lasso, Shapes, Text, and Images!",
                            fontSizeSp = 26f,
                            colorArgb = 0xFF334155,
                            isItalic = true
                        )
                    )
                )

                db.pageDao().upsertAll(
                    listOf(
                        PageEntity(
                            id = "page-welcome-1",
                            notebookId = notebookId,
                            pageIndex = 0,
                            widthPt = PageSizes.A4_WIDTH,
                            heightPt = PageSizes.A4_HEIGHT,
                            template = PaperTemplate.CORNELL.name,
                            paperColorHex = "#FAF6EE",
                            contentJson = PageContentSerializer.encode(page1Content),
                            strokeCount = page1Content.strokes.size,
                            updatedAt = now
                        ),
                        PageEntity(
                            id = "page-welcome-2",
                            notebookId = notebookId,
                            pageIndex = 1,
                            widthPt = PageSizes.A4_WIDTH,
                            heightPt = PageSizes.A4_HEIGHT,
                            template = PaperTemplate.DOTTED.name,
                            paperColorHex = "#FFFFFF",
                            contentJson = PageContentSerializer.encode(page2Content),
                            strokeCount = page2Content.strokes.size,
                            updatedAt = now
                        )
                    )
                )
            }
        }
    }
}
