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

data class PendingAccountSwitch(
    val previousOwner: String,
    val newEmail: String
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    private val prefsRepo = container.preferencesRepository
    private val authManager = container.driveAuthManager
    private val syncManager = container.driveSyncManager
    private val updateManager = container.appUpdateManager

    val preferences: StateFlow<UserPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    val syncState: StateFlow<SyncUiState> = syncManager.uiState
    val updateState: StateFlow<UpdateCheckState> = updateManager.state

    private val _pendingAccountSwitch = MutableStateFlow<PendingAccountSwitch?>(null)
    val pendingAccountSwitch: StateFlow<PendingAccountSwitch?> = _pendingAccountSwitch.asStateFlow()

    fun checkForUpdates() {
        viewModelScope.launch { updateManager.checkForUpdates(silentIfNoRelease = false) }
    }

    fun downloadUpdate(release: AvailableRelease) {
        viewModelScope.launch { updateManager.downloadUpdate(release) }
    }

    fun canInstallPackages(): Boolean = updateManager.canInstallPackages()
    fun consumeAutoInstallPrompt(apkFile: File): Boolean = updateManager.consumeAutoInstallPrompt(apkFile)
    fun createInstallIntent(apkFile: File): Intent = updateManager.createInstallApkIntent(apkFile)
    fun createUnknownSourcesIntent(): Intent = updateManager.createUnknownSourcesSettingsIntent()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun getSignInIntent(): Intent = authManager.getSignInIntent()

    fun handleSignInResult(data: Intent?) {
        when (val result = authManager.handleSignInResult(data)) {
            is AuthResult.Success -> {
                viewModelScope.launch {
                    val existingOwner = prefsRepo.current().syncOwnerEmail
                    if (existingOwner != null && !existingOwner.equals(result.email, ignoreCase = true)) {
                        _pendingAccountSwitch.value = PendingAccountSwitch(
                            previousOwner = existingOwner,
                            newEmail = result.email
                        )
                        return@launch
                    }
                    prefsRepo.bindSyncAccount(result.email)
                    prefsRepo.setGoogleAccountEmail(result.email)
                    val prefs = prefsRepo.current()
                    if (prefs.autoSyncEnabled) {
                        syncManager.schedulePeriodicSync(true)
                    }
                    _message.value = "Connected as ${result.email}"
                    syncManager.startManualSync()
                }
            }
            is AuthResult.Error -> {
                _message.value = result.message
            }
        }
    }

    fun confirmAccountSwitch() {
        val pending = _pendingAccountSwitch.value ?: return
        _pendingAccountSwitch.value = null
        viewModelScope.launch {
            syncManager.disconnect(clearAllForAccountSwitch = true)
            prefsRepo.clearSyncSessionPrefs()
            prefsRepo.resetSyncOwner(pending.newEmail)
            prefsRepo.setGoogleAccountEmail(pending.newEmail)
            if (prefsRepo.current().autoSyncEnabled) {
                syncManager.schedulePeriodicSync(true)
            }
            _message.value = "Switched Drive account to ${pending.newEmail}"
            syncManager.startManualSync()
        }
    }

    fun cancelAccountSwitch() {
        val pending = _pendingAccountSwitch.value ?: return
        _pendingAccountSwitch.value = null
        viewModelScope.launch {
            authManager.signOut()
            _message.value = "Kept existing library owner (${pending.previousOwner})"
        }
    }

    fun signOut() {
        viewModelScope.launch {
            syncManager.disconnect(clearAllForAccountSwitch = false)
            authManager.signOut()
            prefsRepo.clearSyncSessionPrefs()
            _message.value = "Disconnected Google Drive"
        }
    }

    fun syncNow() {
        syncManager.startManualSync()
    }

    fun setAutoSync(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setAutoSyncEnabled(enabled)
            val email = prefsRepo.current().googleAccountEmail
            syncManager.schedulePeriodicSync(enabled && !email.isNullOrBlank())
        }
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

    fun setDocumentAutoCorrect(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setDocumentAutoCorrectEnabled(enabled) }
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
