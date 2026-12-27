package com.noteit.app.ui.settings

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noteit.app.AppContainer
import com.noteit.app.data.preferences.UserPreferences
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ThemeMode
import com.noteit.app.model.ToolbarConfig
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.sync.AuthResult
import com.noteit.app.sync.SyncUiState
import com.noteit.app.update.AvailableRelease
import com.noteit.app.update.UpdateCheckState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val prefsRepo = container.preferencesRepository
    private val authManager = container.driveAuthManager
    private val syncManager = container.driveSyncManager
    private val updateManager = container.appUpdateManager

    val preferences: StateFlow<UserPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    val syncState: StateFlow<SyncUiState> = syncManager.uiState
    val updateState: StateFlow<UpdateCheckState> = updateManager.state

    fun checkForUpdates() {
        viewModelScope.launch { updateManager.checkForUpdates(silentIfNoRelease = false) }
    }

    fun downloadUpdate(release: AvailableRelease) {
        viewModelScope.launch { updateManager.downloadUpdate(release) }
    }

    fun canInstallPackages(): Boolean = updateManager.canInstallPackages()
    fun createInstallIntent(apkFile: File): Intent = updateManager.createInstallApkIntent(apkFile)
    fun createUnknownSourcesIntent(): Intent = updateManager.createUnknownSourcesSettingsIntent()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun getSignInIntent(): Intent = authManager.getSignInIntent()

    fun handleSignInResult(data: Intent?) {
        when (val result = authManager.handleSignInResult(data)) {
            is AuthResult.Success -> {
                viewModelScope.launch {
                    prefsRepo.setGoogleAccountEmail(result.email)
                    val prefs = prefsRepo.current()
                    if (prefs.autoSyncEnabled) {
                        syncManager.schedulePeriodicSync(true)
                    }
                    _message.value = "Connected as ${result.email}"
                    syncManager.startManualSync(allowPdfWhileEditing = true)
                }
            }
            is AuthResult.Error -> {
                _message.value = result.message
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            syncManager.disconnect()
            authManager.signOut()
            prefsRepo.setGoogleAccountEmail(null)
            _message.value = "Disconnected Google Drive"
        }
    }

    fun syncNow() {
        syncManager.startManualSync(allowPdfWhileEditing = true)
    }

    fun setAutoSync(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setAutoSyncEnabled(enabled)
            val email = prefsRepo.current().googleAccountEmail
            syncManager.schedulePeriodicSync(enabled && !email.isNullOrBlank())
        }
    }

    fun setExportPdfOnSync(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setExportPdfOnSync(enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefsRepo.setThemeMode(mode) }
    }

    fun setPalmRejectionMode(mode: PalmRejectionMode) {
        viewModelScope.launch { prefsRepo.setPalmRejectionMode(mode) }
    }

    fun setMotionPrediction(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setMotionPrediction(enabled) }
    }

    fun setAutoShapeSnap(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setAutoShapeSnap(enabled) }
    }

    fun setShowTileGridOverlay(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setShowTileGridOverlay(enabled) }
    }

    fun setToolbarDock(dock: ToolbarDockPosition) {
        viewModelScope.launch { prefsRepo.setToolbarDockPosition(dock) }
    }

    fun setToolbarConfig(config: ToolbarConfig) {
        viewModelScope.launch { prefsRepo.setToolbarConfig(config) }
    }

    fun resetToolbarConfig() {
        viewModelScope.launch { prefsRepo.setToolbarConfig(ToolbarConfig()) }
    }

    fun setSecondaryToolbarConfig(config: ToolbarConfig) {
        viewModelScope.launch { prefsRepo.setSecondaryToolbarConfig(config) }
    }

    fun resetSecondaryToolbarConfig() {
        viewModelScope.launch { prefsRepo.setSecondaryToolbarConfig(ToolbarConfig.secondaryDefault()) }
    }

    fun setPageScrollDirection(direction: PageScrollDirection) {
        viewModelScope.launch { prefsRepo.setPageScrollDirection(direction) }
    }

    fun setDefaultTemplate(template: PaperTemplate) {
        viewModelScope.launch { prefsRepo.setDefaultTemplate(template) }
    }

    fun setDefaultPaperColor(hex: String) {
        viewModelScope.launch { prefsRepo.setDefaultPaperColorHex(hex) }
    }

    fun clearMessage() {
        _message.value = null
    }
}
