package com.noteit.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.noteit.app.documents.DocumentTabsState
import com.noteit.app.model.EditorTabsState
import com.noteit.app.model.InkColorPalette
import com.noteit.app.model.PageContentSerializer
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ThemeMode
import com.noteit.app.ui.theme.ThemeTypefaces
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarDockPosition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "noteit_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class UserPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val palmRejectionMode: PalmRejectionMode = PalmRejectionMode.AUTO_STYLUS_PRIORITY,
    val motionPredictionEnabled: Boolean = true,
    val autoShapeSnapEnabled: Boolean = true,
    val toolbarDockPosition: ToolbarDockPosition = ToolbarDockPosition.FLOATING,
    val toolbarConfig: ToolbarConfig = ToolbarConfig(),
    val secondaryToolbarConfig: ToolbarConfig = ToolbarConfig.secondaryDefault(),
    val savedInkColors: List<Long> = emptyList(),
    val pageScrollDirection: PageScrollDirection = PageScrollDirection.VERTICAL,
    val defaultTemplate: PaperTemplate = PaperTemplate.RULED,
    val defaultPaperColorHex: String = "#FFFFFF",
    val googleAccountEmail: String? = null,
    val syncOwnerEmail: String? = null,
    val driveRootFolderId: String? = null,
    val autoSyncEnabled: Boolean = true,
    val lastSyncTimestampMs: Long = 0L,
    val lastSyncMessage: String = "Not synced yet",
    val penPresetsUpdatedAtMs: Long = 0L,
    val editorTabs: EditorTabsState = EditorTabsState(),
    val documentTabs: DocumentTabsState = DocumentTabsState(),
    val googleCalendarSyncEnabled: Boolean = false,
    val hiddenCalendarLayerIds: Set<String> = emptySet(),
    val calendarEventsLastSyncedAtMs: Long = 0L,
    val syncedBlocksLastSyncedAtMs: Long = 0L,
    val penPresetsLastSyncedAtMs: Long = 0L,
    val legacyDriveMigrationDone: Boolean = false,
    val splitSidesSwapped: Boolean = false,
    val showTileGridOverlay: Boolean = false,
    val secondaryDarkMode: Boolean? = null,
    val pdfDarkMode: Boolean = false,
    val documentAutoCorrectEnabled: Boolean = true
)

class UserPreferencesRepository(private val context: Context) {
    val library = LibraryPreferences(context)

    private object Keys {
        val SYNC_OWNER = stringPreferencesKey("sync_owner")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PALM_REJECTION = stringPreferencesKey("palm_rejection")
        val MOTION_PREDICTION = booleanPreferencesKey("motion_prediction")
        val AUTO_SHAPE_SNAP = booleanPreferencesKey("auto_shape_snap")
        val TOOLBAR_DOCK = stringPreferencesKey("toolbar_dock")
        val TOOLBAR_CONFIG_JSON = stringPreferencesKey("toolbar_config_json")
        val SECONDARY_TOOLBAR_CONFIG_JSON = stringPreferencesKey("secondary_toolbar_config_json")
        val SAVED_INK_COLORS = stringSetPreferencesKey("saved_ink_colors")
        val SPLIT_SIDES_SWAPPED = booleanPreferencesKey("split_sides_swapped")
        val PAGE_SCROLL_DIR = stringPreferencesKey("page_scroll_direction")
        val DEFAULT_TEMPLATE = stringPreferencesKey("default_template")
        val DEFAULT_PAPER_COLOR = stringPreferencesKey("default_paper_color")
        val GOOGLE_EMAIL = stringPreferencesKey("google_email")
        val DRIVE_ROOT_ID = stringPreferencesKey("drive_root_id")
        val AUTO_SYNC = booleanPreferencesKey("auto_sync")
        val LAST_SYNC_TS = longPreferencesKey("last_sync_ts")
        val LAST_SYNC_MSG = stringPreferencesKey("last_sync_msg")
        val PEN_PRESETS_UPDATED_AT = longPreferencesKey("pen_presets_updated_at")
        val EDITOR_TABS_JSON = stringPreferencesKey("editor_tabs_json")
        val DOCUMENT_TABS_JSON = stringPreferencesKey("document_tabs_json")
        val GOOGLE_CALENDAR_SYNC = booleanPreferencesKey("google_calendar_sync_enabled")
        val HIDDEN_CALENDAR_LAYER_IDS = stringSetPreferencesKey("hidden_calendar_layer_ids")
        val CALENDAR_EVENTS_LAST_SYNCED_AT = longPreferencesKey("calendar_events_last_synced_at")
        val SYNCED_BLOCKS_LAST_SYNCED_AT = longPreferencesKey("synced_blocks_last_synced_at")
        val PEN_PRESETS_LAST_SYNCED_AT = longPreferencesKey("pen_presets_last_synced_at")
        val LEGACY_DRIVE_MIGRATION_DONE = booleanPreferencesKey("legacy_drive_migration_done")
        val SHOW_TILE_GRID_OVERLAY = booleanPreferencesKey("show_tile_grid_overlay")
        val SECONDARY_DARK_MODE = booleanPreferencesKey("secondary_dark_mode")
        val PDF_DARK_MODE = booleanPreferencesKey("pdf_dark_mode")
        val DOCUMENT_AUTO_CORRECT = booleanPreferencesKey("document_auto_correct")
    }

    val preferencesFlow: Flow<UserPreferences> = context.dataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { p ->
        val toolbarConfig = p[Keys.TOOLBAR_CONFIG_JSON]?.let { raw ->
            runCatching { PageContentSerializer.json.decodeFromString<ToolbarConfig>(raw) }.getOrNull()
        } ?: ToolbarConfig()
        val secondaryToolbarConfig = p[Keys.SECONDARY_TOOLBAR_CONFIG_JSON]?.let { raw ->
            runCatching { PageContentSerializer.json.decodeFromString<ToolbarConfig>(raw) }.getOrNull()
        } ?: ToolbarConfig.secondaryDefault()
        val editorTabs = p[Keys.EDITOR_TABS_JSON]?.let { raw ->
            runCatching { PageContentSerializer.json.decodeFromString<EditorTabsState>(raw) }.getOrNull()
        } ?: EditorTabsState()
        val documentTabs = p[Keys.DOCUMENT_TABS_JSON]?.let { raw ->
            runCatching { PageContentSerializer.json.decodeFromString<DocumentTabsState>(raw) }.getOrNull()
        } ?: DocumentTabsState()
        val rawThemeMode = p[Keys.THEME_MODE]?.let { if (it == "INKWELL") ThemeMode.OBSIDIAN.name else it }
        UserPreferences(
            themeMode = parseEnum(rawThemeMode, ThemeMode.DARK),
            palmRejectionMode = parseEnum(p[Keys.PALM_REJECTION], PalmRejectionMode.AUTO_STYLUS_PRIORITY),
            motionPredictionEnabled = p[Keys.MOTION_PREDICTION] ?: true,
            autoShapeSnapEnabled = p[Keys.AUTO_SHAPE_SNAP] ?: true,
            toolbarDockPosition = parseEnum(p[Keys.TOOLBAR_DOCK], ToolbarDockPosition.FLOATING),
            toolbarConfig = toolbarConfig,
            secondaryToolbarConfig = secondaryToolbarConfig,
            savedInkColors = p[Keys.SAVED_INK_COLORS].orEmpty().mapNotNull(InkColorPalette::parseHex).sorted(),
            splitSidesSwapped = p[Keys.SPLIT_SIDES_SWAPPED] ?: false,
            pageScrollDirection = parseEnum(p[Keys.PAGE_SCROLL_DIR], PageScrollDirection.VERTICAL),
            defaultTemplate = parseEnum(p[Keys.DEFAULT_TEMPLATE], PaperTemplate.RULED),
            defaultPaperColorHex = p[Keys.DEFAULT_PAPER_COLOR] ?: "#FFFFFF",
            googleAccountEmail = p[Keys.GOOGLE_EMAIL]?.takeIf { it.isNotBlank() },
            syncOwnerEmail = p[Keys.SYNC_OWNER]?.takeIf { it.isNotBlank() },
            driveRootFolderId = p[Keys.DRIVE_ROOT_ID]?.takeIf { it.isNotBlank() },
            autoSyncEnabled = p[Keys.AUTO_SYNC] ?: true,
            lastSyncTimestampMs = p[Keys.LAST_SYNC_TS] ?: 0L,
            lastSyncMessage = p[Keys.LAST_SYNC_MSG] ?: "Not synced yet",
            penPresetsUpdatedAtMs = p[Keys.PEN_PRESETS_UPDATED_AT] ?: 0L,
            editorTabs = editorTabs,
            documentTabs = documentTabs,
            googleCalendarSyncEnabled = p[Keys.GOOGLE_CALENDAR_SYNC] ?: false,
            hiddenCalendarLayerIds = p[Keys.HIDDEN_CALENDAR_LAYER_IDS].orEmpty(),
            calendarEventsLastSyncedAtMs = p[Keys.CALENDAR_EVENTS_LAST_SYNCED_AT] ?: 0L,
            syncedBlocksLastSyncedAtMs = p[Keys.SYNCED_BLOCKS_LAST_SYNCED_AT] ?: 0L,
            penPresetsLastSyncedAtMs = p[Keys.PEN_PRESETS_LAST_SYNCED_AT] ?: 0L,
            legacyDriveMigrationDone = p[Keys.LEGACY_DRIVE_MIGRATION_DONE] ?: false,
            showTileGridOverlay = p[Keys.SHOW_TILE_GRID_OVERLAY] ?: false,
            secondaryDarkMode = p[Keys.SECONDARY_DARK_MODE],
            pdfDarkMode = p[Keys.PDF_DARK_MODE] ?: false,
            documentAutoCorrectEnabled = p[Keys.DOCUMENT_AUTO_CORRECT] ?: true
        )
    }

    suspend fun current(): UserPreferences = preferencesFlow.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        ThemeTypefaces.setThemeMode(mode)
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setPalmRejectionMode(mode: PalmRejectionMode) {
        context.dataStore.edit { it[Keys.PALM_REJECTION] = mode.name }
    }

    suspend fun setMotionPrediction(enabled: Boolean) {
        context.dataStore.edit { it[Keys.MOTION_PREDICTION] = enabled }
    }

    suspend fun setAutoShapeSnap(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_SHAPE_SNAP] = enabled }
    }

    suspend fun setShowTileGridOverlay(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_TILE_GRID_OVERLAY] = enabled }
    }

    suspend fun setSecondaryDarkMode(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SECONDARY_DARK_MODE] = enabled }
    }

    suspend fun setPdfDarkMode(enabled: Boolean) {
        context.dataStore.edit { it[Keys.PDF_DARK_MODE] = enabled }
    }

    suspend fun setDocumentAutoCorrectEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DOCUMENT_AUTO_CORRECT] = enabled }
    }

    suspend fun setToolbarDockPosition(position: ToolbarDockPosition) {
        context.dataStore.edit { it[Keys.TOOLBAR_DOCK] = position.name }
    }

    suspend fun setToolbarConfig(config: ToolbarConfig) {
        val encoded = PageContentSerializer.json.encodeToString(config)
        context.dataStore.edit { it[Keys.TOOLBAR_CONFIG_JSON] = encoded }
    }

    suspend fun setSecondaryToolbarConfig(config: ToolbarConfig) {
        val encoded = PageContentSerializer.json.encodeToString(config)
        context.dataStore.edit { it[Keys.SECONDARY_TOOLBAR_CONFIG_JSON] = encoded }
    }

    suspend fun setInkColorSaved(argb: Long, saved: Boolean) {
        val hex = InkColorPalette.hex(argb)
        context.dataStore.edit { prefs ->
            val colors = prefs[Keys.SAVED_INK_COLORS].orEmpty()
            prefs[Keys.SAVED_INK_COLORS] = if (saved) colors + hex else colors - hex
        }
    }

    suspend fun setPenPresetsUpdatedAt(timestampMs: Long) {
        context.dataStore.edit { prefs ->
            val curUpdated = prefs[Keys.PEN_PRESETS_UPDATED_AT] ?: 0L
            val curSynced = prefs[Keys.PEN_PRESETS_LAST_SYNCED_AT] ?: 0L
            prefs[Keys.PEN_PRESETS_UPDATED_AT] = maxOf(timestampMs, curUpdated + 1L, curSynced + 1L)
        }
    }

    suspend fun advancePenPresetsUpdatedAt(minTimestampMs: Long) {
        context.dataStore.edit { prefs ->
            val curUpdated = prefs[Keys.PEN_PRESETS_UPDATED_AT] ?: 0L
            if (minTimestampMs > curUpdated) {
                prefs[Keys.PEN_PRESETS_UPDATED_AT] = minTimestampMs
            }
        }
    }

    suspend fun setEditorTabs(state: EditorTabsState) {
        val encoded = PageContentSerializer.json.encodeToString(state)
        context.dataStore.edit { it[Keys.EDITOR_TABS_JSON] = encoded }
    }

    suspend fun setDocumentTabs(state: DocumentTabsState) {
        val encoded = PageContentSerializer.json.encodeToString(state)
        context.dataStore.edit { it[Keys.DOCUMENT_TABS_JSON] = encoded }
    }

    suspend fun swapSplitSides() {
        context.dataStore.edit { prefs ->
            prefs[Keys.SPLIT_SIDES_SWAPPED] = !(prefs[Keys.SPLIT_SIDES_SWAPPED] ?: false)
        }
    }

    suspend fun setPageScrollDirection(direction: PageScrollDirection) {
        context.dataStore.edit { it[Keys.PAGE_SCROLL_DIR] = direction.name }
    }

    suspend fun setDefaultTemplate(template: PaperTemplate) {
        context.dataStore.edit { it[Keys.DEFAULT_TEMPLATE] = template.name }
    }

    suspend fun setDefaultPaperColorHex(hex: String) {
        context.dataStore.edit { it[Keys.DEFAULT_PAPER_COLOR] = hex }
    }

    // The local library and its pending deletion records belong to a single account.
    suspend fun bindSyncAccount(email: String): Boolean {
        val prefs = context.dataStore.edit {
            if (it[Keys.SYNC_OWNER] == null) it[Keys.SYNC_OWNER] = it[Keys.GOOGLE_EMAIL] ?: email
        }
        return prefs[Keys.SYNC_OWNER].equals(email, ignoreCase = true)
    }

    suspend fun setGoogleAccountEmail(email: String?) {
        context.dataStore.edit {
            if (it[Keys.SYNC_OWNER] == null) {
                (it[Keys.GOOGLE_EMAIL] ?: email)?.let { owner -> it[Keys.SYNC_OWNER] = owner }
            }
            if (email.isNullOrBlank()) {
                it.remove(Keys.GOOGLE_EMAIL)
                it.remove(Keys.DRIVE_ROOT_ID)
            } else {
                it[Keys.GOOGLE_EMAIL] = email
            }
        }
    }

    suspend fun clearSyncSessionPrefs() {
        context.dataStore.edit {
            it.remove(Keys.GOOGLE_EMAIL)
            it.remove(Keys.DRIVE_ROOT_ID)
            it.remove(Keys.LEGACY_DRIVE_MIGRATION_DONE)
            it.remove(Keys.CALENDAR_EVENTS_LAST_SYNCED_AT)
            it.remove(Keys.SYNCED_BLOCKS_LAST_SYNCED_AT)
            it.remove(Keys.PEN_PRESETS_LAST_SYNCED_AT)
            it.remove(Keys.LAST_SYNC_TS)
            it[Keys.LAST_SYNC_MSG] = "Not synced yet"
        }
    }

    suspend fun resetSyncOwner(newEmail: String?) {
        context.dataStore.edit {
            if (newEmail.isNullOrBlank()) it.remove(Keys.SYNC_OWNER)
            else it[Keys.SYNC_OWNER] = newEmail
        }
    }

    suspend fun setDriveRootFolderId(folderId: String?) {
        context.dataStore.edit {
            if (folderId.isNullOrBlank()) it.remove(Keys.DRIVE_ROOT_ID) else it[Keys.DRIVE_ROOT_ID] = folderId
        }
    }

    suspend fun setAutoSyncEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_SYNC] = enabled }
    }

    suspend fun setLastSync(timestampMs: Long, message: String) {
        context.dataStore.edit {
            it[Keys.LAST_SYNC_TS] = timestampMs
            it[Keys.LAST_SYNC_MSG] = message
        }
    }

    suspend fun setGoogleCalendarSyncEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.GOOGLE_CALENDAR_SYNC] = enabled }
    }

    suspend fun toggleCalendarLayerHidden(layerId: String) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_CALENDAR_LAYER_IDS].orEmpty()
            prefs[Keys.HIDDEN_CALENDAR_LAYER_IDS] = if (layerId in current) current - layerId else current + layerId
        }
    }

    suspend fun setCalendarLayersVisibility(layerIds: Collection<String>, visible: Boolean) {
        if (layerIds.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_CALENDAR_LAYER_IDS].orEmpty()
            prefs[Keys.HIDDEN_CALENDAR_LAYER_IDS] = if (visible) current - layerIds.toSet() else current + layerIds
        }
    }

    suspend fun setCalendarEventsLastSyncedAt(timestampMs: Long) {
        context.dataStore.edit { it[Keys.CALENDAR_EVENTS_LAST_SYNCED_AT] = timestampMs }
    }

    suspend fun setSyncedBlocksLastSyncedAt(timestampMs: Long) {
        context.dataStore.edit { it[Keys.SYNCED_BLOCKS_LAST_SYNCED_AT] = timestampMs }
    }

    suspend fun setPenPresetsLastSyncedAt(timestampMs: Long) {
        context.dataStore.edit { it[Keys.PEN_PRESETS_LAST_SYNCED_AT] = timestampMs }
    }

    suspend fun setLegacyDriveMigrationDone(done: Boolean) {
        context.dataStore.edit { it[Keys.LEGACY_DRIVE_MIGRATION_DONE] = done }
    }

    private inline fun <reified T : Enum<T>> parseEnum(value: String?, fallback: T): T {
        if (value == null) return fallback
        return runCatching { enumValueOf<T>(value) }.getOrDefault(fallback)
    }
}
