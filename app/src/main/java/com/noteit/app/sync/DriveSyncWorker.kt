package com.noteit.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.noteit.app.NoteItApplication

class DriveSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? NoteItApplication ?: return Result.failure()
        val prefs = app.container.preferencesRepository.current()
        if (!prefs.autoSyncEnabled || prefs.googleAccountEmail.isNullOrBlank()) {
            return Result.success()
        }
        val ok = app.container.driveSyncManager.syncNow()
        return if (ok || app.container.driveSyncManager.uiState.value.needsSignIn) {
            Result.success()
        } else {
            Result.retry()
        }
    }
}
