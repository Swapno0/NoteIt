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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.model.EditorTabKind
import com.noteit.app.model.ThemeMode
import com.noteit.app.ui.calendar.CalendarScreen
import com.noteit.app.ui.calendar.CalendarViewModel
import com.noteit.app.ui.databases.DatabaseScreen
import com.noteit.app.ui.databases.DatabaseViewModel
import com.noteit.app.ui.editor.UnifiedWorkspaceScreen
import com.noteit.app.ui.editor.UnifiedWorkspaceViewModel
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

                fun openItemInWorkspace(id: String, kind: EditorTabKind) {
                    container.tabsManager.openTab(id, kind)
                    navController.navigate("editor/$id?kind=${kind.name}") { launchSingleTop = true }
                }

                fun openNotebookInWorkspace(id: String) = openItemInWorkspace(id, EditorTabKind.NOTEBOOK)
                fun openDocumentInWorkspace(id: String) = openItemInWorkspace(id, EditorTabKind.DOCUMENT)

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
                                    navController.navigate("editor/${tab.notebookId}?kind=${tab.kind.name}") {
                                        launchSingleTop = true
                                    }
                                }
                            },
                            onOpenNotebook = ::openNotebookInWorkspace,
                            onOpenDocument = ::openDocumentInWorkspace,
                            onOpenSettings = { navController.navigate("settings") { launchSingleTop = true } },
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
                                        navController.navigate("editor/$nbId?kind=NOTEBOOK") { launchSingleTop = true }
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
                        val rawKind = backStackEntry.arguments?.getString("kind")
                        val routeKind = runCatching { EditorTabKind.valueOf(rawKind.orEmpty()) }
                            .getOrDefault(container.tabsManager.tabKindFor(tabId))
                        val workspace: UnifiedWorkspaceViewModel = viewModel(
                            factory = simpleFactory {
                                val savedId = backStackEntry.savedStateHandle["activeId"] ?: tabId
                                val savedKindRaw = backStackEntry.savedStateHandle.get<String>("activeKind")
                                val savedKind = runCatching { EditorTabKind.valueOf(savedKindRaw.orEmpty()) }
                                    .getOrDefault(routeKind)
                                UnifiedWorkspaceViewModel(applicationContext, container, savedId, savedKind)
                            }
                        )

                        fun switchActive(id: String, kind: EditorTabKind) {
                            backStackEntry.savedStateHandle["activeId"] = id
                            backStackEntry.savedStateHandle["activeKind"] = kind.name
                            workspace.switchTo(id, kind)
                        }

                        UnifiedWorkspaceScreen(
                            ws = workspace,
                            onBack = { navController.popBackStack() },
                            onSwitchTab = ::switchActive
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
