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
        val ok = app.container.driveSyncManager.syncNow()
        return if (ok) Result.success() else Result.retry()
    }
}
