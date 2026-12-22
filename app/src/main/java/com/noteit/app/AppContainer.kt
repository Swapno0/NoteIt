package com.noteit.app

import android.content.Context
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.DeviceCalendarRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.data.repository.PlannerRepository
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.pdf.PdfImportManager
import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.sync.DriveSyncManager
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.GoogleDriveAuthManager
import com.noteit.app.ui.editor.EditorTabsManager
import com.noteit.app.update.AppUpdateManager
import kotlinx.coroutines.flow.MutableStateFlow

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val clipboard: MutableStateFlow<AppClipboardItem?> = MutableStateFlow(null)

    val database: NoteItDatabase by lazy { NoteItDatabase.getInstance(appContext) }
    val preferencesRepository: UserPreferencesRepository by lazy { UserPreferencesRepository(appContext) }
    val noteRepository: NoteRepository by lazy { NoteRepository(appContext, database) }
    val plannerRepository: PlannerRepository by lazy { PlannerRepository(database, noteRepository) }
    val deviceCalendarRepository: DeviceCalendarRepository by lazy { DeviceCalendarRepository(appContext) }
    val tabsManager: EditorTabsManager by lazy { EditorTabsManager(preferencesRepository, noteRepository) }
    val pdfPageCache: PdfPageCache by lazy { PdfPageCache() }
    val pdfImportManager: PdfImportManager by lazy {
        PdfImportManager(appContext, database, noteRepository, pdfPageCache)
    }
    val pdfExportManager: PdfExportManager by lazy {
        PdfExportManager(appContext, noteRepository, pdfPageCache)
    }
    val driveAuthManager: GoogleDriveAuthManager by lazy { GoogleDriveAuthManager(appContext) }
    val driveApiClient: GoogleDriveApiClient by lazy { GoogleDriveApiClient() }
    val appUpdateManager: AppUpdateManager by lazy { AppUpdateManager(appContext) }
    val driveSyncManager: DriveSyncManager by lazy {
        DriveSyncManager(
            context = appContext,
            repository = noteRepository,
            plannerRepository = plannerRepository,
            prefsRepo = preferencesRepository,
            authManager = driveAuthManager,
            apiClient = driveApiClient,
            pdfExportManager = pdfExportManager,
            pdfPageCache = pdfPageCache
        ).also { manager ->
            noteRepository.onLocalDataChanged = {
                manager.requestDebouncedSync()
            }
            plannerRepository.onLocalDataChanged = {
                manager.markPlannerDataChanged()
            }
        }
    }
}
