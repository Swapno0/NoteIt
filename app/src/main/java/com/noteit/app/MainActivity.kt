package com.noteit.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.documents.DocumentsWorkspaceScreen
import com.noteit.app.documents.DocumentsWorkspaceViewModel
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.ThemeMode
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
import com.noteit.app.ui.theme.ThemeTypefaces

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as NoteItApplication).container

        setContent {
            val prefsOrNull by container.preferencesRepository.preferencesFlow
                .collectAsState(initial = null)
            val prefs = prefsOrNull ?: UserPreferences(themeMode = ThemeTypefaces.currentThemeMode)
            LaunchedEffect(prefsOrNull?.themeMode) {
                prefsOrNull?.let { ThemeTypefaces.setThemeMode(it.themeMode) }
            }
            DisposableEffect(prefs.themeMode) {
                val barStyle = if (prefs.themeMode == ThemeMode.LIGHT) {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    )
                } else {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                onDispose {}
            }

            NoteItTheme(themeMode = prefs.themeMode) {
                val navController = rememberNavController()
                val tabsState by container.tabsManager.state.collectAsState()

                fun openNotebookInWorkspace(id: String) {
                    container.tabsManager.openTab(id, EditorTabKind.NOTEBOOK)
                    navController.navigate("editor/$id") { launchSingleTop = true }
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
                                    navController.navigate("editor/${tab.notebookId}") { launchSingleTop = true }
                                }
                            },
                            onOpenNotebook = ::openNotebookInWorkspace,
                            onOpenSettings = { navController.navigate("settings") { launchSingleTop = true } },
                            onOpenDocuments = { navController.navigate("documents") { launchSingleTop = true } },
                            databaseContent = { dbId, isWide ->
                                val dbVm: DatabaseViewModel = viewModel(
                                    key = "database-main",
                                    factory = simpleFactory { DatabaseViewModel(container) }
                                )
                                LaunchedEffect(dbId) { dbVm.selectDatabase(dbId) }
                                DatabaseScreen(
                                    viewModel = dbVm,
                                    isWideScreen = isWide,
                                    onOpenNotebook = ::openNotebookInWorkspace
                                )
                            },
                            calendarContent = { isWide, onOpenDatabase ->
                                val calVm: CalendarViewModel = viewModel(
                                    key = "calendar-main",
                                    factory = simpleFactory { CalendarViewModel(container) }
                                )
                                CalendarScreen(
                                    viewModel = calVm,
                                    isWideScreen = isWide,
                                    onOpenNotebook = { nbId, pageIdx ->
                                        container.tabsManager.openTab(nbId, EditorTabKind.NOTEBOOK)
                                        if (pageIdx != null) {
                                            container.tabsManager.updatePageIndex(nbId, pageIdx)
                                        }
                                        navController.navigate("editor/$nbId") { launchSingleTop = true }
                                    },
                                    onOpenDatabase = onOpenDatabase
                                )
                            }
                        )
                    }

                    composable(
                        route = "editor/{tabId}",
                        arguments = listOf(
                            navArgument("tabId") { type = NavType.StringType }
                        )
                    ) { backStackEntry ->
                        val tabId = backStackEntry.arguments?.getString("tabId") ?: return@composable
                        val workspace: EditorWorkspace = viewModel(
                            factory = simpleFactory {
                                val savedId = backStackEntry.savedStateHandle["activeId"] ?: tabId
                                EditorWorkspace(container, savedId)
                            }
                        )

                        fun switchActive(id: String) {
                            backStackEntry.savedStateHandle["activeId"] = id
                            workspace.switchTo(id)
                        }

                        fun closeTab(closedId: String) {
                            val nextId = container.tabsManager.closeTab(closedId)
                            if (closedId == workspace.activeId) {
                                if (nextId == null) navController.popBackStack()
                                else switchActive(nextId)
                            }
                        }

                        val primary = workspace.primary
                        if (primary != null) {
                            EditorScreen(
                                container = container,
                                viewModel = primary,
                                onBack = { navController.popBackStack() },
                                onSwitchTab = { id, _ -> switchActive(id) },
                                onCloseTab = ::closeTab
                            )
                        }
                    }

                    composable("documents") {
                        val ws: DocumentsWorkspaceViewModel = viewModel(
                            factory = simpleFactory { DocumentsWorkspaceViewModel(applicationContext, container) }
                        )
                        DocumentsWorkspaceScreen(
                            ws = ws,
                            onBackToLibrary = { navController.popBackStack() }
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
        container.driveSyncManager.onAppForeground()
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

// Notebook-only editor workspace; typed Documents live in their own isolated DocumentsWorkspaceViewModel.
private class EditorWorkspace(
    private val container: AppContainer,
    initialId: String
) : ViewModel() {
    private val store = ViewModelStore()

    var activeId by mutableStateOf(initialId)
        private set
    var primary by mutableStateOf<EditorViewModel?>(null)
        private set

    init {
        primary = createPrimary(initialId)
    }

    private fun createPrimary(id: String, previous: EditorViewModel? = null): EditorViewModel {
        val initial = previous?.state?.value?.forPrimaryTab(container.tabsManager.pageIndexFor(id))
        return ViewModelProvider(store, simpleFactory {
            EditorViewModel(container, id, initial)
        })[EditorViewModel::class.java]
    }

    fun switchTo(id: String) {
        if (id == activeId) return
        val previousPrimary = primary
        if (previousPrimary != null) {
            previousPrimary.prepareTabSwitch()
            store.clear()
            primary = null
        }
        activeId = id
        container.tabsManager.openTab(id, EditorTabKind.NOTEBOOK)
        primary = createPrimary(id, previousPrimary)
    }

    override fun onCleared() {
        // EditorViewModel.onCleared() releases the sync gate when not switching tabs.
        store.clear()
    }
}
