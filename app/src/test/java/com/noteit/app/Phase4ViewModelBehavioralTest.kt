package com.noteit.app

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.documents.DocumentViewModel
import com.noteit.app.documents.TextBlockKind
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.DatabaseProperty
import com.noteit.app.model.DatabaseStarterTemplate
import com.noteit.app.model.DatabaseViewLayout
import com.noteit.app.model.InkStroke
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.PropertyType
import com.noteit.app.model.RecurrenceRule
import com.noteit.app.model.RecurrenceSpec
import com.noteit.app.model.RecurringDeleteScope
import com.noteit.app.model.StrokePoint
import com.noteit.app.model.ToolType
import com.noteit.app.ui.calendar.CalendarViewModel
import com.noteit.app.ui.databases.DatabaseViewModel
import com.noteit.app.ui.editor.EditorViewModel
import com.noteit.app.ui.editor.PageRead
import com.noteit.app.ui.library.LibraryFilter
import com.noteit.app.ui.library.LibraryViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class Phase4ViewModelBehavioralTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var db: NoteItDatabase
    private lateinit var container: AppContainer
    private lateinit var vmStore: ViewModelStore
    private lateinit var collectorScope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("noteit-vm-test").toFile()
        PageContentStorage.init(File(tempRoot, "files").apply { mkdirs() })
        PageBinaryCache.init(File(tempRoot, "cache").apply { mkdirs() })
        db = Room.inMemoryDatabaseBuilder(context, NoteItDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        container = AppContainer(context, databaseOverride = db)
        vmStore = ViewModelStore()
        collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        collectorScope.cancel()
        vmStore.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        db.close()
        tempRoot.deleteRecursively()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : ViewModel> createVm(key: String, factory: () -> T): T {
        val provider = ViewModelProvider(
            vmStore,
            object : ViewModelProvider.Factory {
                override fun <V : ViewModel> create(modelClass: Class<V>): V = factory() as V
            }
        )
        return provider[key, ViewModel::class.java] as T
    }

    private fun awaitUntil(timeoutMs: Long = 5_000L, description: String = "condition", predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for $description", predicate())
    }

    @Test
    fun libraryViewModel_createsFoldersNotebooksFiltersSearchesFavoritesAndTrash() = runBlocking {
        val vm = createVm("library") { LibraryViewModel(container) }
        val collectJob = collectorScope.launch { vm.uiState.collect() }
        try {
            vm.createFolder("Projects", "#2563EB")
            vm.createNotebook(
                title = "Alpha Notes",
                coverColorHex = "#4F46E5",
                coverStyle = CoverStyle.MINIMAL,
                template = PaperTemplate.RULED,
                paperColorHex = "#FFFFFF",
                isLandscape = false,
                pageCount = 1,
                onCreated = {}
            )
            vm.createNotebook(
                title = "Beta Journal",
                coverColorHex = "#2563EB",
                coverStyle = CoverStyle.MINIMAL,
                template = PaperTemplate.BLANK,
                paperColorHex = "#FFFFFF",
                isLandscape = false,
                pageCount = 1,
                onCreated = {}
            )

            awaitUntil(description = "folder and notebooks in HOME") {
                val s = vm.uiState.value
                s.folders.any { it.name == "Projects" } &&
                    s.notebooks.any { it.title == "Alpha Notes" } &&
                    s.notebooks.any { it.title == "Beta Journal" }
            }

            val alpha = vm.uiState.value.notebooks.first { it.title == "Alpha Notes" }
            vm.toggleFavorite(alpha)
            vm.selectFilter(LibraryFilter.FAVORITES)
            awaitUntil(description = "favorite notebook shown") {
                vm.uiState.value.notebooks.map { it.title } == listOf("Alpha Notes")
            }

            vm.selectFilter(LibraryFilter.ALL_NOTES)
            vm.setSearchQuery("Beta")
            awaitUntil(description = "search filters to Beta") {
                vm.uiState.value.notebooks.map { it.title } == listOf("Beta Journal")
            }

            vm.setSearchQuery("")
            vm.moveToTrash(alpha.id)
            vm.selectFilter(LibraryFilter.TRASH)
            awaitUntil(description = "trashed notebook shown") {
                vm.uiState.value.notebooks.map { it.id } == listOf(alpha.id)
            }

            vm.restoreFromTrash(alpha.id)
            awaitUntil(description = "trash cleared after restore") {
                vm.uiState.value.trashCount == 0
            }

            vm.moveToTrash(alpha.id)
            awaitUntil(description = "alpha in trash before empty") {
                vm.uiState.value.trashCount == 1
            }
            vm.emptyTrash()
            awaitUntil(description = "trash emptied") {
                vm.uiState.value.trashCount == 0
            }
            assertTrue(container.noteRepository.getNotebookById(alpha.id) == null)
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun databaseViewModel_managesViewsPropertiesRowsAndFilters() = runBlocking {
        val dbEntity = container.plannerRepository.createDatabase(
            name = "Backlog",
            template = DatabaseStarterTemplate.BLANK
        )
        val vm = createVm("database") { DatabaseViewModel(container) }
        val collectJob = collectorScope.launch { vm.uiState.collect() }
        try {
            vm.selectDatabase(dbEntity.id)
            awaitUntil(description = "database loaded") {
                vm.uiState.value.isLoaded && vm.uiState.value.database?.id == dbEntity.id
            }

            vm.addView("Board View", DatabaseViewLayout.BOARD)
            awaitUntil(description = "board view added") {
                vm.uiState.value.views.any { it.name == "Board View" }
            }
            val boardView = vm.uiState.value.views.first { it.name == "Board View" }
            vm.renameView(boardView.id, "Sprint Board")
            awaitUntil(description = "view renamed") {
                vm.uiState.value.views.any { it.id == boardView.id && it.name == "Sprint Board" }
            }

            val priorityProp = DatabaseProperty(id = "prio", name = "Priority", type = PropertyType.TEXT)
            vm.addProperty(priorityProp)
            awaitUntil(description = "property added") {
                vm.uiState.value.schema.properties.any { it.id == "prio" }
            }

            var createdRowId: String? = null
            vm.createRow("Fix login") { createdRowId = it }
            vm.createRow("Write docs")
            awaitUntil(description = "rows created") {
                createdRowId != null && vm.uiState.value.allRowCount == 2
            }

            vm.updateRow(createdRowId!!, "Fix login bug", emptyMap())
            awaitUntil(description = "row updated") {
                vm.uiState.value.allRows.any { it.id == createdRowId && it.title == "Fix login bug" }
            }

            vm.setSearchQuery("docs")
            awaitUntil(description = "search filters rows") {
                vm.uiState.value.filteredRowCount == 1 &&
                    vm.uiState.value.allRows.single().title == "Write docs"
            }

            vm.setSearchQuery("")
            vm.deleteRow(createdRowId!!)
            awaitUntil(description = "row deleted") {
                vm.uiState.value.allRowCount == 1
            }

            vm.deleteView(boardView.id)
            awaitUntil(description = "view deleted") {
                vm.uiState.value.views.none { it.id == boardView.id }
            }
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun calendarViewModel_createsEditsDeletesEventsAndDailyNotes() = runBlocking {
        val vm = createVm("calendar") { CalendarViewModel(container) }
        val collectJob = collectorScope.launch { vm.uiState.collect() }
        try {
            val today = LocalDate.now()
            val todayEpoch = today.toEpochDay()
            vm.saveEvent(
                existing = null,
                title = "Standup",
                description = "Daily sync",
                location = "Room A",
                colorHex = "#2563EB",
                startEpochDay = todayEpoch,
                endEpochDay = todayEpoch,
                startTimeMinutes = 540,
                endTimeMinutes = 570,
                isAllDay = false,
                recurrenceRule = RecurrenceRule.WEEKLY
            )

            awaitUntil(description = "event created") {
                runBlocking {
                    container.plannerRepository.getAllCalendarEventsIncludingDeleted()
                        .any { it.title == "Standup" && !it.isDeleted }
                }
            }
            val created = container.plannerRepository.getAllCalendarEventsIncludingDeleted()
                .first { it.title == "Standup" }

            vm.deleteEventOccurrence(
                eventId = created.id,
                occurrenceStartEpochDay = todayEpoch + 7L,
                scope = RecurringDeleteScope.THIS_ONLY
            )
            awaitUntil(description = "recurring exclusion recorded") {
                runBlocking {
                    val ev = container.plannerRepository.getCalendarEventById(created.id)
                    ev != null && (todayEpoch + 7L) in RecurrenceSpec.parse(ev.recurrenceRule).excludedEpochDays
                }
            }

            vm.deleteEvent(created.id)
            awaitUntil(description = "event soft-deleted") {
                runBlocking {
                    container.plannerRepository.getCalendarEventById(created.id)?.isDeleted == true
                }
            }

            var firstDailyId: String? = null
            var secondDailyId: String? = null
            vm.openOrCreateDailyNote(today) { firstDailyId = it }
            awaitUntil(description = "first daily note created") { firstDailyId != null }
            vm.openOrCreateDailyNote(today) { secondDailyId = it }
            awaitUntil(description = "second daily note reused") { secondDailyId != null }
            assertEquals(firstDailyId, secondDailyId)
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun editorViewModel_commitsStrokesSupportsUndoRedoPageOpsAndPersists() = runBlocking {
        val nb = container.noteRepository.createNotebook("Sketchbook", initialPageCount = 1)
        val initialPage = container.noteRepository.getPages(nb.id).single()
        val vm = createVm("editor") { EditorViewModel(container, nb.id) }

        awaitUntil(description = "editor page ready") {
            vm.state.value.pageRead == PageRead.READY && vm.state.value.pages.isNotEmpty()
        }

        val stroke = InkStroke(
            id = "vm-stroke-1",
            toolType = ToolType.FOUNTAIN,
            colorArgb = 0xFF1E293B,
            strokeWidth = 4f,
            points = listOf(StrokePoint(10f, 10f, 0.5f, 1L), StrokePoint(40f, 40f, 0.7f, 17L))
        )
        vm.onStrokesCommittedToPage(0, initialPage.id, listOf(stroke))
        assertTrue(vm.state.value.canUndo)
        assertEquals(listOf("vm-stroke-1"), vm.state.value.currentContent.strokes.map { it.id })

        vm.undo()
        assertTrue(vm.state.value.currentContent.strokes.isEmpty())
        assertTrue(vm.state.value.canRedo)

        vm.redo()
        assertEquals(listOf("vm-stroke-1"), vm.state.value.currentContent.strokes.map { it.id })

        vm.addPage()
        awaitUntil(description = "second page added") {
            vm.state.value.pages.size == 2
        }

        vm.flushSaveImmediately(refreshRaster = false)
        awaitUntil(description = "stroke persisted to Room") {
            runBlocking {
                val p0 = container.noteRepository.getPages(nb.id).firstOrNull { it.id == initialPage.id }
                val decoded = p0?.let { PageContentSerializer.decodeOrNull(it.contentJson) }
                decoded?.strokes?.map { it.id } == listOf("vm-stroke-1")
            }
        }
    }

    @Test
    fun documentViewModel_createsEditsSplitsUndoesAndPersistsToStore() = runBlocking {
        val store = container.documentStore
        val vm = createVm("document") { DocumentViewModel(context, store) }

        vm.create()
        awaitUntil(description = "new document opened") { vm.document != null }
        val docId = vm.document!!.id
        val firstBlockId = vm.document!!.blocks.first().id

        vm.update(firstBlockId) { it.copy(kind = TextBlockKind.TEXT, text = "Hello World") }
        vm.split(firstBlockId, before = "Hello ", after = "World")
        assertTrue(vm.document!!.blocks.size >= 2)
        assertEquals("Hello ", vm.document!!.blocks[0].text)
        assertEquals("World", vm.document!!.blocks[1].text)

        val secondBlockId = vm.document!!.blocks[1].id
        vm.indent(secondBlockId, out = false)
        assertEquals(1, vm.document!!.blocks[1].depth)

        vm.undo()
        assertEquals(0, vm.document!!.blocks[1].depth)

        vm.undo(forward = true)
        assertEquals(1, vm.document!!.blocks[1].depth)

        vm.showLibrary()
        store.flushPendingSaves()

        val persisted = store.load(docId)
        assertEquals("Hello ", persisted.blocks[0].text)
        assertEquals("World", persisted.blocks[1].text)
        assertEquals(1, persisted.blocks[1].depth)
        assertFalse(persisted.deleted)
        assertNotNull(persisted.id)
    }
}
