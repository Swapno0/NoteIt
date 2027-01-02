package com.noteit.app

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.noteit.app.data.local.CalendarEventEntity
import com.noteit.app.data.local.DatabaseRowEntity
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.local.NotebookBase
import com.noteit.app.data.local.NotebookEvent
import com.noteit.app.data.local.SyncMetadataEntity
import com.noteit.app.data.local.SyncedBlockEntity
import com.noteit.app.data.local.UserDatabaseEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class Phase4DatabaseMigrationTest {

    private fun createV1Database(
        context: Context,
        dbName: String,
        targetVersion: Int = 1,
        afterCreate: (SupportSQLiteDatabase) -> Unit
    ) {
        context.deleteDatabase(dbName)
        val callback = object : SupportSQLiteOpenHelper.Callback(targetVersion) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS folders (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        parentFolderId TEXT,
                        colorHex TEXT NOT NULL,
                        iconName TEXT NOT NULL,
                        isDeleted INTEGER NOT NULL,
                        driveFolderId TEXT,
                        syncStatus TEXT NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        lastSyncedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS notebooks (
                        id TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        folderId TEXT,
                        coverColorHex TEXT NOT NULL,
                        coverStyle TEXT NOT NULL,
                        defaultTemplate TEXT NOT NULL,
                        defaultPaperColorHex TEXT NOT NULL,
                        pdfFileName TEXT,
                        pageCount INTEGER NOT NULL,
                        isFavorite INTEGER NOT NULL,
                        isDeleted INTEGER NOT NULL,
                        driveFileId TEXT,
                        drivePdfFileId TEXT,
                        syncStatus TEXT NOT NULL,
                        thumbnailPath TEXT,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        lastOpenedAt INTEGER NOT NULL,
                        lastSyncedAt INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notebooks_folderId ON notebooks (folderId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notebooks_isDeleted ON notebooks (isDeleted)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_notebooks_isFavorite ON notebooks (isFavorite)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pages (
                        id TEXT NOT NULL PRIMARY KEY,
                        notebookId TEXT NOT NULL,
                        pageIndex INTEGER NOT NULL,
                        widthPt REAL NOT NULL,
                        heightPt REAL NOT NULL,
                        template TEXT NOT NULL,
                        paperColorHex TEXT NOT NULL,
                        pdfPageIndex INTEGER,
                        contentJson TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        FOREIGN KEY(notebookId) REFERENCES notebooks(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pages_notebookId ON pages (notebookId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pages_notebookId_pageIndex ON pages (notebookId, pageIndex)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pen_presets (
                        id TEXT NOT NULL PRIMARY KEY,
                        label TEXT NOT NULL,
                        toolType TEXT NOT NULL,
                        colorArgb INTEGER NOT NULL,
                        strokeWidth REAL NOT NULL,
                        opacity REAL NOT NULL,
                        pressureSensitivity REAL NOT NULL,
                        smoothing REAL NOT NULL,
                        sortOrder INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                afterCreate(db)
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(callback)
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        helper.writableDatabase.close()
    }

    @Test
    fun exportedV8Schema_existsAndContainsAllTables() {
        val candidates = listOf(
            java.io.File("schemas/com.noteit.app.data.local.NoteItDatabase/8.json"),
            java.io.File("app/schemas/com.noteit.app.data.local.NoteItDatabase/8.json")
        )
        val schemaFile = candidates.firstOrNull { it.isFile }
        assertNotNull("Expected exported Room v8 schema JSON under schemas/", schemaFile)
        val schemaJson = schemaFile!!.readText()
        val root = Json.parseToJsonElement(schemaJson).jsonObject
        val database = root.getValue("database").jsonObject
        assertEquals(8, database.getValue("version").jsonPrimitive.content.toInt())

        val tables = database.getValue("entities").jsonArray
            .map { it.jsonObject.getValue("tableName").jsonPrimitive.content }
            .toSet()

        val expected = setOf(
            "folders",
            "notebooks",
            "notebook_events",
            "notebook_bases",
            "pages",
            "pen_presets",
            "synced_blocks",
            "user_databases",
            "database_rows",
            "calendar_events",
            "sync_metadata"
        )
        assertEquals(expected, tables)
    }

    @Test
    fun migrateV1ThroughV8_preservesAllDataAndPassesRoomSchemaValidation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v1_v8.db"
        createV1Database(context, dbName) { db ->
            db.execSQL(
                "INSERT INTO folders VALUES ('f1','School',NULL,'#4F46E5','folder',0,NULL,'LOCAL_ONLY',100,100,0)"
            )
            db.execSQL(
                "INSERT INTO notebooks VALUES ('nb-active','Math','f1','#4F46E5','MINIMAL','RULED','#FFFFFF',NULL,2,1,0,NULL,NULL,'SYNCED',NULL,100,200,300,150)"
            )
            db.execSQL(
                "INSERT INTO notebooks VALUES ('nb-trash','Old Notes',NULL,'#111111','MINIMAL','BLANK','#FFFFFF',NULL,0,0,1,NULL,NULL,'SYNCED',NULL,100,200,300,150)"
            )
            db.execSQL(
                "INSERT INTO notebooks VALUES ('nb-purge','Purged Notes',NULL,'#222222','MINIMAL','BLANK','#FFFFFF',NULL,0,0,1,'drv-1',NULL,'PENDING_DELETE',NULL,100,200,300,150)"
            )
            db.execSQL(
                "INSERT INTO pages VALUES ('p1','nb-active',0,612.0,792.0,'RULED','#FFFFFF',NULL,'{\"strokes\":[]}',200)"
            )
            db.execSQL(
                "INSERT INTO pages VALUES ('p2','nb-active',1,612.0,792.0,'DOTTED','#FAF6EE',NULL,'',210)"
            )
            db.execSQL(
                "INSERT INTO pen_presets VALUES ('pen-1','Ink','FOUNTAIN',4280166715,4.5,1.0,0.7,0.5,0)"
            )
        }

        val db = Room.databaseBuilder(context, NoteItDatabase::class.java, dbName)
            .addMigrations(
                NoteItDatabase.MIGRATION_1_2,
                NoteItDatabase.MIGRATION_2_3,
                NoteItDatabase.MIGRATION_3_4,
                NoteItDatabase.MIGRATION_4_5,
                NoteItDatabase.MIGRATION_5_6,
                NoteItDatabase.MIGRATION_6_7,
                NoteItDatabase.MIGRATION_7_8
            )
            .allowMainThreadQueries()
            .build()
        try {
            // Triggers migrations and Room schema validation.
            db.openHelper.writableDatabase

            val folder = db.folderDao().getAllIncludingDeleted().single()
            assertEquals("f1", folder.id)
            assertEquals("School", folder.name)

            val notebooks = db.notebookDao().getAllIncludingDeleted().associateBy { it.id }
            assertEquals(3, notebooks.size)
            val active = notebooks.getValue("nb-active")
            assertEquals("Math", active.title)
            assertEquals("f1", active.folderId)
            assertTrue(active.isFavorite)
            assertFalse(active.isDeleted)
            assertFalse(active.isDatabaseNotebook)
            assertNull(active.driveSourcePdfFileId)
            assertEquals(0L, active.localRevision)
            assertNull(active.remoteRevision)

            val pages = db.pageDao().getPages("nb-active")
            assertEquals(2, pages.size)
            assertEquals(0, pages[0].strokeCount)
            assertNull(pages[0].pdfFileName)
            assertNull(pages[0].bookmarkLabel)
            assertEquals("p2", pages[1].id)

            val presets = db.penPresetDao().getAll()
            assertEquals(1, presets.size)
            assertEquals("pen-1", presets[0].id)

            // Verify MIGRATION_6_7 generated notebook_events for deleted notebooks.
            val activeEvents = db.notebookDao().eventsFor("nb-active")
            assertTrue(activeEvents.isEmpty())
            val trashEvent = db.notebookDao().eventsFor("nb-trash").single()
            assertEquals("TRASH", trashEvent.operation)
            assertTrue(Regex("^[0-9a-f]{32}$").matches(trashEvent.tag))
            val purgeEvent = db.notebookDao().eventsFor("nb-purge").single()
            assertEquals("PURGE", purgeEvent.operation)
            assertTrue(Regex("^[0-9a-f]{32}$").matches(purgeEvent.tag))

            // Verify all new tables added in v2..v8 accept inserts and reads cleanly.
            db.syncedBlockDao().upsert(SyncedBlockEntity("sb-1", "{}", 10L))
            assertEquals("sb-1", db.syncedBlockDao().getAll().single().syncGroupId)

            db.userDatabaseDao().upsert(
                UserDatabaseEntity("db-1", "Tasks", "📋", "#4F46E5", null, "{}", "[]", true, false, null, "LOCAL_ONLY", 1L, 1L, 0L)
            )
            db.databaseRowDao().upsert(
                DatabaseRowEntity("row-1", "db-1", "Do homework", "{}", null, null, null, null, 0, false, 1L, 1L)
            )
            assertEquals("row-1", db.databaseRowDao().getAllByDatabaseIncludingDeleted("db-1").single().id)

            db.calendarEventDao().upsert(
                CalendarEventEntity("ev-1", "Exam", "", "", "#EF4444", 20000L, 20000L, null, null, true, "NONE", null, null, false, 1L, 1L)
            )
            assertEquals("ev-1", db.calendarEventDao().getById("ev-1")?.id)

            db.notebookDao().putBase(NotebookBase("nb-active", "{}"))
            assertEquals("{}", db.notebookDao().base("nb-active"))

            db.syncMetadataDao().upsert(SyncMetadataEntity("cursor", "abc"))
            assertEquals("abc", db.syncMetadataDao().getValue("cursor"))
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun migrateV4ThroughV8_preservesDatabasesRowsAndCalendarEvents() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v4_v8.db"
        createV1Database(context, dbName, targetVersion = 4) { db ->
            NoteItDatabase.MIGRATION_1_2.migrate(db)
            NoteItDatabase.MIGRATION_2_3.migrate(db)
            NoteItDatabase.MIGRATION_3_4.migrate(db)
            db.execSQL(
                "INSERT INTO user_databases VALUES ('db-v4','Projects','🚀','#2563EB','{}','[]',1,0,NULL,'LOCAL_ONLY',10,10,0)"
            )
            db.execSQL(
                "INSERT INTO database_rows VALUES ('r1','db-v4','Alpha','{}',20010,20010,NULL,NULL,0,0,10,10)"
            )
            db.execSQL(
                "INSERT INTO database_rows VALUES ('r2','db-v4','Beta','{}',20011,20011,NULL,NULL,1,0,10,10)"
            )
            db.execSQL(
                "INSERT INTO calendar_events VALUES ('e1','Launch','desc','HQ','#10B981',20012,20012,540,600,0,'NONE',NULL,NULL,0,10,10)"
            )
        }

        val db = Room.databaseBuilder(context, NoteItDatabase::class.java, dbName)
            .addMigrations(
                NoteItDatabase.MIGRATION_4_5,
                NoteItDatabase.MIGRATION_5_6,
                NoteItDatabase.MIGRATION_6_7,
                NoteItDatabase.MIGRATION_7_8
            )
            .allowMainThreadQueries()
            .build()
        try {
            db.openHelper.writableDatabase

            val userDb = db.userDatabaseDao().getById("db-v4")
            assertNotNull(userDb)
            assertEquals("Projects", userDb!!.name)
            assertNull(userDb.folderId)

            val rows = db.databaseRowDao().getAllByDatabaseIncludingDeleted("db-v4")
            assertEquals(listOf("r1", "r2"), rows.map { it.id }.sorted())

            val event = db.calendarEventDao().getById("e1")
            assertNotNull(event)
            assertEquals("Launch", event!!.title)

            // Verify FK cascade works when foreign keys are enabled.
            db.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys=ON")
            db.userDatabaseDao().hardDelete("db-v4")
            assertTrue(db.databaseRowDao().getAllByDatabaseIncludingDeleted("db-v4").isEmpty())
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun seedIfNeeded_populatesDefaultsIdempotentlyAndRespectsPurge() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, NoteItDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            NoteItDatabase.seedIfNeeded(db)
            assertEquals(5, db.penPresetDao().count())
            assertTrue(
                db.penPresetDao().getAll().all { it.toolType == "BALLPOINT" || it.toolType == "HIGHLIGHTER" }
            )
            assertEquals(1, db.folderDao().getAllIncludingDeleted().size)
            assertEquals("folder-getting-started", db.folderDao().getAllIncludingDeleted().single().id)
            assertEquals("notebook-welcome", db.notebookDao().getAllIncludingDeleted().single().id)
            assertEquals(
                listOf("page-welcome-1", "page-welcome-2"),
                db.pageDao().getPages("notebook-welcome").map { it.id }
            )

            // Re-running must be idempotent.
            NoteItDatabase.seedIfNeeded(db)
            assertEquals(5, db.penPresetDao().count())
            assertTrue(
                db.penPresetDao().getAll().all { it.toolType == "BALLPOINT" || it.toolType == "HIGHLIGHTER" }
            )
            assertEquals(1, db.folderDao().getAllIncludingDeleted().size)
            assertEquals(1, db.notebookDao().getAllIncludingDeleted().size)
            assertEquals(2, db.pageDao().getPages("notebook-welcome").size)
        } finally {
            db.close()
        }

        val purgedDb = Room.inMemoryDatabaseBuilder(context, NoteItDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            purgedDb.notebookDao().appendEvents(listOf(NotebookEvent("notebook-welcome", "PURGE", "t1")))
            NoteItDatabase.seedIfNeeded(purgedDb)
            assertEquals(5, purgedDb.penPresetDao().count())
            assertTrue(purgedDb.notebookDao().getAllIncludingDeleted().isEmpty())
        } finally {
            purgedDb.close()
        }
    }
}
