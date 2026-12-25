package com.noteit.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.noteit.app.data.local.NotebookEntity
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.documents.DocumentEditorPane
import com.noteit.app.documents.DocumentViewModel
import com.noteit.app.documents.DocumentsListScreen
import com.noteit.app.model.EditorTabKind
import com.noteit.app.ui.calendar.CalendarScreen
import com.noteit.app.ui.calendar.CalendarViewModel
import com.noteit.app.ui.databases.DatabaseScreen
import com.noteit.app.ui.databases.DatabaseViewModel
import com.noteit.app.ui.editor.EditorScreen
import com.noteit.app.ui.editor.EditorViewModel
import com.noteit.app.ui.library.LibraryScreen
import com.noteit.app.ui.library.LibraryViewModel
import com.noteit.app.ui.settings.SettingsScreen
import com.noteit.app.ui.settings.SettingsViewModel
import com.noteit.app.ui.theme.NoteItTheme
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as NoteItApplication).container

        setContent {
            val prefs by container.preferencesRepository.preferencesFlow
                .collectAsState(initial = UserPreferences())

            NoteItTheme(themeMode = prefs.themeMode) {
                val navController = rememberNavController()
                val tabsState by container.tabsManager.state.collectAsState()
                fun openTabInWorkspace(id: String, kind: EditorTabKind) {
                    container.tabsManager.openTab(id, kind)
                    navController.navigate("editor/$id?kind=${kind.name}")
                }

                NavHost(navController = navController, startDestination = "library") {
                    composable("library") {
                        val vm: LibraryViewModel = viewModel(
                            factory = simpleFactory { LibraryViewModel(container) }
                        )
                        LibraryScreen(
                            viewModel = vm,
                            openTabCount = tabsState.tabs.size,
                            onResumeTabs = {
                                container.tabsManager.resumeTab()?.let { tab ->
                                    navController.navigate("editor/${tab.notebookId}?kind=${tab.kind.name}")
                                }
                            },
                            onOpenNotebook = { id -> openTabInWorkspace(id, EditorTabKind.NOTEBOOK) },
                            onOpenDocument = { id -> openTabInWorkspace(id, EditorTabKind.DOCUMENT) },
                            onOpenSettings = { navController.navigate("settings") },
                            onOpenDocuments = { navController.navigate("documents") },
                            databaseContent = { dbId, isWide, onOpenDrawer ->
                                val dbVm: DatabaseViewModel = viewModel(
                                    key = "database-main",
                                    factory = simpleFactory { DatabaseViewModel(container) }
                                )
                                LaunchedEffect(dbId) { dbVm.selectDatabase(dbId) }
                                DatabaseScreen(
                                    viewModel = dbVm,
                                    isWideScreen = isWide,
                                    onOpenDrawer = onOpenDrawer,
                                    onOpenNotebook = { nbId -> openTabInWorkspace(nbId, EditorTabKind.NOTEBOOK) }
                                )
                            },
                            calendarContent = { isWide, onOpenDrawer, onOpenDatabase ->
                                val calVm: CalendarViewModel = viewModel(
                                    key = "calendar-main",
                                    factory = simpleFactory { CalendarViewModel(container) }
                                )
                                CalendarScreen(
                                    viewModel = calVm,
                                    isWideScreen = isWide,
                                    onOpenDrawer = onOpenDrawer,
                                    onOpenNotebook = { nbId, pageIdx ->
                                        container.tabsManager.openTab(nbId, EditorTabKind.NOTEBOOK)
                                        if (pageIdx != null) {
                                            container.tabsManager.updatePageIndex(nbId, pageIdx)
                                        }
                                        navController.navigate("editor/$nbId?kind=${EditorTabKind.NOTEBOOK.name}")
                                    },
                                    onOpenDatabase = onOpenDatabase
                                )
                            }
                        )
                    }

                    composable(
                        route = "editor/{tabId}?kind={kind}",
                        arguments = listOf(
                            navArgument("tabId") { type = NavType.StringType },
                            navArgument("kind") {
                                type = NavType.StringType
                                defaultValue = EditorTabKind.NOTEBOOK.name
                            }
                        )
                    ) { backStackEntry ->
                        val tabId = backStackEntry.arguments?.getString("tabId") ?: return@composable
                        val kindArg = backStackEntry.arguments?.getString("kind")
                        val initialKind = runCatching {
                            EditorTabKind.valueOf(kindArg ?: EditorTabKind.NOTEBOOK.name)
                        }.getOrDefault(EditorTabKind.NOTEBOOK)
                        val workspace: EditorWorkspace = viewModel(
                            factory = simpleFactory {
                                val savedId = backStackEntry.savedStateHandle["activeId"] ?: tabId
                                val savedKind = backStackEntry.savedStateHandle.get<String>("activeKind")
                                    ?.let { runCatching { EditorTabKind.valueOf(it) }.getOrNull() }
                                    ?: initialKind
                                EditorWorkspace(applicationContext, container, savedId, savedKind)
                            }
                        )
                        val allNotebooks by workspace.allNotebooks.collectAsState()
                        val notebooksById = remember(allNotebooks) { allNotebooks.associateBy { it.id } }

                        fun switchActive(id: String, kind: EditorTabKind) {
                            backStackEntry.savedStateHandle["activeId"] = id
                            backStackEntry.savedStateHandle["activeKind"] = kind.name
                            workspace.switchTo(id, kind)
                        }
                        fun closeTab(closedId: String) {
                            if (closedId == workspace.activeId && workspace.activeKind == EditorTabKind.DOCUMENT) {
                                workspace.documentVm.leave()
                            }
                            val nextId = container.tabsManager.closeTab(closedId)
                            if (closedId == workspace.activeId) {
                                if (nextId == null) navController.popBackStack()
                                else switchActive(nextId, container.tabsManager.tabKindFor(nextId))
                            }
                        }

                        if (workspace.activeKind == EditorTabKind.DOCUMENT) {
                            DocumentEditorPane(
                                vm = workspace.documentVm,
                                container = container,
                                tabsState = tabsState,
                                notebooksById = notebooksById,
                                allNotebooks = allNotebooks,
                                onBack = { navController.popBackStack() },
                                onSwitchTab = ::switchActive,
                                onCloseTab = ::closeTab,
                                onCreateNewNote = {
                                    workspace.createNotebookAndSwitch { id, kind -> switchActive(id, kind) }
                                },
                                onCreateNewDocument = {
                                    workspace.createDocumentAndSwitch { id, kind -> switchActive(id, kind) }
                                }
                            )
                        } else {
                            val primary = workspace.primary
                            if (primary != null) {
                                EditorScreen(
                                    container = container,
                                    viewModel = primary,
                                    onBack = { navController.popBackStack() },
                                    onSwitchTab = ::switchActive,
                                    onCloseTab = ::closeTab,
                                    onCreateNewDocument = {
                                        workspace.createDocumentAndSwitch { id, kind -> switchActive(id, kind) }
                                    }
                                )
                            }
                        }
                    }

                    composable("documents") {
                        val folders by container.noteRepository.observeFolders().collectAsState(initial = emptyList())
                        val scope = rememberCoroutineScope()
                        DocumentsListScreen(
                            store = container.documentStore,
                            pdfExporter = container.documentPdfExporter,
                            folders = folders,
                            onBack = { navController.popBackStack() },
                            onOpenDocument = { id -> openTabInWorkspace(id, EditorTabKind.DOCUMENT) },
                            onCreateDocument = {
                                scope.launch {
                                    val doc = container.documentStore.createDocument()
                                    openTabInWorkspace(doc.id, EditorTabKind.DOCUMENT)
                                }
                            },
                            onMoveDocument = { id, folderId ->
                                scope.launch { container.documentStore.moveDocument(id, folderId) }
                            },
                            onDeleteDocument = { id ->
                                scope.launch {
                                    container.tabsManager.closeTab(id)
                                    container.documentStore.deleteDocument(id)
                                }
                            }
                        )
                    }

                    composable("settings") {
                        val vm: SettingsViewModel = viewModel(
                            factory = simpleFactory { SettingsViewModel(container) }
                        )
                        SettingsScreen(
                            viewModel = vm,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val container = (application as NoteItApplication).container
        container.refreshTodayDate()
        container.driveSyncManager.requestForegroundSync()
    }

    override fun onStop() {
        super.onStop()
        (application as NoteItApplication).container.driveSyncManager.requestSyncOnAppBackground()
    }
}

private fun <T : ViewModel> simpleFactory(creator: () -> T): ViewModelProvider.Factory {
    return object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <VM : ViewModel> create(modelClass: Class<VM>): VM = creator() as VM
    }
}

// Keep the navigation entry and secondary canvas alive. At most one primary notebook editor
// OR one active typed document body stays loaded, so tab count never drives RAM usage.
private class EditorWorkspace(
    appContext: Context,
    private val container: AppContainer,
    initialId: String,
    initialKind: EditorTabKind
) : ViewModel() {
    private val store = ViewModelStore()
    val documentVm = DocumentViewModel(appContext, container.documentStore)
    val allNotebooks: StateFlow<List<NotebookEntity>> = container.noteRepository.observeNotebooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    var activeId by mutableStateOf(initialId)
        private set
    var activeKind by mutableStateOf(initialKind)
        private set
    var primary by mutableStateOf<EditorViewModel?>(null)
        private set

    init {
        if (initialKind == EditorTabKind.NOTEBOOK) {
            primary = createPrimary(initialId)
        } else {
            container.driveSyncManager.setEditorActive(true)
            documentVm.open(initialId)
        }
    }

    private fun createPrimary(id: String, previous: EditorViewModel? = null): EditorViewModel {
        val initial = previous?.state?.value?.forPrimaryTab(container.tabsManager.pageIndexFor(id))
        return ViewModelProvider(store, simpleFactory {
            EditorViewModel(container, id, initial)
        })[EditorViewModel::class.java]
    }

    fun switchTo(id: String, kind: EditorTabKind) {
        if (id == activeId && kind == activeKind) return
        val previousPrimary = primary
        if (previousPrimary != null) {
            previousPrimary.prepareTabSwitch()
            store.clear()
            primary = null
        }
        if (activeKind == EditorTabKind.DOCUMENT && kind == EditorTabKind.NOTEBOOK) {
            documentVm.showLibrary()
        }
        activeId = id
        activeKind = kind
        container.tabsManager.openTab(id, kind)
        if (kind == EditorTabKind.NOTEBOOK) {
            primary = createPrimary(id, previousPrimary)
        } else {
            container.driveSyncManager.setEditorActive(true)
            documentVm.open(id)
        }
    }

    fun createNotebookAndSwitch(onSwitched: (String, EditorTabKind) -> Unit) {
        viewModelScope.launch {
            val prefs = container.preferencesRepository.current()
            val created = container.noteRepository.createNotebook(
                title = "Untitled Note",
                template = prefs.defaultTemplate,
                paperColorHex = prefs.defaultPaperColorHex
            )
            onSwitched(created.id, EditorTabKind.NOTEBOOK)
        }
    }

    fun createDocumentAndSwitch(onSwitched: (String, EditorTabKind) -> Unit) {
        viewModelScope.launch {
            val created = container.documentStore.createDocument()
            onSwitched(created.id, EditorTabKind.DOCUMENT)
        }
    }

    override fun onCleared() {
        documentVm.leave()
        if (primary != null) {
            // EditorViewModel.onCleared() releases the sync gate when not switching tabs.
            store.clear()
        } else {
            store.clear()
            container.driveSyncManager.requestSyncAfterEditorExit()
        }
    }
}
