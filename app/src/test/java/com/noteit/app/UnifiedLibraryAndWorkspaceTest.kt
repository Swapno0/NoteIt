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
import com.noteit.app.data.repository.UnifiedFolderMigrator
import com.noteit.app.documents.DocumentFolderStore
import com.noteit.app.documents.DocumentStore
import com.noteit.app.documents.DocumentTab
import com.noteit.app.documents.DocumentTabsState
import com.noteit.app.model.CoverStyle
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContentStorage
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.TabSplitConfig
import com.noteit.app.ui.editor.EditorTabsManager
import com.noteit.app.ui.editor.TabSplitMemoryStore
import com.noteit.app.ui.library.LibraryFilter
import com.noteit.app.ui.library.LibraryShelfEntry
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class UnifiedLibraryAndWorkspaceTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var db: NoteItDatabase
    private lateinit var container: AppContainer
    private lateinit var vmStore: ViewModelStore
    private lateinit var collectorScope: CoroutineScope

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("noteit-unified-test").toFile()
        PageContentStorage.init(File(tempRoot, "files").apply { mkdirs() })
        PageBinaryCache.init(File(tempRoot, "cache").apply { mkdirs() })
        // Clean any leftover documents/prefs from prior test runs in the same Robolectric process.
        File(context.filesDir, "documents").deleteRecursively()
        context.getSharedPreferences("noteit_tab_split_memory", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("document_sync", Context.MODE_PRIVATE).edit().clear().commit()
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
        File(context.filesDir, "documents").deleteRecursively()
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
    fun unifiedFolderMigration_importsLegacyDocFoldersIdempotentlyAndDoesNotResurrectDeleted() = runBlocking {
        val docFolders = DocumentFolderStore(context)
        val rootFolder = docFolders.createFolder("Study", null, "#2563EB")
        val childFolder = docFolders.createFolder("Physics", rootFolder.id, "#0D9488")

        val migratedFirst = UnifiedFolderMigrator.migrateIfNeeded(
            container.noteRepository,
            container.preferencesRepository,
            docFolders
        )
        assertEquals(2, migratedFirst)

        val roomFolders = container.noteRepository.getAllFoldersIncludingDeleted()
        assertEquals(setOf(rootFolder.id, childFolder.id), roomFolders.map { it.id }.toSet())
        assertEquals(rootFolder.id, roomFolders.first { it.id == childFolder.id }.parentFolderId)

        // Running again is a no-op.
        val migratedSecond = UnifiedFolderMigrator.migrateIfNeeded(
            container.noteRepository,
            container.preferencesRepository,
            docFolders
        )
        assertEquals(0, migratedSecond)

        // Deleting a migrated folder leaves a tombstone and re-running migration must NOT resurrect it.
        container.noteRepository.deleteFolder(childFolder.id)
        val migratedAfterDelete = UnifiedFolderMigrator.migrateIfNeeded(
            container.noteRepository,
            container.preferencesRepository,
            docFolders
        )
        assertEquals(0, migratedAfterDelete)
        assertTrue(container.noteRepository.getFolderById(childFolder.id)!!.isDeleted)
    }

    @Test
    fun deletingUnifiedFolder_reparentsDocumentsToRoot() = runBlocking {
        val folder = container.noteRepository.createFolder("Coursework", null, "#4F46E5")
        val doc = container.documentStore.createDocument(folderId = folder.id, title = "Syllabus")
        assertEquals(folder.id, container.documentStore.load(doc.id).folderId)

        container.noteRepository.deleteFolder(folder.id)

        assertNull(container.documentStore.load(doc.id).folderId)
        assertNull(container.documentStore.summaries.value.first { it.id == doc.id }.folderId)
    }

    @Test
    fun libraryViewModel_unifiesFoldersFavoritesSearchTrashAndEmptyTrash() = runBlocking {
        val vm = createVm("unified-library") { LibraryViewModel(container) }
        val collectJob = collectorScope.launch { vm.uiState.collect() }
        try {
            val folder = container.noteRepository.createFolder("Research", null, "#2563EB")
            val nb = container.noteRepository.createNotebook(
                title = "Lab Notebook",
                folderId = folder.id,
                coverColorHex = "#4F46E5",
                coverStyle = CoverStyle.MINIMAL,
                template = PaperTemplate.RULED,
                paperColorHex = "#FFFFFF",
                initialPageCount = 1
            )
            val doc = container.documentStore.createDocument(folderId = folder.id, title = "Literature Review")

            awaitUntil(description = "home counts include folder items") {
                vm.uiState.value.allCount == 2 && vm.uiState.value.folders.any { it.id == folder.id }
            }

            // Inside the unified folder, both notebook and document appear together.
            vm.selectFolder(folder.id)
            awaitUntil(description = "both notebook and document visible inside folder") {
                val entries = vm.uiState.value.shelfEntries
                entries.any { it is LibraryShelfEntry.NotebookEntry && it.id == nb.id } &&
                    entries.any { it is LibraryShelfEntry.DocumentEntry && it.id == doc.id }
            }

            // Favorites unifies both.
            vm.toggleFavorite(nb)
            vm.toggleDocumentFavorite(doc.id)
            vm.selectFilter(LibraryFilter.FAVORITES)
            awaitUntil(description = "favorites contain both notebook and document") {
                vm.uiState.value.favCount == 2 && vm.uiState.value.shelfEntries.size == 2
            }

            // Trash unifies both and emptyTrash empties both.
            vm.trashSelectedItems(setOf(nb.id), emptySet(), setOf(doc.id))
            vm.selectFilter(LibraryFilter.TRASH)
            awaitUntil(description = "trash contains both notebook and document") {
                vm.uiState.value.trashCount == 2 && vm.uiState.value.shelfEntries.size == 2
            }

            vm.emptyTrash()
            awaitUntil(description = "emptyTrash clears both notebooks and documents") {
                vm.uiState.value.trashCount == 0 && vm.uiState.value.allCount == 0
            }
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun tabSplitMemoryStore_persistsAcrossInstancesAndClearsReferences() {
        val storeA = TabSplitMemoryStore(context)
        val split = TabSplitConfig(secondaryId = "doc-1", secondaryKind = EditorTabKind.DOCUMENT, splitRatio = 0.62f, swapped = true)
        storeA.set("nb-1", EditorTabKind.NOTEBOOK, split)
        storeA.set("nb-2", EditorTabKind.NOTEBOOK, TabSplitConfig("doc-2", EditorTabKind.DOCUMENT))

        // New instance simulates app restart.
        val storeB = TabSplitMemoryStore(context)
        assertEquals(split, storeB.get("nb-1", EditorTabKind.NOTEBOOK))
        assertNotNull(storeB.get("nb-2", EditorTabKind.NOTEBOOK))

        storeB.clearReferencesTo("doc-1", EditorTabKind.DOCUMENT)
        val storeC = TabSplitMemoryStore(context)
        assertNull(storeC.get("nb-1", EditorTabKind.NOTEBOOK))
        assertNotNull(storeC.get("nb-2", EditorTabKind.NOTEBOOK))
    }

    @Test
    fun editorTabsManager_migratesLegacyDocumentTabsAndRemembersPerTabSplits() = runBlocking {
        val nb = container.noteRepository.createNotebook(
            title = "Main NB",
            folderId = null,
            coverColorHex = "#4F46E5",
            coverStyle = CoverStyle.MINIMAL,
            template = PaperTemplate.BLANK,
            paperColorHex = "#FFFFFF",
            initialPageCount = 1
        )
        val doc = container.documentStore.createDocument(folderId = null, title = "Companion Doc")
        container.preferencesRepository.setDocumentTabs(
            DocumentTabsState(tabs = listOf(DocumentTab(doc.id)), activeDocId = doc.id)
        )

        val memory = TabSplitMemoryStore(context)
        val manager = EditorTabsManager(
            prefsRepo = container.preferencesRepository,
            noteRepository = container.noteRepository,
            sessionStore = container.notebookSessionStore,
            documentStore = container.documentStore,
            splitMemoryStore = memory
        )

        awaitUntil(description = "legacy document tab migrated into unified tabs manager") {
            manager.state.value.tabs.any { it.notebookId == doc.id && it.kind == EditorTabKind.DOCUMENT }
        }

        // Open notebook tab and attach a split with the document.
        manager.openTab(nb.id, EditorTabKind.NOTEBOOK)
        val split = TabSplitConfig(secondaryId = doc.id, secondaryKind = EditorTabKind.DOCUMENT, splitRatio = 0.58f, swapped = true)
        manager.updateSplit(nb.id, EditorTabKind.NOTEBOOK, split)
        assertEquals(split, manager.splitFor(nb.id))
        assertEquals(split, memory.get(nb.id, EditorTabKind.NOTEBOOK))

        // Close and reopen the notebook tab — remembered split comes right back!
        manager.closeTab(nb.id)
        manager.openTab(nb.id, EditorTabKind.NOTEBOOK)
        assertEquals(split, manager.splitFor(nb.id))
        assertEquals(EditorTabKind.NOTEBOOK, manager.tabKindFor(nb.id))
        assertEquals(EditorTabKind.DOCUMENT, manager.tabKindFor(doc.id))
    }
}
