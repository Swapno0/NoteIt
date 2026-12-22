package com.noteit.app

import android.app.Application
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.model.PageContentStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class NoteItApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        PageContentStorage.init(filesDir)
        container = AppContainer(this)
        appScope.launch {
            container.noteRepository.externalizeOversizedPageRows()
            NoteItDatabase.seedIfNeeded(container.database)
            val prefs = container.preferencesRepository.current()
            if (prefs.autoSyncEnabled && !prefs.googleAccountEmail.isNullOrBlank()) {
                container.driveSyncManager.schedulePeriodicSync(true)
            }
        }
    }
}
