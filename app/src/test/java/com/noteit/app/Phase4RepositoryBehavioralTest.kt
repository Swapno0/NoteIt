package com.noteit.app

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.data.repository.PlannerRepository
import com.noteit.app.model.CanvasTextBox
import com.noteit.app.model.CellValue
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseStarterTemplate
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PlannerEngine
import com.noteit.app.model.PlannerSerializer
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.sync.NotebookHistory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class Phase4RepositoryBehavioralTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var db: NoteItDatabase
    private lateinit var noteRepo: NoteRepository
    private lateinit var prefsRepo: UserPreferencesRepository
    private lateinit var plannerRepo: PlannerRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("noteit-repo-test").toFile()
        PageContentStorage.init(File(tempRoot, "files").apply { mkdirs() })
        PageBinaryCache.init(File(tempRoot, "cache").apply { mkdirs() })
        db = Room.inMemoryDatabaseBuilder(context, NoteItDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        noteRepo = NoteRepository(context, db)
        prefsRepo = UserPreferencesRepository(context)
        plannerRepo = PlannerRepository(db, noteRepo, prefsRepo)
    }

    @After
    fun tearDown() {
        db.close()
        tempRoot.deleteRecursively()
    }

    @Test
    fun noteRepository_folderNotebookPageLifecycleAndTrashIntegrity() = runBlocking {
        val folder = noteRepo.createFolder("University", colorHex = "#2563EB")
        val nb = noteRepo.createNotebook(
            title = "Physics",
            folderId = folder.id,
            initialPageCount = 2
        )
        assertEquals(folder.id, noteRepo.getNotebookById(nb.id)?.folderId)
        val initialPages = noteRepo.getPages(nb.id)
        assertEquals(2, initialPages.size)

        // Save strokes + textbox and verify exact round-trip + strokeCount.
        val content = PageContent(
            strokes = listOf(
                InkStroke(
                    id = "s1",
                    toolType = ToolType.FOUNTAIN,
                    colorArgb = 0xFF1E293B,
                    strokeWidth = 4f,
                    points = listOf(StrokePoint(5f, 5f, 0.5f, 10L), StrokePoint(25f, 25f, 0.7f, 26L))
                )
            ),
            textBoxes = listOf(
                CanvasTextBox(id = "tb1", x = 10f, y = 20f, width = 200f, text = "F = ma")
            )
        )
        val storedJson = noteRepo.savePageContent(nb.id, initialPages[0].id, content)
        assertNotNull(storedJson)

        val reloadedPage0 = noteRepo.getPages(nb.id).first()
        assertEquals(1, reloadedPage0.strokeCount)
        val decoded = PageContentSerializer.decodeOrNull(reloadedPage0.contentJson)
        assertNotNull(decoded)
        assertEquals(listOf("s1"), decoded!!.strokes.map { it.id })
        assertEquals(listOf("F = ma"), decoded.textBoxes.map { it.text })

        // Add page, reorder pages, delete page, verify contiguous pageIndex & pageCount.
        val addedPage = noteRepo.addPage(nb.id)
        var pages = noteRepo.getPages(nb.id)
        assertEquals(3, pages.size)
        assertEquals(3, noteRepo.getNotebookById(nb.id)?.pageCount)

        noteRepo.reorderPage(nb.id, 2, 0)
        pages = noteRepo.getPages(nb.id)
        assertEquals(addedPage.id, pages[0].id)
        assertEquals(listOf(0, 1, 2), pages.map { it.pageIndex })

        assertTrue(noteRepo.deletePage(nb.id, addedPage.id))
        pages = noteRepo.getPages(nb.id)
        assertEquals(2, pages.size)
        assertEquals(listOf(0, 1), pages.map { it.pageIndex })
        assertEquals(2, noteRepo.getNotebookById(nb.id)?.pageCount)

        // Duplicate creates independent copy with matching page content.
        val dup = noteRepo.duplicateNotebook(nb.id)
        assertNotNull(dup)
        assertNotEquals(nb.id, dup!!.id)
        val dupDecoded = PageContentSerializer.decodeOrNull(noteRepo.getPages(dup.id)[0].contentJson)
        assertEquals(listOf("s1"), dupDecoded?.strokes?.map { it.id })

        // Trash records TRASH event; moveToFolder rejects trashed notebook.
        val otherFolder = noteRepo.createFolder("Archive", colorHex = "#64748B")
        noteRepo.moveToTrash(nb.id)
        val trashed = noteRepo.getNotebookById(nb.id)!!
        assertTrue(trashed.isDeleted)
        assertEquals(folder.id, trashed.folderId)
        assertTrue(noteRepo.notebookEvents().any { it.notebookId == nb.id && it.operation == NotebookHistory.TRASH })

        noteRepo.moveNotebookToFolder(nb.id, otherFolder.id)
        assertEquals(folder.id, noteRepo.getNotebookById(nb.id)?.folderId)

        // Deleting original folder preserves trashed notebook; restoreFromTrash keeps folderId = null.
        noteRepo.deleteFolder(folder.id)
        assertTrue(noteRepo.getNotebookById(nb.id)!!.isDeleted)
        noteRepo.restoreFromTrash(nb.id)
        val restored = noteRepo.getNotebookById(nb.id)!!
        assertFalse(restored.isDeleted)
        assertNull(restored.folderId)

        // Trash again and emptyTrash permanently deletes row and records PURGE event.
        noteRepo.moveToTrash(nb.id)
        noteRepo.emptyTrash()
        assertNull(noteRepo.getNotebookById(nb.id))
        assertTrue(noteRepo.notebookEvents().any { it.notebookId == nb.id && it.operation == NotebookHistory.PURGE })
    }

    @Test
    fun plannerRepository_databaseRowsLinkedNotebooksAndCalendarLifecycle() = runBlocking {
        val userDb = plannerRepo.createDatabase(
            name = "Study Tracker",
            icon = "📚",
            colorHex = "#2563EB",
            template = DatabaseStarterTemplate.BLANK
        )
        val numProp = DatabaseProperty(id = "prop-score", name = "Score", type = PropertyType.NUMBER)
        val noteProp = DatabaseProperty(id = "prop-note", name = "Notes", type = PropertyType.NOTEBOOK)
        val dateProp = DatabaseProperty(id = "prop-date", name = "Due", type = PropertyType.DATE)
        plannerRepo.mutateSchema(userDb.id) { schema ->
            schema.copy(properties = schema.properties + listOf(numProp, noteProp, dateProp))
        }

        val row = plannerRepo.createRow(
            databaseId = userDb.id,
            title = "Chapter 1",
            initialProps = mapOf(
                numProp.id to CellValue(number = 95.0),
                dateProp.id to CellValue(dateEpochDay = 20500L)
            )
        )
        assertNotNull(row)
        assertEquals(20500L, row!!.primaryDateEpochDay)

        // Update cell and verify persistence.
        plannerRepo.updateRowCell(userDb.id, row.id, numProp, CellValue(number = 98.5))
        val afterUpdate = plannerRepo.getAllRowsIncludingDeleted(userDb.id).single()
        assertEquals(98.5, PlannerSerializer.decodePropsStrict(afterUpdate.propsJson)[numProp.id]?.number)

        // Link notebook atomically; second call returns the same notebook id.
        val updatedProps = PlannerSerializer.decodePropsStrict(afterUpdate.propsJson)
        val linkedNbId = plannerRepo.saveRowAndCreateOrGetNotebook(
            databaseId = userDb.id,
            rowId = row.id,
            title = "Chapter 1",
            props = updatedProps,
            propertyId = noteProp.id
        )
        assertNotNull(linkedNbId)
        assertTrue(noteRepo.getNotebookById(linkedNbId!!)!!.isDatabaseNotebook)

        val linkedProps = PlannerSerializer.decodePropsStrict(
            plannerRepo.getAllRowsIncludingDeleted(userDb.id).single().propsJson
        )
        assertEquals(linkedNbId, linkedProps[noteProp.id]?.notebookId)
        val repeatedNbId = plannerRepo.saveRowAndCreateOrGetNotebook(
            databaseId = userDb.id,
            rowId = row.id,
            title = "Chapter 1",
            props = linkedProps,
            propertyId = noteProp.id
        )
        assertEquals(linkedNbId, repeatedNbId)

        // Unlink removes the notebookId reference from the row.
        plannerRepo.unlinkNotebookFromCell(userDb.id, row.id, noteProp.id)
        val afterUnlink = PlannerSerializer.decodePropsStrict(
            plannerRepo.getAllRowsIncludingDeleted(userDb.id).single().propsJson
        )
        assertNull(afterUnlink[noteProp.id]?.notebookId)

        // Export + merge round-trip preserves schema, views, and rows.
        val bundle = plannerRepo.exportDatabaseBundle(userDb.id)
        assertNotNull(bundle)
        val merged = PlannerEngine.mergeDatabaseBundles(bundle, bundle!!)
        plannerRepo.applyMergedDatabase(merged, driveFileId = "drv-db-1", syncedAt = System.currentTimeMillis())
        assertEquals(1, plannerRepo.getAllRowsIncludingDeleted(userDb.id).size)
        assertEquals("drv-db-1", plannerRepo.getDatabaseById(userDb.id)?.driveFileId)

        // Soft delete and hard delete (cascading rows).
        plannerRepo.deleteDatabase(userDb.id)
        assertTrue(plannerRepo.getDatabaseById(userDb.id)!!.isDeleted)
        plannerRepo.hardDeleteDatabaseAndRows(userDb.id)
        assertNull(plannerRepo.getDatabaseById(userDb.id))
        assertTrue(plannerRepo.getAllRowsIncludingDeleted(userDb.id).isEmpty())

        // Calendar events CRUD + recurring single-occurrence exclusion.
        val ev = plannerRepo.createCalendarEvent(
            title = "Weekly Sync",
            startDateEpochDay = 20500L,
            endDateEpochDay = 20500L,
            isAllDay = true,
            recurrenceRule = RecurrenceRule.WEEKLY
        )
        plannerRepo.updateCalendarEvent(ev.copy(title = "Weekly Team Sync"))
        assertEquals("Weekly Team Sync", plannerRepo.getCalendarEventById(ev.id)?.title)

        plannerRepo.deleteCalendarEventOccurrence(
            id = ev.id,
            occurrenceStartEpochDay = 20507L,
            scope = RecurringDeleteScope.THIS_ONLY
        )
        val spec = RecurrenceSpec.parse(plannerRepo.getCalendarEventById(ev.id)!!.recurrenceRule)
        assertTrue(20507L in spec.excludedEpochDays)

        plannerRepo.deleteCalendarEvent(ev.id)
        assertTrue(plannerRepo.getCalendarEventById(ev.id)!!.isDeleted)
    }
}
