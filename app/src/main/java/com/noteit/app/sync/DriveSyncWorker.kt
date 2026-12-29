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
        val syncManager = app.container.driveSyncManager
        if (syncManager.isEditorActive) {
            syncManager.markEditedInEditor()
            return Result.success()
        }
        val ok = syncManager.syncNow()
        return if (ok || syncManager.uiState.value.needsSignIn || syncManager.isEditorActive) {
            Result.success()
        } else {
            Result.retry()
        }
    }
}
