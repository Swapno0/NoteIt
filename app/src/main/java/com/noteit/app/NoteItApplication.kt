package com.noteit.app

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.StrokeCanvasRenderer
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
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = activityManager?.let { maxOf(it.largeMemoryClass, it.memoryClass) } ?: 256
        InkStrokeBridge.configureCacheCapacity(InkStrokeBridge.computeRecommendedCacheSize(memoryClassMb))

        PageContentStorage.init(filesDir)
        container = AppContainer(this)
        appScope.launch {
            container.noteRepository.externalizeOversizedPageRows()
            container.noteRepository.backfillStrokeCountsIfNeeded()
            NoteItDatabase.seedIfNeeded(container.database)
            val prefs = container.preferencesRepository.current()
            if (prefs.autoSyncEnabled && !prefs.googleAccountEmail.isNullOrBlank()) {
                container.driveSyncManager.schedulePeriodicSync(true)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                InkStrokeBridge.trimCache(0.5f)
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                InkStrokeBridge.trimCache(0.25f)
                StrokeCanvasRenderer.clearImageCache()
                if (::container.isInitialized) {
                    container.pdfPageCache.clear()
                }
            }
        }
    }
}
