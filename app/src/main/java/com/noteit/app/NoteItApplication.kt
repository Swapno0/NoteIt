package com.noteit.app

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.ink.InkStrokeBridge
import com.noteit.app.ink.PageRasterCacheBudgets
import com.noteit.app.ink.StrokeCanvasRenderer
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContentStorage
import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.update.AppVersionComparator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class NoteItApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = activityManager?.let { maxOf(it.largeMemoryClass, it.memoryClass) } ?: 256
        InkStrokeBridge.configureCacheCapacity(InkStrokeBridge.computeRecommendedCacheSize(memoryClassMb))
        StrokeCanvasRenderer.configureImageCacheMaxBytes(
            StrokeCanvasRenderer.computeRecommendedImageCacheKb(memoryClassMb) * 1024
        )

        PageContentStorage.init(filesDir)
        PageBinaryCache.init(cacheDir)
        container = AppContainer(this).apply {
            this.memoryClassMb = memoryClassMb
        }
        container.pdfPageCache.configureCacheCapacity(PdfPageCache.computeRecommendedCacheBytes(memoryClassMb))
        container.pageRasterCache.configureMemoryBudget(PageRasterCacheBudgets.memoryBudgetBytes(memoryClassMb))
        appScope.launch {
            container.noteRepository.externalizeOversizedPageRows()
            container.noteRepository.backfillStrokeCountsIfNeeded()
            PageContentStorage.collectStagedFiles { container.database.pageDao().stagedPageReferences() }
            container.noteRepository.cleanupOrphanedImages()
            cleanupStaleCacheFiles()
            NoteItDatabase.seedIfNeeded(container.database)
            val prefs = container.preferencesRepository.current()
            if (prefs.autoSyncEnabled && !prefs.googleAccountEmail.isNullOrBlank()) {
                container.driveSyncManager.schedulePeriodicSync(true)
            }
        }
    }

    private fun cleanupStaleCacheFiles() {
        runCatching {
            val exportsDir = File(cacheDir, "exports")
            if (exportsDir.isDirectory) {
                exportsDir.listFiles()?.forEach { file ->
                    if (!file.isFile) return@forEach
                    val shouldDelete = when {
                        file.name.startsWith("sync_") && file.name.endsWith(".pdf") -> true
                        file.name.startsWith("NoteIt-") && file.name.endsWith(".apk") -> {
                            val tag = file.name.removePrefix("NoteIt-").removeSuffix(".apk")
                            !AppVersionComparator.isNewer(tag, BuildConfig.VERSION_NAME)
                        }
                        else -> false
                    }
                    if (shouldDelete) {
                        runCatching { file.delete() }
                    }
                }
            }
        }
        runCatching {
            val syncTmpDir = File(cacheDir, "sync_tmp")
            if (syncTmpDir.isDirectory) {
                syncTmpDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.endsWith(".noteit.gz")) {
                        runCatching { file.delete() }
                    }
                }
            }
        }
        PageBinaryCache.pruneDiskCache()
        if (::container.isInitialized) {
            container.pageRasterCache.pruneDiskCache()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                InkStrokeBridge.trimCache(0.5f)
                StrokeCanvasRenderer.trimStrokePathCache(0.5f)
                if (::container.isInitialized) {
                    container.pageRasterCache.trimMemory(0.5f)
                }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                InkStrokeBridge.trimCache(0.25f)
                StrokeCanvasRenderer.trimStrokePathCache(0.1f)
                StrokeCanvasRenderer.clearImageCache()
                if (::container.isInitialized) {
                    container.pdfPageCache.clear()
                    container.pdfTextService.trimMemory()
                    container.pageRasterCache.trimMemory(0.25f)
                    container.sharedPageContentCache.trimCleanEntries(0) { false }
                    container.notifyMemoryTrimmed()
                }
            }
        }
    }
}
