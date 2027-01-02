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
import com.noteit.app.ui.theme.ThemeTypefaces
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
        ThemeTypefaces.init(this)
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = activityManager?.let { maxOf(it.largeMemoryClass, it.memoryClass) } ?: 256
        val memInfo = ActivityManager.MemoryInfo()
        val totalRamMb = if (activityManager != null) {
            activityManager.getMemoryInfo(memInfo)
            (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1024L)
        } else {
            4096L
        }
        val isLowRamDevice = activityManager?.isLowRamDevice ?: false
        val memoryProfile = DeviceMemoryProfile(
            totalRamMb = totalRamMb,
            memoryClassMb = memoryClassMb,
            isLowRamDevice = isLowRamDevice
        )
        InkStrokeBridge.configureCacheCapacity(DeviceMemoryBudgets.nativeInkStrokeCacheEntries(memoryProfile))
        StrokeCanvasRenderer.configureImageCacheMaxBytes(
            DeviceMemoryBudgets.imageBitmapCacheBytes(memoryProfile)
        )

        PageContentStorage.init(filesDir)
        PageBinaryCache.init(cacheDir)
        container = AppContainer(this).apply {
            this.memoryClassMb = memoryClassMb
            this.memoryProfile = memoryProfile
        }
        container.pdfPageCache.configureCacheCapacity(DeviceMemoryBudgets.pdfPageCacheBytes(memoryProfile))
        container.pageTileCache.configureMemoryBudget(DeviceMemoryBudgets.pageTileCacheBytes(memoryProfile))
        container.pageRasterCache.configureMemoryBudget(DeviceMemoryBudgets.pageRasterCacheBytes(memoryProfile))
        appScope.launch {
            ThemeTypefaces.preload()
            container.noteRepository.externalizeOversizedPageRows()
            container.noteRepository.backfillStrokeCountsIfNeeded()
            container.noteRepository.cleanupOrphanedPageFiles()
            val protectedImages = when (val clip = container.clipboard.value) {
                is com.noteit.app.model.AppClipboardItem.CapturedImage -> setOf(clip.fileName)
                is com.noteit.app.model.AppClipboardItem.Selection ->
                    clip.content.images.mapTo(HashSet()) { it.fileName }
                null -> emptySet()
            }
            val isSafeForCleanup = { container.sharedEditorResources.registry.activePaneCount() == 0 }
            container.noteRepository.cleanupOrphanedImages(
                protectedFileNames = protectedImages,
                isSafeToRun = isSafeForCleanup
            )
            container.noteRepository.cleanupOrphanedPdfs(isSafeToRun = isSafeForCleanup)
            cleanupStaleCacheFiles()
            NoteItDatabase.seedIfNeeded(container.database)
            val prefs = container.preferencesRepository.current()
            ThemeTypefaces.setThemeMode(prefs.themeMode)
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
                        file.name.startsWith("NoteIt-") && file.name.endsWith(".apk.tmp") -> true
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
        val now = System.currentTimeMillis()
        val staleMs = 5L * 60_000L
        runCatching {
            val syncTmpDir = File(cacheDir, "sync_tmp")
            if (syncTmpDir.isDirectory) {
                syncTmpDir.listFiles()?.forEach { file ->
                    if (file.isFile && now - file.lastModified() > staleMs) {
                        runCatching { file.delete() }
                    }
                }
            }
        }
        runCatching {
            com.noteit.app.sync.RestoreStagingCache(filesDir).pruneStale(nowMs = now)
            com.noteit.app.sync.RestoreStagingCache.pruneStalePartialDownloads(File(filesDir, "pdfs"), nowMs = now)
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
                    container.pdfPageCache.trimMemory(0.5f)
                    container.pageTileCache.trimMemory(0.5f)
                }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                InkStrokeBridge.trimCache(0.25f)
                StrokeCanvasRenderer.trimStrokePathCache(0.1f)
                StrokeCanvasRenderer.clearImageCache()
                if (::container.isInitialized) {
                    container.pdfPageCache.evictMemoryCacheOnly()
                    appScope.launch { container.pdfPageCache.clear() }
                    container.pageTileCache.clear()
                    container.pdfTextService.trimMemory()
                    container.pageRasterCache.trimMemory(0.25f)
                    container.sharedEditorResources.trimCleanEntriesForLowMemory()
                    container.notifyMemoryTrimmed()
                }
            }
        }
    }
}
