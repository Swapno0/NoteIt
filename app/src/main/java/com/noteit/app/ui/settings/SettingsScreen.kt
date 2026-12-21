package com.noteit.app.ui.settings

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.noteit.app.model.PalmRejectionMode
import com.noteit.app.model.PaperColorPalette
import com.noteit.app.model.PaperTemplate
import com.noteit.app.model.ThemeMode
import com.noteit.app.model.ToolbarDockPosition
import com.noteit.app.ui.components.formatRelativeTime
import com.noteit.app.ui.components.parseHexColor
import com.noteit.app.ui.theme.DriveBlue
import com.noteit.app.ui.theme.SuccessGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val prefs by viewModel.preferences.collectAsState()
    val syncState by viewModel.syncState.collectAsState()
    val message by viewModel.message.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSetupGuide by remember { mutableStateOf(false) }

    val signInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleSignInResult(result.data)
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
                            "Visible folder: My Drive / NoteIt",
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
                    IconButton(onClick = { showSetupGuide = true }) {
                        Icon(Icons.Default.Info, contentDescription = "OAuth Setup Guide")
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                SwitchSettingRow(
                    title = "Auto-sync in background",
                    subtitle = "Syncs every 30 minutes when connected to Wi-Fi/network",
                    checked = prefs.autoSyncEnabled,
                    onCheckedChange = viewModel::setAutoSync
                )
                SwitchSettingRow(
                    title = "Upload PDF backups",
                    subtitle = "Saves a readable .pdf copy next to each .noteit.json file",
                    checked = prefs.exportPdfOnSync,
                    onCheckedChange = viewModel::setExportPdfOnSync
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
                    title = "Two-finger tap to Undo",
                    subtitle = "Quickly revert the last stroke or edit",
                    checked = prefs.twoFingerUndoEnabled,
                    onCheckedChange = viewModel::setTwoFingerUndo
                )
                SwitchSettingRow(
                    title = "Three-finger tap to Redo",
                    subtitle = "Restore an undone action",
                    checked = prefs.threeFingerRedoEnabled,
                    onCheckedChange = viewModel::setThreeFingerRedo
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
                                .clip(RoundedCornerShape(8.dp))
                                .background(parseHexColor(hex))
                                .border(
                                    if (selected) 2.5.dp else 1.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable { viewModel.setDefaultPaperColor(hex) }
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text("App Theme", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.themeMode == mode,
                            onClick = { viewModel.setThemeMode(mode) },
                            label = { Text(mode.displayName) }
                        )
                    }
                }
            }
        }
    }

    if (showSetupGuide) {
        AlertDialog(
            onDismissRequest = { showSetupGuide = false },
            title = { Text("Google Drive Setup") },
            text = {
                Text(
                    "To connect your personal Google Drive account:\n\n" +
                        "1. Open Google Cloud Console and create a project.\n" +
                        "2. Enable the Google Drive API.\n" +
                        "3. Configure the OAuth consent screen with scope:\n   .../auth/drive.file\n" +
                        "4. Create an Android OAuth 2.0 Client ID using:\n   Package: com.noteit.app\n   SHA-1: from your debug/release keystore\n\n" +
                        "Full commands are in GOOGLE_DRIVE_SETUP.md in the project root."
                )
            },
            confirmButton = {
                TextButton(onClick = { showSetupGuide = false }) { Text("Got it") }
            }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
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
