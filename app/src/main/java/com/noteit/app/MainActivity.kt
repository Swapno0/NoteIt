package com.noteit.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.noteit.app.data.preferences.UserPreferences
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

                NavHost(navController = navController, startDestination = "library") {
                    composable("library") {
                        val vm: LibraryViewModel = viewModel(
                            factory = simpleFactory { LibraryViewModel(container) }
                        )
                        LibraryScreen(
                            viewModel = vm,
                            openTabCount = tabsState.tabs.size,
                            onResumeTabs = {
                                container.tabsManager.resumeNotebookId()?.let { id ->
                                    navController.navigate("editor/$id")
                                }
                            },
                            onOpenNotebook = { id ->
                                container.tabsManager.openTab(id)
                                navController.navigate("editor/$id")
                            },
                            onOpenSettings = { navController.navigate("settings") },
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
                                    onOpenNotebook = { nbId ->
                                        container.tabsManager.openTab(nbId)
                                        navController.navigate("editor/$nbId")
                                    }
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
                                        container.tabsManager.openTab(nbId)
                                        if (pageIdx != null) {
                                            container.tabsManager.updatePageIndex(nbId, pageIdx)
                                        }
                                        navController.navigate("editor/$nbId")
                                    },
                                    onOpenDatabase = onOpenDatabase
                                )
                            }
                        )
                    }

                    composable(
                        route = "editor/{notebookId}",
                        arguments = listOf(navArgument("notebookId") { type = NavType.StringType })
                    ) { backStackEntry ->
                        val notebookId = backStackEntry.arguments?.getString("notebookId") ?: return@composable
                        val workspace: EditorWorkspace = viewModel(
                            factory = simpleFactory {
                                EditorWorkspace(container, backStackEntry.savedStateHandle["primaryId"] ?: notebookId)
                            }
                        )
                        fun switchPrimary(id: String) {
                            backStackEntry.savedStateHandle["primaryId"] = id
                            workspace.switchTo(id)
                        }
                        EditorScreen(
                            container = container,
                            viewModel = workspace.primary,
                            onBack = { navController.popBackStack() },
                            onSwitchTab = ::switchPrimary,
                            onCloseTab = { closedId ->
                                val nextId = container.tabsManager.closeTab(closedId)
                                if (closedId == workspace.primaryId) {
                                    if (nextId == null) navController.popBackStack() else switchPrimary(nextId)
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

// Keep the navigation entry and secondary canvas alive. The store owns exactly one
// primary editor, so tab count never determines the number of live page caches.
private class EditorWorkspace(private val container: AppContainer, initialId: String) : ViewModel() {
    private val store = ViewModelStore()
    var primaryId = initialId
        private set
    var primary by mutableStateOf(createPrimary(initialId))
        private set

    private fun createPrimary(id: String, previous: EditorViewModel? = null): EditorViewModel {
        val initial = previous?.state?.value?.forPrimaryTab(container.tabsManager.pageIndexFor(id))
        return ViewModelProvider(store, simpleFactory {
            EditorViewModel(container, id, initial)
        })[EditorViewModel::class.java]
    }

    fun switchTo(id: String) {
        if (id == primaryId) return
        primary.prepareTabSwitch()
        store.clear()
        primaryId = id
        primary = createPrimary(id, primary)
    }

    override fun onCleared() {
        store.clear()
    }
}
