package com.voicepad.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.voicepad.app.RecordingController
import com.voicepad.app.transcription.CapabilityDetector
import com.voicepad.app.transcription.CapabilityTier
import com.voicepad.app.transcription.EngineChoice

/**
 * The first-run walkthrough, one step at a time: permissions, the speech model
 * (and any others to have offline), then translation and downloads. Nothing
 * records and no model downloads until it's finished or skipped
 * ([RecordingController.appBecameActive] and `loadEngine` wait for it).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupSheet(
    controller: RecordingController,
    state: RecordingController.UiState,
    onDismiss: () -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var extra by remember { mutableStateOf(emptySet<EngineChoice>()) }
    val running = state.preload is RecordingController.PreloadStatus.Running

    ModalBottomSheet(
        onDismissRequest = { if (!running) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(
                "Step ${step + 1} of 3",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            LinearProgressIndicator(
                progress = { (step + 1) / 3f },
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            )
            when (step) {
                0 -> PermissionsStep(onAllGranted = { step = 1 })
                1 -> ModelStep(controller, state, extra, onExtra = { extra = it })
                else -> FinishStep(controller, state)
            }

            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (step == 0) {
                    TextButton(onClick = onDismiss) { Text("Skip setup") }
                } else {
                    TextButton(onClick = { step-- }, enabled = !running) { Text("Back") }
                }
                Spacer(Modifier.weight(1f))
                if (step < 2) {
                    Button(onClick = { step++ }) { Text("Next") }
                } else {
                    val toFetch = (extra + state.engineChoice).filterNot { it in state.installedEngines }
                    Button(onClick = { controller.preloadModels(extra + state.engineChoice) }, enabled = !running) {
                        Text(if (toFetch.isEmpty()) "Start" else "Download and start · ${sizeLabel(toFetch.flatMap { it.components }.distinct().sumOf { it.sizeMb })}")
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun PermissionsStep(onAllGranted: () -> Unit) {
    val context = LocalContext.current
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val needsNotifications = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var refresh by remember { mutableIntStateOf(0) }
    val mic = remember(refresh) { granted(Manifest.permission.RECORD_AUDIO) }
    val notifications = remember(refresh) { !needsNotifications || granted(Manifest.permission.POST_NOTIFICATIONS) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    // Both granted (now or earlier): move on by itself.
    LaunchedEffect(mic, notifications) { if (mic && notifications && refresh > 0) onAllGranted() }

    Text("Welcome to VoicePad", style = MaterialTheme.typography.titleMedium)
    Text(
        "Speak, and it writes it down, on the phone. Nothing is recorded until you finish these three steps.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
    )
    PermissionRow(Icons.Default.Mic, "Microphone", "To hear you. Recordings stay on this phone.", mic)
    if (needsNotifications) {
        PermissionRow(
            Icons.Default.Notifications, "Notifications",
            "Shows that the mic is on, with Stop and Split, while you record from another app.", notifications,
        )
    }
    if (!mic || !notifications) {
        OutlinedButton(
            onClick = {
                launcher.launch(
                    buildList {
                        if (!mic) add(Manifest.permission.RECORD_AUDIO)
                        if (!notifications) add(Manifest.permission.POST_NOTIFICATIONS)
                    }.toTypedArray(),
                )
            },
            modifier = Modifier.padding(top = 8.dp),
        ) { Text("Allow") }
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, title: String, why: String, granted: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (granted) Icon(Icons.Default.CheckCircle, "Allowed", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun ModelStep(
    controller: RecordingController,
    state: RecordingController.UiState,
    extra: Set<EngineChoice>,
    onExtra: (Set<EngineChoice>) -> Unit,
) {
    val lite = state.capabilityTier == CapabilityTier.LITE
    Text("Which languages do you speak?", style = MaterialTheme.typography.titleMedium)
    Text(
        "Pick the model VoicePad listens with. It runs on the phone and downloads once." +
            if (lite) " This phone does best with the lighter models." else "",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
    )
    ModelFeature.entries.forEach { feature ->
        val choice = feature.engine
        val heavy = lite && CapabilityDetector.tooHeavyForLite(choice)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = choice == state.engineChoice, role = Role.RadioButton) { controller.setEngineChoice(choice) }
                .padding(vertical = 6.dp),
        ) {
            RadioButton(selected = choice == state.engineChoice, onClick = null)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(feature.title)
                Text(
                    "${feature.modelLine} · ${choice.approximateSize}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (heavy) {
                    Text("Heavy for this phone", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    HorizontalDivider()
    Text("Also have offline", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 10.dp))
    Text(
        "Optional: download more models now, so you can switch to them without a connection.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    EngineChoice.entries.filter { it != state.engineChoice && it.kind != EngineChoice.Kind.AUTO }.forEach { choice ->
        val installed = choice in state.installedEngines
        val checked = choice in extra || installed
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = checked, enabled = !installed, role = Role.Checkbox) {
                    onExtra(if (choice in extra) extra - choice else extra + choice)
                }
                .padding(vertical = 4.dp),
        ) {
            Checkbox(checked = checked, onCheckedChange = null, enabled = !installed)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(choice.displayName)
                Text(
                    if (installed) "Already on this phone" else "${choice.languages} · ${choice.approximateSize}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FinishStep(controller: RecordingController, state: RecordingController.UiState) {
    Text("Translation and downloads", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Translate notes into English")
            Text(
                "Notes in other languages get an English translation beside them. Each language's translation " +
                    "pack (about 30 MB) downloads the first time it's needed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = state.autoTranslate, onCheckedChange = controller::setAutoTranslate)
    }
    CellularDownloadsChoice(state, controller)
    Spacer(Modifier.height(8.dp))
    ModelFolderSection()
    when (val preload = state.preload) {
        is RecordingController.PreloadStatus.Running -> {
            Spacer(Modifier.height(12.dp))
            Text("Downloading ${preload.label}…", color = MaterialTheme.colorScheme.primary)
            LinearProgressIndicator(progress = { preload.progress.toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        RecordingController.PreloadStatus.Idle -> {}
    }
}

@Composable
private fun CellularDownloadsChoice(state: RecordingController.UiState, controller: RecordingController) {
    Text("On mobile data", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
    com.voicepad.app.transcription.CellularDownloads.entries.forEach { option ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .selectable(selected = state.cellularDownloads == option, role = Role.RadioButton) {
                    controller.setCellularDownloads(option)
                }
                .padding(vertical = 2.dp),
        ) {
            RadioButton(selected = state.cellularDownloads == option, onClick = null)
            Spacer(Modifier.width(8.dp))
            Text(option.label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun sizeLabel(mb: Int): String = if (mb >= 1000) {
    val tenths = mb / 100
    "${tenths / 10}.${tenths % 10} GB"
} else {
    "$mb MB"
}
