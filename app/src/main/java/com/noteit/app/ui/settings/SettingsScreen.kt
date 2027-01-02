package com.noteit.app.ui.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noteit.app.BuildConfig
import com.noteit.app.model.PageScrollDirection
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ThemeMode
import com.noteit.app.ui.theme.NoteItTheme
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.ui.editor.ToolbarCustomizationDialog
import com.noteit.app.ui.components.formatRelativeTime
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.DriveBlue
import com.noteit.app.ui.theme.SuccessGreen
import com.noteit.app.update.AppUpdateManager
import com.noteit.app.update.UpdateCheckState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.preferences.collectAsState()
    val syncState by viewModel.syncState.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val pendingAccountSwitch by viewModel.pendingAccountSwitch.collectAsState()
    val message by viewModel.message.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showCustomizeToolbar by remember { mutableStateOf(false) }
    var showCustomizeSecondaryToolbar by remember { mutableStateOf(false) }

    LaunchedEffect(updateState) {
        val ready = updateState as? UpdateCheckState.ReadyToInstall ?: return@LaunchedEffect
        if (!ready.autoPromptConsumed && viewModel.canInstallPackages()) {
            if (viewModel.consumeAutoInstallPrompt(ready.apkFile)) {
                runCatching { context.startActivity(viewModel.createInstallIntent(ready.apkFile)) }
            }
        }
    }

    val signInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleSignInResult(result.data)
    }

    val recoveryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.syncNow()
        }
    }

    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Google Drive Sync Section
            SettingsSectionCard(title = "Google Drive Sync") {
                val connected = !prefs.googleAccountEmail.isNullOrBlank()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = when {
                            syncState.isSyncing -> Icons.Default.CloudSync
                            connected -> Icons.Default.CloudDone
                            else -> Icons.Default.CloudOff
                        },
                        contentDescription = null,
                        tint = when {
                            syncState.isSyncing -> DriveBlue
                            connected -> SuccessGreen
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (connected) prefs.googleAccountEmail!! else "Not connected",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Editable notes and documents sync to private Drive app data.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (syncState.isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    "Status: ${syncState.lastError ?: syncState.progressMessage.ifBlank { prefs.lastSyncMessage }} • Last sync: ${formatRelativeTime(prefs.lastSyncTimestampMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (syncState.lastError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (connected) {
                        Button(enabled = !syncState.isSyncing, onClick = viewModel::syncNow) {
                            Text(if (syncState.isSyncing) "Syncing…" else "Sync Now")
                        }
                        OutlinedButton(onClick = viewModel::signOut) {
                            Text("Sign Out")
                        }
                    } else {
                        Button(onClick = { signInLauncher.launch(viewModel.getSignInIntent()) }) {
                            Text("Connect Google Drive")
                        }
                    }
                }
                syncState.recoveryIntent?.let { intent ->
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { recoveryLauncher.launch(intent) }) {
                        Text("Grant Drive Permission")
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                SwitchSettingRow(
                    title = "Auto-sync in background",
                    subtitle = "Syncs automatically after you leave a note or app (never while writing)",
                    checked = prefs.autoSyncEnabled,
                    onCheckedChange = viewModel::setAutoSync
                )
            }

            // Writing & Stylus Section
            SettingsSectionCard(title = "Writing & Stylus") {
                Text("Palm Rejection", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    PalmRejectionMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.palmRejectionMode == mode,
                            onClick = { viewModel.setPalmRejectionMode(mode) },
                            label = { Text(mode.displayName) }
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text("Page Scroll Direction", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageScrollDirection.entries.forEach { dir ->
                        FilterChip(
                            selected = prefs.pageScrollDirection == dir,
                            onClick = { viewModel.setPageScrollDirection(dir) },
                            label = { Text(dir.displayName) }
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text("Default Toolbar Dock", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    ToolbarDockPosition.entries.forEach { dock ->
                        FilterChip(
                            selected = prefs.toolbarDockPosition == dock,
                            onClick = { viewModel.setToolbarDock(dock) },
                            label = { Text(dock.displayName) }
                        )
                    }
                }

                OutlinedButton(
                    onClick = { showCustomizeToolbar = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Customize Editor Toolbar")
                }

                OutlinedButton(
                    onClick = { showCustomizeSecondaryToolbar = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Customize Secondary Toolbar")
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                SwitchSettingRow(
                    title = "Stylus motion prediction",
                    subtitle = "Reduces perceived ink latency during fast writing",
                    checked = prefs.motionPredictionEnabled,
                    onCheckedChange = viewModel::setMotionPrediction
                )
                SwitchSettingRow(
                    title = "Hold to snap shapes",
                    subtitle = "Hold pen steady at the end of a line, circle, rectangle, or triangle",
                    checked = prefs.autoShapeSnapEnabled,
                    onCheckedChange = viewModel::setAutoShapeSnap
                )
                SwitchSettingRow(
                    title = "Autocorrect in documents",
                    subtitle = "Automatically correct spelling while typing in Documents",
                    checked = prefs.documentAutoCorrectEnabled,
                    onCheckedChange = viewModel::setDocumentAutoCorrect
                )
            }

            // Defaults & Appearance
            SettingsSectionCard(title = "Paper Defaults & Theme") {
                Text("Default Paper Template", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    PaperTemplate.entries.forEach { t ->
                        FilterChip(
                            selected = prefs.defaultTemplate == t,
                            onClick = { viewModel.setDefaultTemplate(t) },
                            label = { Text(t.displayName) }
                        )
                    }
                }

                Text("Default Paper Color", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    PaperColorPalette.options.forEach { (hex, _) ->
                        val selected = prefs.defaultPaperColorHex == hex
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(parseHexColor(hex))
                                .border(
                                    if (selected) 2.5.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    MaterialTheme.shapes.small
                                )
                                .clickable { viewModel.setDefaultPaperColor(hex) }
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text("App Theme", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                ThemeMode.entries.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { mode ->
                            val selected = prefs.themeMode == mode
                            NoteItTheme(mode) {
                                Surface(
                                    onClick = { viewModel.setThemeMode(mode) },
                                    modifier = Modifier.weight(1f),
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    border = androidx.compose.foundation.BorderStroke(
                                        if (selected) 2.dp else 1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                    )
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(mode.displayName, style = MaterialTheme.typography.titleSmall)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(Modifier.size(16.dp).background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small))
                                            Spacer(Modifier.width(4.dp))
                                            Box(Modifier.size(16.dp).background(MaterialTheme.colorScheme.secondary, MaterialTheme.shapes.small))
                                            Spacer(Modifier.weight(1f))
                                            if (selected) Icon(Icons.Default.Check, contentDescription = "Selected", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Developer Diagnostics
            SettingsSectionCard(title = "Developer Diagnostics") {
                SwitchSettingRow(
                    title = "Show GPU tile grid overlay",
                    subtitle = "Displays 512×512 page tiles, zoom bucket (1x/2x/4x), and vector vs. tiled mode",
                    checked = prefs.showTileGridOverlay,
                    onCheckedChange = viewModel::setShowTileGridOverlay
                )
            }

            // App Updates (GitHub Releases)
            SettingsSectionCard(title = "App Updates") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "NoteIt v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Source: github.com/Swapno0/NoteIt/releases",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                when (val u = updateState) {
                    UpdateCheckState.Idle -> Unit
                    UpdateCheckState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("Checking GitHub Releases…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is UpdateCheckState.UpToDate -> {
                        Text(
                            text = if (u.latestTag == null) {
                                "No releases published on GitHub yet. You're running v${u.currentVersion}."
                            } else {
                                "You're up to date (latest: ${u.latestTag})."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = SuccessGreen
                        )
                    }
                    is UpdateCheckState.UpdateAvailable -> {
                        val rel = u.release
                        val sizeMb = if (rel.apkSizeBytes > 0L) " • ${"%.1f".format(rel.apkSizeBytes / (1024f * 1024f))} MB" else ""
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "Update available: ${rel.title}$sizeMb",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                if (rel.releaseNotes.isNotBlank()) {
                                    Text(
                                        rel.releaseNotes.take(260),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        enabled = rel.apkDownloadUrl != null,
                                        onClick = { viewModel.downloadUpdate(rel) }
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Download & Install")
                                    }
                                    TextButton(onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rel.htmlUrl)))
                                        }
                                    }) {
                                        Text("View on GitHub")
                                    }
                                }
                            }
                        }
                    }
                    is UpdateCheckState.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Downloading ${u.release.versionTag}… ${u.progressPercent}%",
                                style = MaterialTheme.typography.bodySmall
                            )
                            LinearProgressIndicator(
                                progress = { u.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                    is UpdateCheckState.ReadyToInstall -> {
                        val canInstall = viewModel.canInstallPackages()
                        Text(
                            if (canInstall) "Update ${u.release.versionTag} downloaded and ready to install."
                            else "Allow NoteIt to install unknown apps, then tap Install Update.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!canInstall) {
                                OutlinedButton(onClick = {
                                    runCatching { context.startActivity(viewModel.createUnknownSourcesIntent()) }
                                }) {
                                    Text("Allow Install Permission")
                                }
                            }
                            Button(onClick = {
                                viewModel.consumeAutoInstallPrompt(u.apkFile)
                                val intent = if (viewModel.canInstallPackages()) {
                                    viewModel.createInstallIntent(u.apkFile)
                                } else {
                                    viewModel.createUnknownSourcesIntent()
                                }
                                runCatching { context.startActivity(intent) }
                            }) {
                                Text("Install Update")
                            }
                        }
                    }
                    is UpdateCheckState.Error -> {
                        Text(
                            u.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdateManager.RELEASES_PAGE_URL))
                                )
                            }
                        }) {
                            Text("Open Releases on GitHub")
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    enabled = updateState !is UpdateCheckState.Checking && updateState !is UpdateCheckState.Downloading,
                    onClick = viewModel::checkForUpdates
                ) {
                    Text("Check for Updates")
                }
            }
        }
    }

    pendingAccountSwitch?.let { pending ->
        AlertDialog(
            onDismissRequest = viewModel::cancelAccountSwitch,
            title = { Text("Switch Google Drive account?") },
            text = {
                Text(
                    "This library was previously synced with ${pending.previousOwner}. " +
                        "Switching to ${pending.newEmail} clears previous sync records and treats your local items as fresh for the new account."
                )
            },
            confirmButton = {
                Button(onClick = viewModel::confirmAccountSwitch) {
                    Text("Switch to ${pending.newEmail}")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelAccountSwitch) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showCustomizeToolbar) {
        ToolbarCustomizationDialog(
            allowedItems = com.noteit.app.model.ToolbarConfig.PRIMARY_ALLOWED_ITEMS,
            toolbarConfig = prefs.toolbarConfig,
            toolbarDock = prefs.toolbarDockPosition,
            onUpdateConfig = viewModel::setToolbarConfig,
            onResetConfig = viewModel::resetToolbarConfig,
            onUpdateDock = viewModel::setToolbarDock,
            onDismiss = { showCustomizeToolbar = false }
        )
    }

    if (showCustomizeSecondaryToolbar) {
        ToolbarCustomizationDialog(
            title = "Customize Secondary Toolbar",
            showDockPosition = false,
            allowedItems = com.noteit.app.model.ToolbarConfig.SECONDARY_ALLOWED_ITEMS,
            showQuickColorsOption = false,
            showQuickThicknessesOption = false,
            toolbarConfig = prefs.secondaryToolbarConfig,
            onUpdateConfig = viewModel::setSecondaryToolbarConfig,
            onResetConfig = viewModel::resetSecondaryToolbarConfig,
            onDismiss = { showCustomizeSecondaryToolbar = false }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            content()
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
