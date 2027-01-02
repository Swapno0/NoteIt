package com.noteit.app

import android.content.Context
import com.noteit.app.data.local.NoteItDatabase
import com.noteit.app.data.preferences.UserPreferencesRepository
import com.noteit.app.data.repository.DeviceCalendarRepository
import com.noteit.app.data.repository.NoteRepository
import com.noteit.app.data.repository.PlannerRepository
import com.noteit.app.ink.PageRasterCache
import com.noteit.app.ink.PageRasterCacheBudgets
import com.noteit.app.ink.PageTileCache
import com.noteit.app.model.AppClipboardItem
import com.noteit.app.model.PageBinaryCache
import com.noteit.app.model.PageContent
import com.noteit.app.pdf.PdfExportManager
import com.noteit.app.pdf.PdfImportManager
import com.noteit.app.pdf.PdfPageCache
import com.noteit.app.sync.DriveSyncManager
import com.noteit.app.sync.GoogleDriveApiClient
import com.noteit.app.sync.GoogleDriveAuthManager
import com.noteit.app.ui.editor.EditorTabsManager
import com.noteit.app.ui.editor.PageContentCacheBudgets
import com.noteit.app.ui.editor.SharedEditorResources
import com.noteit.app.ui.editor.WeightedPageContentCache
import com.noteit.app.update.AppUpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.time.LocalDate

class AppContainer(
    context: Context,
    private val databaseOverride: NoteItDatabase? = null
) {
    val appContext: Context = context.applicationContext
    private val appCallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile var memoryClassMb: Int = 256
    @Volatile var memoryProfile: DeviceMemoryProfile = DeviceMemoryProfile(
        totalRamMb = 4096L,
        memoryClassMb = 256,
        isLowRamDevice = false
    )

    val clipboard: MutableStateFlow<AppClipboardItem?> = MutableStateFlow(null)
    val todayEpochDay: MutableStateFlow<Long> = MutableStateFlow(LocalDate.now().toEpochDay())
    val memoryTrimGeneration: MutableStateFlow<Int> = MutableStateFlow(0)

    fun refreshTodayDate() {
        val now = LocalDate.now().toEpochDay()
        if (todayEpochDay.value != now) {
            todayEpochDay.value = now
        }
    }

    fun notifyMemoryTrimmed() {
        memoryTrimGeneration.value = memoryTrimGeneration.value + 1
    }

    val documentStore by lazy {
        com.noteit.app.documents.DocumentStore(appContext).also { store ->
            store.onChanged = { driveSyncManager.requestDebouncedSync() }
            store.onHistoryChanged = { driveSyncManager.requestHistorySync() }
        }
    }
    val documentFolderStore by lazy {
        com.noteit.app.documents.DocumentFolderStore(appContext).also { store ->
            store.onChanged = {
                appCallbackScope.launch {
                    syncMetadataStore.markDocumentFoldersDirty()
                    driveSyncManager.requestDebouncedSync()
                }
            }
        }
    }
    val documentPdfExporter by lazy { com.noteit.app.documents.DocumentPdfExporter(appContext, documentStore) }
    val documentMarkdownExporter by lazy { com.noteit.app.documents.DocumentMarkdownExporter(appContext) }
    val documentMarkdownImporter by lazy { com.noteit.app.documents.DocumentMarkdownImporter(appContext) }
    val syncMetadataStore by lazy { com.noteit.app.sync.SyncMetadataStore(appContext, database) }

    val database: NoteItDatabase by lazy { databaseOverride ?: NoteItDatabase.getInstance(appContext) }
    val preferencesRepository: UserPreferencesRepository by lazy { UserPreferencesRepository(appContext) }
    val noteRepository: NoteRepository by lazy {
        NoteRepository(appContext, database, syncMetadataStore).also { repo ->
            repo.onHistoryChanged = { driveSyncManager.requestHistorySync() }
            repo.onLocalDataChanged = { driveSyncManager.requestDebouncedSync() }
            repo.onFolderDeleted = { deletedId ->
                documentStore.reparentDocumentsFromFolder(deletedId, null)
            }
        }
    }
    val plannerRepository: PlannerRepository by lazy {
        PlannerRepository(database, noteRepository, preferencesRepository, syncMetadataStore).also { repo ->
            repo.onLocalDataChanged = { driveSyncManager.markPlannerDataChanged() }
        }
    }
    val deviceCalendarRepository: DeviceCalendarRepository by lazy { DeviceCalendarRepository(appContext) }
    val notebookSessionStore by lazy { com.noteit.app.ui.editor.NotebookUiSessionStore(appContext) }
    val tabSplitMemoryStore by lazy { com.noteit.app.ui.editor.TabSplitMemoryStore(appContext) }
    val tabsManager: EditorTabsManager by lazy {
        EditorTabsManager(preferencesRepository, noteRepository, notebookSessionStore, documentStore, tabSplitMemoryStore)
    }
    val documentTabsManager by lazy { com.noteit.app.documents.DocumentTabsManager(preferencesRepository, documentStore) }
    val pdfTextService by lazy { com.noteit.app.pdf.PdfTextService(appContext, noteRepository::pdfFile) }
    val pdfPageCache: PdfPageCache by lazy { PdfPageCache() }
    val pageTileCache: PageTileCache by lazy {
        PageTileCache(pdfPageCache, DeviceMemoryBudgets.pageTileCacheBytes(memoryProfile))
    }
    val pageRasterCache: PageRasterCache by lazy {
        PageRasterCache(appContext.cacheDir, DeviceMemoryBudgets.pageRasterCacheBytes(memoryProfile))
    }
    val sharedEditorResources: SharedEditorResources by lazy {
        SharedEditorResources(
            maxContentBytes = DeviceMemoryBudgets.sharedPageContentBudgetBytes(memoryProfile)
        ) { notebookId, pageId, content, revision ->
            noteRepository.savePageContentDetached(
                notebookId = notebookId,
                pageId = pageId,
                content = content,
                revision = revision,
                onStored = { stored ->
                    sharedEditorResources.markSaved(
                        pageId = pageId,
                        storedJson = stored,
                        savedContent = content,
                        savedRevision = revision,
                        fingerprint = SharedEditorResources.computeContentFingerprint(stored)
                    )
                },
                onComplete = {
                    sharedEditorResources.endSave(pageId, revision)
                }
            )
        }
    }
    val sharedPageContentCache: WeightedPageContentCache
        get() = sharedEditorResources.contentCache

    fun getSharedPageContent(pageId: String, rawContentJson: String): PageContent? =
        sharedEditorResources.getCleanIfStampMatches(pageId, rawContentJson)

    fun putSharedPageContent(pageId: String, rawContentJson: String, content: PageContent) {
        sharedEditorResources.putClean(pageId, rawContentJson, content)
    }

    fun removeSharedPageContent(pageId: String) {
        sharedEditorResources.removePage(pageId)
    }
    val pdfImportManager: PdfImportManager by lazy {
        PdfImportManager(appContext, database, noteRepository, pdfPageCache, preferencesRepository)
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
            pdfPageCache = pdfPageCache,
            documentStore = documentStore,
            syncMeta = syncMetadataStore,
            documentFolderStore = documentFolderStore
        )
    }
}
