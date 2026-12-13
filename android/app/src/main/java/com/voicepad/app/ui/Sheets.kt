package com.voicepad.app.ui

import com.voicepad.app.transcription.CapabilityDetector
import com.voicepad.app.transcription.CapabilityTier
import android.content.Context
import android.os.Build
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicNone
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.voicepad.app.DebugLog
import com.voicepad.app.shizuku.ShizukuStatus
import com.voicepad.app.CaptureTuning
import com.voicepad.app.WidgetMode
import com.voicepad.app.RecordingController
import com.voicepad.app.transcription.SpokenLanguageEffect
import com.voicepad.app.RecordingController.EngineStatus
import com.voicepad.app.RecordingController.LlmStatus
import com.voicepad.app.transcription.SpokenLanguage
import com.voicepad.app.data.NoteCleanup
import com.voicepad.app.data.Note
import com.voicepad.app.data.Revision
import com.voicepad.app.llm.Guidance
import com.voicepad.app.llm.LlmChoice
import com.voicepad.app.transcription.EngineChoice
import com.voicepad.app.transcription.FinalPass
import com.voicepad.app.transcription.FinalPassCheck
import com.voicepad.app.transcription.FinalPassMode
import com.voicepad.app.transcription.Qwen3AsrEngine
import com.voicepad.app.transcription.Qwen3NpuEngine
import java.util.Date
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu

/**
 * The full-screen editor for one note's text. When the note also has an on-device
 * rewrite that differs from the transcript, a read-only three-way diff preview is
 * shown above the field so the user can compare the two versions and pick which
 * one to start editing from; saving stays unchanged either way.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditNoteDialog(
    initialText: String,
    transformedText: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    title: String = "Edit",
) {
    var value by remember { mutableStateOf(TextFieldValue(initialText, TextRange(initialText.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The rewrite only matters when it is present, non-empty and different from the transcript.
    val transformed = transformedText?.takeIf { it.isNotBlank() && it != initialText }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(title) },
                        navigationIcon = { TextButton(onClick = onDismiss) { Text("Cancel") } },
                        actions = {
                            TextButton(
                                onClick = { onSave(value.text) },
                                enabled = value.text.trim() != initialText,
                            ) { Text("Save") }
                        },
                    )
                },
            ) { padding ->
                Column(Modifier.padding(padding).padding(16.dp).imePadding()) {
                    if (transformed != null) {
                        EditDiffPreview(
                            initialText = initialText,
                            transformedText = transformed,
                            onStartFrom = { text -> value = TextFieldValue(text, TextRange(text.length)) },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        modifier = Modifier.fillMaxWidth().weight(1f).focusRequester(focus),
                    )
                    Text(
                        "Saving keeps the previous version in history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/**
 * A read-only comparison of the transcript ([initialText]) and the model's
 * rewrite ([transformedText]): three ways to view the difference, and a choice
 * of which version to start editing from (which calls [onStartFrom]).
 */
@Composable
private fun EditDiffPreview(
    initialText: String,
    transformedText: String,
    onStartFrom: (String) -> Unit,
) {
    var view by remember { mutableStateOf("Unified") }
    var startFrom by remember { mutableStateOf("Transcript") }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Unified", "New", "Old").forEach { option ->
            FilterChip(
                selected = view == option,
                onClick = { view = option },
                label = { Text(option) },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
            when (view) {
                "New" -> Text(transformedText)
                "Old" -> Text(initialText)
                else -> DiffText(initialText, transformedText, MaterialTheme.colorScheme.onSurface)
            }
        }
    }
    Text(
        "Start editing from:",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
        FilterChip(
            selected = startFrom == "Transcript",
            onClick = {
                startFrom = "Transcript"
                onStartFrom(initialText)
            },
            label = { Text("Transcript") },
        )
        FilterChip(
            selected = startFrom == "Transformed",
            onClick = {
                startFrom = "Transformed"
                onStartFrom(transformedText)
            },
            label = { Text("Transformed") },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistorySheet(
    note: Note,
    onCopy: (String) -> Unit,
    onRestore: (Revision) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val dateFormat = remember { DateFormat.getMediumDateFormat(context) }
    val timeFormat = remember { DateFormat.getTimeFormat(context) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(
            "Revision history",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        if (note.revisions.isEmpty()) {
            Text("No revisions yet.", modifier = Modifier.padding(20.dp))
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            val newestFirst = note.revisions.withIndex().reversed()
            itemsIndexed(newestFirst, key = { _, r -> r.value.id }) { _, (index, revision) ->
                val isCurrent = index == note.revisions.lastIndex
                Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("v${index + 1} · ${revision.source.label}", fontWeight = FontWeight.SemiBold)
                        if (isCurrent) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Current",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    val date = Date(revision.timestamp)
                    Text(
                        "${dateFormat.format(date)} ${timeFormat.format(date)}" + (revision.engine?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer {
                        Text(revision.text.ifEmpty { "(empty)" }, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = { onCopy(revision.text) },
                            label = { Text("Copy") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, null, Modifier.size(AssistChipDefaults.IconSize)) },
                        )
                        if (!isCurrent) {
                            AssistChip(
                                onClick = { onRestore(revision) },
                                label = { Text("Restore") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, null, Modifier.size(AssistChipDefaults.IconSize)) },
                            )
                        }
                    }
                }
                HorizontalDivider()
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * Final pass (as on the Mac): a second, more accurate model re-transcribes each
 * finished note before it's copied or typed.
 */
@Composable
private fun FinalPassSection(finalPass: FinalPass) {
    val state by finalPass.state.collectAsStateWithLifecycle()
    SettingTitle(
        "Final pass",
        info = "When a note finishes, ${Qwen3AsrEngine.DISPLAY_NAME} transcribes the whole recording again — more " +
            "accurate, and it understands Mandarin and English mixed in one sentence — and that text is " +
            "copied and typed instead of the live words. The live text stays in the note's history, and is " +
            "used if the final pass takes over ${FinalPass.TIMEOUT_MS / 1000} seconds or looks wrong. Notes " +
            "over ${finalPass.maxSeconds.toInt()} seconds keep their live text. Never runs in Battery " +
            "Saver. The model is a one-time ${if (state.useNpu == true) Qwen3NpuEngine.APPROXIMATE_SIZE else Qwen3AsrEngine.APPROXIMATE_SIZE} and needs about 1 GB of memory " +
            "while turned on.",
    )
    SettingSummary("A more accurate model re-transcribes each note when it finishes.")
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FinalPassMode.entries.forEach { mode ->
            FilterChip(
                selected = state.mode == mode,
                onClick = { finalPass.setMode(mode) },
                label = { Text(mode.label) },
            )
        }
    }
    if (state.mode != FinalPassMode.OFF) {
        state.useNpu?.let { useNpu ->
            SwitchSetting(
                "Run on the NPU",
                checked = useNpu,
                onCheckedChange = finalPass::setUseNpu,
                summary = "Faster, and covers notes up to ${Qwen3NpuEngine.MAX_SECONDS.toInt()} seconds instead of " +
                    "${FinalPassCheck.MAX_SECONDS.toInt()}. Uses its own copy of the model (${Qwen3NpuEngine.APPROXIMATE_SIZE}).",
            )
        }
        when (val status = state.status) {
            FinalPass.Status.Idle -> Unit
            is FinalPass.Status.Loading -> Column {
                Text(if (status.downloading) "Downloading ${Qwen3AsrEngine.DISPLAY_NAME}…" else "Loading ${Qwen3AsrEngine.DISPLAY_NAME}…")
                Spacer(Modifier.height(6.dp))
                if (status.downloading) {
                    LinearProgressIndicator(progress = { status.progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            FinalPass.Status.Ready -> {
                val paused = finalPass.pausedReason()
                Text(
                    paused ?: if (state.polishing.isNotEmpty()) "Polishing…" else "Ready",
                    color = if (paused == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.lastResult?.let {
                    Text("Last note: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            is FinalPass.Status.Failed -> Column {
                Text("Failed to load ${Qwen3AsrEngine.DISPLAY_NAME}", color = MaterialTheme.colorScheme.error)
                Text(status.message, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
                Button(onClick = finalPass::retry) { Text("Retry") }
            }
        }
    }
    FinalPassLogRow(finalPass)
}

/** Debug totals of the final pass: how often each model's text was used, and which one corrections side with. */
@Composable
private fun FinalPassLogRow(finalPass: FinalPass) {
    val stats by finalPass.log.stats.collectAsStateWithLifecycle()
    if (stats.passes == 0 && stats.verdicts == 0) return
    val context = LocalContext.current
    Spacer(Modifier.height(8.dp))
    Text("Final pass log", style = MaterialTheme.typography.labelLarge)
    Text(
        stats.describe(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = {
            val text = stats.describe() + "\n\n" + finalPass.log.text()
            context.getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("VoicePad final pass log", text))
            android.widget.Toast.makeText(context, "Final pass log copied", android.widget.Toast.LENGTH_SHORT).show()
        }) { Text("Copy log") }
        TextButton(onClick = finalPass.log::clear) { Text("Clear") }
    }
}

/** Delete "No speech detected" notes and/or compress audio once notes reach a chosen age. */
@Composable
private fun AutoCleanupSection(state: RecordingController.UiState, controller: RecordingController) {
    SettingTitle(
        "Automatic clean-up",
        info = "Runs when the app opens and every 15 minutes while it's running. Notes still recording or " +
            "being transcribed are never touched.",
        style = MaterialTheme.typography.titleSmall,
    )
    Spacer(Modifier.height(8.dp))
    AutoAgeRow(
        title = "Delete \u201cNo speech detected\u201d notes after",
        detail = "Removes the note and its audio permanently. Pinned notes are kept.",
        selected = state.autoDeleteEmpty,
        onSelect = controller::setAutoDeleteEmpty,
    )
    Spacer(Modifier.height(8.dp))
    AutoAgeRow(
        title = "Delete audio after",
        detail = "Keeps the note and its text; the recording itself is deleted permanently. " +
            "\u201cImmediately\u201d removes it as soon as the note has its text.",
        selected = state.autoDeleteAudio,
        onSelect = controller::setAutoDeleteAudio,
    )
    Spacer(Modifier.height(8.dp))
    AutoAgeRow(
        title = "Compress audio after",
        detail = "Shrinks recordings to about a tenth of their size; notes stay in the list and still play. " +
            "Each file is checked before the original is removed.",
        selected = state.autoCompress,
        onSelect = controller::setAutoCompress,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutoAgeRow(
    title: String,
    detail: String,
    selected: NoteCleanup.AutoAge,
    onSelect: (NoteCleanup.AutoAge) -> Unit,
) {
    SettingTitle(title, info = detail)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
        NoteCleanup.AutoAge.entries.forEach { age ->
            FilterChip(selected = selected == age, onClick = { onSelect(age) }, label = { Text(age.label) })
        }
    }
}

/** True when [query] is blank (show everything) or any [haystack] contains it, case-insensitively. */
/** The functionalities the transcription-model picker offers, each backed by a model. */
internal enum class ModelFeature(val title: String, val modelLine: String, val engine: EngineChoice) {
    AUTO_WESTERN("Auto Western", "Parakeet v3 — English + 25 European languages", EngineChoice.PARAKEET_V3),
    AUTO_EN_ASIAN("Auto EN ↔ Asian", "SenseVoice + Parakeet — Mandarin, Cantonese, Japanese, Korean + English", EngineChoice.AUTO_ASIAN),
    UNIVERSAL_SMALL("Universal 50", "Whisper Small — ~100 languages, auto-detect", EngineChoice.WHISPER_SMALL),
    UNIVERSAL_TURBO("Universal 50", "Whisper Turbo — ~100 languages, best accuracy", EngineChoice.WHISPER_TURBO),
    LIGHTWEIGHT_PARAKEET("Lightweight English", "Parakeet v2 — English only", EngineChoice.PARAKEET_V2),
    LIGHTWEIGHT_TINY("Lightweight English", "Whisper Tiny — English only, smallest", EngineChoice.WHISPER_TINY_EN),
}

private fun matches(query: String, vararg haystack: String): Boolean {
    val q = query.trim()
    return q.isEmpty() || haystack.any { it.contains(q, ignoreCase = true) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    controller: RecordingController,
    state: RecordingController.UiState,
    openOnUnfold: Boolean,
    onOpenOnUnfoldChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(SettingsTab.GENERAL) }
    val prefs = remember { context.getSharedPreferences(SETTINGS_UI_PREFS, Context.MODE_PRIVATE) }
    var advanced by remember { mutableStateOf(prefs.getBoolean(KEY_ADVANCED, false)) }
    val searching = query.isNotBlank()
    // Searching looks through every tab, advanced settings included.
    fun shown(on: SettingsTab, vararg keys: String) = if (searching) matches(query, *keys) else tab == on
    fun shownAdvanced(on: SettingsTab, vararg keys: String) = if (searching) matches(query, *keys) else tab == on && advanced
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val keyboard = rememberKeyboardConnection(controller, state)
    val scroll = rememberScrollState()
    LaunchedEffect(tab) { scroll.scrollTo(0) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("Advanced", style = MaterialTheme.typography.bodyMedium, color = muted)
                InfoButton(
                    "Advanced",
                    "Shows the settings most people never need: fine-tuning of the speech models, the " +
                        "microphone, captions and typing, plus debug tools. Search always finds them, " +
                        "whether this is on or off.",
                )
                Switch(checked = advanced, onCheckedChange = {
                    advanced = it
                    prefs.edit().putBoolean(KEY_ADVANCED, it).apply()
                })
            }
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text("Search settings") },
            )
            if (!searching) {
                ScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 0.dp, modifier = Modifier.padding(top = 8.dp)) {
                    SettingsTab.entries.forEach { t ->
                        Tab(selected = tab == t, onClick = { tab = t }, text = { Text(t.label) })
                    }
                }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(top = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                // ---- General ----
                if (shown(SettingsTab.GENERAL, "Record when app opens", "auto record", "start recording")) {
                    SwitchSetting("Record when app opens", state.autoRecordOnOpen, controller::setAutoRecord)
                }
                if (shown(SettingsTab.GENERAL, "Theme", "dark", "light", "oled", "pure black")) {
                    Column {
                        Text("Theme")
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                        ) {
                            ThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.themeMode == mode,
                                    onClick = { controller.setThemeMode(mode) },
                                    label = { Text(mode.label) },
                                )
                            }
                        }
                    }
                }
                if (shown(SettingsTab.GENERAL, "Copy transcript when done", "clipboard", "copy")) {
                    SwitchSetting(
                        "Copy transcript when done", state.copyWhenDone, controller::setCopyWhenDone,
                        summary = "Each finished note goes to the clipboard.",
                        info = "When a recording finishes transcribing (after Stop, a split or an auto-split), " +
                            "its text is copied to the clipboard. Also in the ⋮ menu.",
                    )
                }
                if (shown(SettingsTab.GENERAL, "Tap a note to", "note action", "long-press", "double-tap", "edit")) {
                    NoteTapSetting(state.noteTapAction, onSelect = controller::setNoteTapAction)
                }
                if (shown(SettingsTab.GENERAL, "Swipe left on a note", "swipe", "archive", "delete", "edit")) {
                    SwipeLeftSetting(state.swipeLeftAction, onSelect = controller::setSwipeLeftAction)
                }
                if (shown(SettingsTab.GENERAL, "Tabletop layout when half-folded", "foldable", "laptop", "half-folded")) {
                    SwitchSetting(
                        "Tabletop layout when half-folded", state.tabletopLayout, controller::setTabletopLayout,
                        summary = "For foldables stood up like a laptop.",
                        info = "On a foldable stood up like a laptop: the transcript on the top half, and big " +
                            "controls (previous/next, send, send with LLM, pause, split) on the bottom half.",
                    )
                }
                if (shown(SettingsTab.GENERAL, "Keep screen awake", "awake", "sleep", "screen")) {
                    SwitchSetting(
                        "Keep screen awake", state.keepAwake, controller::setKeepAwake,
                        summary = "Keep the screen on in laptop mode.",
                        info = "In laptop mode, keep the screen from turning off.",
                    )
                }
                if (shown(SettingsTab.GENERAL, "Conversation mode when unfolded", "unfold", "foldable", "two-way")) {
                    SwitchSetting(
                        "Conversation mode when unfolded", openOnUnfold, onOpenOnUnfoldChange,
                        summary = "Unfolding opens two-way translation.",
                        info = "On a foldable phone, unfolding it opens conversation mode (live two-way " +
                            "translation in big text); folding it again goes back to notes.",
                    )
                }
                if (shown(SettingsTab.GENERAL, "Automatic clean-up", "cleanup", "delete", "compress", "auto delete", "storage")) {
                    Column { AutoCleanupSection(state, controller) }
                }
                if (shownAdvanced(SettingsTab.GENERAL, "Debug", "debug", "debug log", "log", "crash")) {
                    Column {
                        SwitchSetting(
                            "Save debug log", state.debugLogEnabled, controller::setDebugLog,
                            summary = "For reporting a problem.",
                            info = "Writes everything the app logs and toasts to a file on this device. Off by " +
                                "default; turn it on to capture a crash, then copy it below.",
                        )
                        TextButton(onClick = {
                            val log = DebugLog.read()
                            context.getSystemService(android.content.ClipboardManager::class.java)
                                .setPrimaryClip(android.content.ClipData.newPlainText("VoicePad debug log", log))
                            Quiet.toast(context, if (log.isBlank()) "Debug log is empty" else "Debug log copied")
                        }) { Text("Copy debug log") }
                    }
                }

                // ---- Speech ----
                if (shown(SettingsTab.SPEECH, "Under the hood", "cpu", "processor", "memory", "ram", "performance", "speed")) {
                    UnderTheHoodCard(controller, state)
                }
                if (shown(SettingsTab.SPEECH, "Transcription model", "transcription model", "engine", "model", "auto western", "auto asian", "universal", "lightweight", "background", "parakeet", "sensevoice", "whisper", "english")) {
                    Column {
                        SettingTitle(
                            "Transcription model",
                            info = "Auto Western covers English and European languages; Auto EN ↔ Asian covers " +
                                "Mandarin, Cantonese, Japanese, Korean and English. Both pick the model per " +
                                "sentence. Universal 50 is Whisper Small or Turbo, and Lightweight English is " +
                                "Parakeet v2 or Whisper Tiny.\n\nModels run entirely on the device and are " +
                                "downloaded once on first use. Recording starts immediately; the text catches up " +
                                "once the model is ready.",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        ModelFeature.entries.forEach { feature ->
                            val choice = feature.engine
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = choice == state.engineChoice,
                                        role = Role.RadioButton,
                                        onClick = { controller.setEngineChoice(choice) },
                                    )
                                    .padding(vertical = 6.dp),
                            ) {
                                RadioButton(selected = choice == state.engineChoice, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(feature.title)
                                    SettingSummary("${feature.modelLine} · ${choice.approximateSize}")
                                    if (state.capabilityTier == CapabilityTier.LITE && CapabilityDetector.tooHeavyForLite(choice)) {
                                        Text(
                                            "Heavy for this phone: may be slow or close the app",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        when (val status = state.engineStatus) {
                            EngineStatus.Idle -> Text("Model not loaded", color = muted)
                            is EngineStatus.Loading -> Column {
                                Text(if (status.downloading) "Downloading model…" else "Loading model…")
                                Spacer(Modifier.height(6.dp))
                                if (status.downloading) {
                                    LinearProgressIndicator(progress = { status.progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                                } else {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                            }
                            EngineStatus.Ready -> Text("Model ready", color = MaterialTheme.colorScheme.primary)
                            is EngineStatus.Failed -> Column {
                                Text("Failed to load model", color = MaterialTheme.colorScheme.error)
                                Text(status.message, style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(6.dp))
                                Button(onClick = controller::loadEngine) { Text("Retry") }
                            }
                        }
                    }
                }
                if (shown(SettingsTab.SPEECH, "Spoken language", "language", "mandarin", "cantonese", "japanese", "korean", "sensevoice", "whisper")) {
                    Column {
                        SettingTitle(
                            "Spoken language",
                            info = "Auto decides per sentence and picks the model to match, which is right for mixed " +
                                "speech. Pinning one language sends every sentence to the model that knows it, so a " +
                                "familiar word or a name can't flip a Chinese sentence to English.\n\nSenseVoice and " +
                                "Whisper take the setting; Parakeet has no language to set (v2 is English-only, v3 " +
                                "detects European languages itself).",
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = 2.dp).horizontalScroll(rememberScrollState()),
                        ) {
                            SpokenLanguage.entries.forEach { language ->
                                val fits = SpokenLanguageEffect.of(language, state.activeEngine).fits
                                FilterChip(
                                    selected = state.spokenLanguage == language,
                                    onClick = { controller.setSpokenLanguage(language) },
                                    label = { Text(language.label) },
                                    // Languages the current model can't hear are marked before they're tapped.
                                    leadingIcon = if (fits) null else {
                                        { Icon(Icons.Default.Warning, "Needs another model", Modifier.size(16.dp)) }
                                    },
                                )
                            }
                        }
                        // What the chosen language does with the model in use, in plain words.
                        val effect = SpokenLanguageEffect.of(state.spokenLanguage, state.activeEngine)
                        Text(
                            effect.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (effect.fits) muted else MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        if (state.activeEngine != state.engineChoice) {
                            Text(
                                "Microphone tuning is using ${state.activeEngine.shortName} for now, instead of your chosen model.",
                                style = MaterialTheme.typography.bodySmall,
                                color = muted,
                            )
                        }
                        effect.suggestion?.let { better ->
                            val title = ModelFeature.entries.firstOrNull { it.engine == better }?.title ?: better.shortName
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { controller.setEngineChoice(better) }) { Text("Use $title") }
                                TextButton(onClick = { controller.setSpokenLanguage(SpokenLanguage.AUTO) }) { Text("Back to Auto") }
                            }
                        }
                    }
                }
                if (shown(SettingsTab.SPEECH, "Dictionaries", "dictionary", "dictionaries", "vocabulary", "correction", "words")) {
                    Column { DictionariesSection(controller.dictionaries) }
                }
                if (shown(SettingsTab.SPEECH, "Downloads on mobile data", "download", "mobile data", "cellular", "wi-fi", "wifi")) {
                    CellularDownloadsSetting(state.cellularDownloads, controller::setCellularDownloads)
                }
                if (shownAdvanced(SettingsTab.SPEECH, "Lite mode", "lite", "lite mode", "weak", "memory", "crash")) {
                    SwitchSetting(
                        "Lite mode",
                        state.capabilityTier == CapabilityTier.LITE,
                        { controller.setCapabilityTier(if (it) CapabilityTier.LITE else CapabilityTier.FULL) },
                        summary = if (state.detectedTier == CapabilityTier.LITE) "Suggested for this phone." else null,
                        info = "Marks the large speech models and LLMs as too heavy for this phone, and steps down " +
                            "to a lighter one after a crash.",
                    )
                }
                if (shownAdvanced(SettingsTab.SPEECH, "Stable language detection", "language detection", "sentence")) {
                    SwitchSetting(
                        "Stable language detection", state.stableLanguage, controller::setStableLanguage,
                        summary = "Decide the language once per sentence.",
                        info = "Holds the detected language for the whole sentence instead of re-deciding as you " +
                            "speak. Stops a single English-sounding word from flipping a Mandarin sentence to the " +
                            "English model. Auto models only.",
                    )
                }
                if (shownAdvanced(SettingsTab.SPEECH, "Fast live preview", "preview", "power")) {
                    SwitchSetting(
                        "Fast live preview", state.quickPreview, controller::setQuickPreview,
                        summary = "A quicker preview, refined when you pause.",
                        info = "Shows a quicker preview while you speak and refines it once you pause. Uses less " +
                            "power during long recordings. Auto models only.",
                    )
                }
                if (shownAdvanced(SettingsTab.SPEECH, "Final pass", "final pass", "punctuation", "capitalization", "cleanup", "qwen")) {
                    Column { FinalPassSection(controller.finalPass) }
                }
                if (shownAdvanced(SettingsTab.SPEECH, "Model folder", "model folder", "folder", "reinstall", "readme", "side-load", "tar.bz2")) {
                    Column { ModelFolderSection() }
                }

                // ---- Microphone ----
                if (shown(SettingsTab.MIC, "Microphone levels", "levels", "meter", "dbfs", "lufs", "spectrum", "noise floor", "clipping")) {
                    MicLevelsCard(controller, state)
                }
                if (shown(SettingsTab.MIC, "Microphone", "microphone", "mic", "input", "headset")) {
                    Column { MicrophoneSection(state, onSelect = controller::setInputDevice) }
                }
                if (shown(SettingsTab.MIC, "Separate speakers", "speaker", "diarization", "voices")) {
                    SwitchSetting(
                        "Separate speakers", state.separateSpeakers, controller::setSeparateSpeakers,
                        summary = "Labels Speaker 1, Speaker 2… in notes.",
                        info = "Tells voices apart in notes, like conversation mode does: when a second person " +
                            "talks, the note is split into paragraphs labelled Speaker 1, Speaker 2… A note with " +
                            "one voice stays as it is.\n\nUses the ${com.voicepad.app.conversation.SpeakerEmbedder.SIZE_LABEL} " +
                            "voice model (downloads once, runs on the phone). Applies from the next note; " +
                            "re-transcribe an older note to separate it.",
                        below = {
                            if (state.separateSpeakers) state.speakerModelStatus?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        },
                    )
                }
                if (shownAdvanced(SettingsTab.MIC, "Microphone tuning", "tuning", "capture", "near field", "background voices", "announcements", "tv", "room", "whisper turbo")) {
                    Column {
                        SettingTitle(
                            "Microphone tuning",
                            info = "Near field: close speech with the phone's noise-suppressing mic.\n\n" +
                                "Background: the whole room, with loudness evened out, transcribed by Whisper Turbo.\n\n" +
                                "Speaker announcements: a distant loudspeaker or PA, with camcorder mic tuning and Whisper Turbo.",
                        )
                        CaptureTuning.entries.forEach { tuning ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = state.captureTuning == tuning,
                                        role = Role.RadioButton,
                                        onClick = { controller.setCaptureTuning(tuning) },
                                    )
                                    .padding(vertical = 6.dp),
                            ) {
                                RadioButton(selected = state.captureTuning == tuning, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Text(tuning.label)
                            }
                        }
                    }
                }

                // ---- Captions and translation ----
                if (shown(SettingsTab.CAPTIONS, "Translate to English automatically", "translate", "translation", "english", "pinyin")) {
                    SwitchSetting(
                        "Translate to English automatically", state.autoTranslate, controller::setAutoTranslate,
                        summary = "English under anything said in another language.",
                        info = "Detects the spoken language (e.g. Mandarin, French, Spanish) and shows the English " +
                            "translation, plus pinyin for Mandarin. Runs on the phone; each language's translation " +
                            "pack (~30 MB) downloads once.",
                    )
                }
                if (shown(SettingsTab.CAPTIONS, "Caption view", "caption", "captions", "subtitles", "oled", "size")) {
                    Column {
                        SwitchSetting(
                            "Caption view", state.captionView, controller::setCaptionView,
                            summary = "Large live captions while recording.",
                            info = "While recording, shows what's being said as large live captions, like conversation " +
                                "mode but without translation: the newest words big and bright, earlier ones smaller " +
                                "above. For reading speech, e.g. if you're hard of hearing.\n\nWith Separate speakers " +
                                "on, each speaker gets their own colour. Also in the ⋮ menu. The CC button in the " +
                                "top bar opens the black OLED field.",
                        )
                        if (state.captionView) {
                            Text(
                                "Caption size: ${state.captionTextSize}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            androidx.compose.material3.Slider(
                                value = state.captionTextSize.toFloat(),
                                onValueChange = { controller.setCaptionTextSize(it.toInt()) },
                                valueRange = RecordingController.CAPTION_SIZES.first.toFloat()..RecordingController.CAPTION_SIZES.last.toFloat(),
                            )
                            Text(
                                "Aa — how captions look",
                                fontSize = state.captionTextSize.sp,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (state.captionView && shownAdvanced(SettingsTab.CAPTIONS, "Screen refresh", "refresh rate", "hz", "battery", "oled")) {
                    Column {
                        SettingTitle(
                            "Screen refresh: ${state.captionHz} Hz",
                            info = "How often the OLED captions redraw, and how fast the screen may run while they do. " +
                                "Lower asks the display for fewer frames; screens with variable refresh can then slow " +
                                "down to match and save battery. Below about 15 Hz the ripple steps instead of " +
                                "flowing: that is the trade.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        androidx.compose.material3.Slider(
                            value = state.captionHz.toFloat(),
                            onValueChange = { controller.setCaptionHz(it.toInt()) },
                            valueRange = RecordingController.CAPTION_HZ.first.toFloat()..RecordingController.CAPTION_HZ.last.toFloat(),
                            steps = (RecordingController.CAPTION_HZ.last - RecordingController.CAPTION_HZ.first) / 5 - 1,
                        )
                    }
                }

                // ---- Sending ----
                // The same as the keyboard menu (long-press the keyboard icon), so it can be found here too.
                if (state.keyboardSupport.showsKeyboard &&
                    shown(SettingsTab.SENDING, "Bluetooth keyboard", "type as keyboard", "keyboard", "hid", "bluetooth", "computer", "connect", "pair")
                ) {
                    Column {
                        SettingTitle(
                            "Bluetooth keyboard",
                            info =
                                "The phone pairs with a computer as a Bluetooth keyboard and types your notes into it. " +
                                    "Turn it on, pick the computer, then double-tap a note, copy it, or use auto send. " +
                                    "The keyboard icon at the top does the same: tap to turn on or off, drag down to pick " +
                                    "a computer, long-press for these settings.",
                        )
                        KeyboardConnectionControls(
                            controller, state,
                            onTurnOn = keyboard.turnOn,
                            onPickHost = keyboard.pickHost,
                            onTypeLatest = controller::typeLatestNote,
                            // The computer picker belongs to this sheet, so it stays open.
                            onDone = {},
                        )
                    }
                }
                if (shown(SettingsTab.SENDING, "Floating widget", "widget", "bubble", "overlay", "floating", "capsule", "pill")) {
                    Column {
                        SettingTitle(
                            "Floating widget",
                            info =
                                "A capsule drawn over other apps while you use them: it shows the live text and has " +
                                    "cut, stop, and a button for where typing goes (this phone or the Bluetooth computer). " +
                                    "Tap its text to come back to VoicePad, drag its grip to move it. " +
                                    "Needs Android's “Display over other apps” permission.",
                        )
                        WidgetModeChooser(state.widgetMode, onSelect = controller::setWidgetMode)
                    }
                }
                if (shown(SettingsTab.SENDING, "Widget size", "widget", "bubble", "large", "bigger", "text size", "font")) {
                    Column {
                        SettingTitle(
                            "Widget size",
                            info = "Large draws the floating widget wider, with bigger text and more lines, " +
                                "so more of the live text and its translation stay readable at a glance.",
                        )
                        WidgetSizeChooser(state.widgetSize, onSelect = controller::setWidgetSize)
                    }
                }
                if (shown(SettingsTab.SENDING, "pinyin", "Pinyin with characters", "romanization", "hanyu")) {
                    SwitchSetting(
                        "Pinyin with characters", state.widgetPinyin, controller::setWidgetPinyin,
                        summary = "In the widget, as 汉hàn.",
                        info = "Annotates the widget's Chinese characters with their readings inline — each " +
                            "character followed by its reading, word readings grouped (“银行yín háng”). " +
                            "Everything else passes through untouched; the translation line stays plain.",
                    )
                }
                if (shown(SettingsTab.SENDING, "Auto send", "auto send", "send", "keyboard")) {
                    Column {
                        Text("Auto send")
                        AutoSendChooser(state.autoSend, onSelect = controller::setAutoSend)
                    }
                }
                if (shown(SettingsTab.SENDING, "Confirm sends by voice", "hum", "uh huh", "vocal", "confirm", "tap")) {
                    SwitchSetting(
                        "Confirm sends by voice", state.confirmSendsByVoice, controller::setConfirmSendsByVoice,
                        summary = "Say “uh huh”, or tap the bubble, to send a finished note.",
                        info = "After a recording finishes, wait a moment: say “uh huh” (a hum) or tap the floating bubble to send it, " +
                            "or nothing to leave it. Replaces auto send while on.",
                    )
                }
                if (shown(SettingsTab.SENDING, "Detect hum during speech", "hum", "snip", "cut", "speech", "vocal")) {
                    SwitchSetting(
                        "Detect hum during speech", state.detectDuringSpeech, controller::setDetectDuringSpeech,
                        summary = "A hum ends the note and sends it.",
                        info = "A hum while recording cuts the note there and sends it at once, instead of waiting " +
                            "for the silence split.",
                    )
                }
                if (shown(SettingsTab.SENDING, "Type into this device", "shizuku", "inject", "focused field", "floating", "type")) {
                    Column {
                        SwitchSetting(
                            "Shizuku typing", state.shizukuTyping, controller::setShizukuTyping,
                            summary = state.shizukuStatus.description,
                            info = "Types notes straight into the field you're using in another app on this phone. " +
                                "Needs the Shizuku app running and its permission granted to VoicePad.",
                        )
                        if (state.shizukuStatus == ShizukuStatus.NO_PERMISSION) {
                            TextButton(onClick = controller::requestShizukuPermission) { Text("Grant Shizuku permission") }
                        } else if (state.shizukuStatus == ShizukuStatus.NOT_RUNNING) {
                            TextButton(onClick = controller::refreshShizuku) { Text("Check again") }
                        }
                    }
                }
                // Where the keyboard role is missing, say so where the other sending settings live.
                if (!state.keyboardSupport.showsKeyboard &&
                    shownAdvanced(SettingsTab.SENDING, "Type as a keyboard", "type as keyboard", "keyboard", "hid", "bluetooth")
                ) {
                    KeyboardUnavailableSection(state.keyboardSupport)
                }

                // ---- AI ----
                if (shown(SettingsTab.AI, "Keep the on-device LLM loaded", "llm", "rewrite", "task", "tasks", "reminders", "events", "on-device model", "ai")) {
                    SwitchSetting(
                        "On-device LLM", state.llmEnabled, controller::setLlmEnabled,
                        summary = "Finds tasks, reminders and events in notes, and rewrites with your prompts.",
                        info = "A small model on the phone reads finished notes for to-dos, reminders " +
                            "and events while the phone is idle, and can rewrite text with your two " +
                            "prompts. Rewriting is a separate switch below — small models are " +
                            "hit-or-miss at it. On keeps it loaded; off, it loads only when you ask " +
                            "for it. It runs alongside the speech model, and the picker recommends a " +
                            "size for this phone.",
                    )
                }
                if (state.llmEnabled && shown(SettingsTab.AI, "rewrite", "rewriting", "transform")) {
                    SwitchSetting(
                        "Rewrite", state.rewriteEnabled, controller::setRewriteEnabled,
                        summary = "Rewrite notes with your prompts.",
                        info = "The model rewrites the live transcript, finished notes and keyboard " +
                            "sends. Small models are hit-or-miss: off, the model is used only for " +
                            "finding tasks, reminders and events.",
                    )
                }
                if (state.llmEnabled && shown(SettingsTab.AI, "scan", "all notes", "pinned", "tasks")) {
                    SwitchSetting(
                        "Scan all notes", state.scanAllNotes, controller::setScanAllNotes,
                        summary = "Find tasks in every note, not just pinned ones.",
                        info = "Every note with finished text is read for to-dos, reminders and " +
                            "events, one at a time while the phone is idle. Notes with tasks appear " +
                            "on the pinned-notes board. Off: only pinned notes are read.",
                    )
                }
                if (shown(SettingsTab.AI, "prompt", "prompts", "rewrite", "llm", "try", "test")) {
                    Column {
                        Text("Prompts", style = MaterialTheme.typography.titleSmall)
                        PromptSlots(controller, state, tester = true)
                    }
                }
                if (state.llmEnabled && shown(SettingsTab.AI, "model", "llm", "qwen", "gemma", "lfm")) {
                    Column {
                        Text("Model", style = MaterialTheme.typography.titleSmall)
                        LlmChoice.entries.forEach { choice ->
                            val advice = controller.llmAdvice(choice)
                            // Without advanced, only the recommended model and the one in use are listed.
                            if (!advanced && !searching && advice.verdict != Guidance.RECOMMENDED && choice != state.llmChoice) return@forEach
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = choice == state.llmChoice,
                                        role = Role.RadioButton,
                                        onClick = { controller.setLlmChoice(choice) },
                                    )
                                    .padding(vertical = 6.dp),
                            ) {
                                RadioButton(selected = choice == state.llmChoice, onClick = null)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(choice.displayName)
                                        if (advice.verdict == Guidance.RECOMMENDED) {
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "Recommended",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    SettingSummary("${choice.approximateSize} · ${advice.reason}")
                                }
                                InfoButton(choice.displayName, choice.explainer)
                            }
                        }
                        when (val status = state.llmStatus) {
                            LlmStatus.Idle -> Text("Model not loaded", color = muted)
                            is LlmStatus.Loading -> Column {
                                Text(if (status.downloading) "Downloading model…" else "Loading model…")
                                Spacer(Modifier.height(6.dp))
                                if (status.downloading) {
                                    LinearProgressIndicator(progress = { status.progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                                } else {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                            }
                            LlmStatus.Ready -> Text("Model ready", color = MaterialTheme.colorScheme.primary)
                            is LlmStatus.Failed -> Column {
                                Text("Failed to load model", color = MaterialTheme.colorScheme.error)
                                Text(status.message, style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(6.dp))
                                Button(onClick = { controller.loadLlm() }) { Text("Retry") }
                            }
                        }
                    }
                }
                if (!searching && !advanced) {
                    Text(
                        "More settings for this tab are under Advanced (top right).",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

private const val SETTINGS_UI_PREFS = "settings_ui"
private const val KEY_ADVANCED = "advanced"

/** Lists connected microphones, shows which one is live, and lets you pick one. */
/**
 * The keyboard feature this device cannot do, explained in full: what it is, why it
 * isn't here, and whether anything could change that. Shown only where the
 * Bluetooth stack has no HID Device profile to offer.
 */
@Composable
private fun KeyboardUnavailableSection(support: com.voicepad.app.transmit.KeyboardSupport) {
    Column {
        SettingTitle("Type as a keyboard", info = support.explanation(Build.MODEL, Build.VERSION.RELEASE))
        Text(
            "Not available on this device",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun MicrophoneSection(state: RecordingController.UiState, onSelect: (String?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val selected = state.selectedInputKey
    val selectedDevice = state.inputDevices.firstOrNull { it.key == selected }

    Text("Microphone")
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
        Icon(
            if (state.isRecording) Icons.Default.Mic else Icons.Default.MicNone,
            contentDescription = null,
            tint = if (state.isRecording) Color(0xFFE53935) else colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                state.isRecording -> "Recording from: ${state.activeInputName ?: "detecting…"}"
                selectedDevice != null -> "Will record from: ${selectedDevice.name}"
                selected != null -> "Chosen mic isn't connected — the phone's default will be used"
                else -> "The phone picks the microphone"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }

    MicOption(
        title = "Automatic",
        subtitle = "Let the phone choose (usually the newest headset, else the built-in mic)",
        selected = selected == null,
        onClick = { onSelect(null) },
    )
    state.inputDevices.forEach { device ->
        MicOption(
            title = device.name,
            subtitle = device.kind + if (device.isBluetooth) " · uses the headset's call audio" else "",
            selected = device.key == selected,
            onClick = { onSelect(device.key) },
        )
    }
    if (selected != null && selectedDevice == null) {
        MicOption(
            title = "Previously chosen mic",
            subtitle = "Not connected — reconnect it and VoicePad switches back automatically",
            selected = true,
            enabled = false,
            onClick = {},
        )
    }
    if (state.inputDevices.isEmpty()) {
        Text("No microphones detected.", color = colors.error, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun MicOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The system folder picker, preferring the standard one: some OEM pickers
 * (ColorOS's "My Files") return a folder without a permission VoicePad can
 * keep, so every later copy or restore fails with "can no longer reach the
 * folder" — the standard picker (DocumentsUI) grants it properly.
 */
private fun folderPickerIntent(context: Context): Intent {
    val base = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    val standard = Intent(base).setPackage("com.android.documentsui")
    return if (standard.resolveActivity(context.packageManager) != null) standard else base
}

/**
 * A folder outside the app (e.g. in Download) that keeps every downloaded
 * model, so reinstalling VoicePad restores them instead of downloading again.
 */
@Composable
internal fun ModelFolderSection() {
    val context = LocalContext.current
    val folder = remember { com.voicepad.app.transcription.ModelFolder.get(context) }
    val state by folder.state.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && uri != null) folder.choose(uri)
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SettingTitle(
        "Model folder",
        info = "Models, voices and translation packs are downloaded into VoicePad's own storage, which Android " +
            "deletes when the app is uninstalled. Choose a folder (e.g. in Download) to keep a copy there: after a " +
            "reinstall, choose the same folder and they're copied back in seconds instead of downloaded again.\n\n" +
            "No network? Copy a model's .tar.bz2 into the folder's \u201cmodels\u201d folder from a computer and " +
            "VoicePad unpacks it instead of downloading. Write README puts the file names and links there.",
    )
    Text(
        when {
            state.unavailable -> "VoicePad can no longer reach the chosen folder (it may have been moved or deleted). Choose it again."
            state.folderName != null -> "Keeping a copy of every model in \u201c${state.folderName}\u201d."
            else -> "Keep a copy of models outside the app, so a reinstall needn't download them again."
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (state.unavailable) MaterialTheme.colorScheme.error else muted,
    )
    state.busy?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    state.error?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.clickable { folder.dismissError() })
    }
    Row {
        TextButton(onClick = { pick.launch(folderPickerIntent(context)) }) { Text(if (state.folderName == null) "Choose folder" else "Change folder") }
        if (state.folderName != null) TextButton(onClick = folder::forget) { Text("Stop using it") }
    }
    if (state.folderName != null) {
        TextButton(onClick = folder::writeReadme) { Text("Write README") }
    }
}

/** "Tap a note to": any long-press menu action, or nothing. */
@Composable
private fun NoteTapSetting(current: NoteTapAction, onSelect: (NoteTapAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SettingTitle(
                "Tap a note to",
                info = "Long-press still opens the full menu, and double-tap types the note while a keyboard is connected.",
            )
        }
        Spacer(Modifier.width(12.dp))
        Box {
            TextButton(onClick = { open = true }) {
                Text(current.label)
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                NoteTapAction.entries.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.label) },
                        onClick = { open = false; onSelect(action) },
                        leadingIcon = if (action == current) {
                            { Icon(Icons.Default.Check, contentDescription = "Selected") }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

/** "Swipe left on a note": archive, delete or edit. A right swipe always pins. */
@Composable
private fun SwipeLeftSetting(current: SwipeLeftAction, onSelect: (SwipeLeftAction) -> Unit) {
    Column {
        SettingTitle(
            "Swipe left on a note",
            info = "A left swipe on a note does this; a right swipe pins it. The bubble springs back " +
                "after the action runs, so nothing is hidden from the list.",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            SwipeLeftAction.entries.forEach { action ->
                FilterChip(
                    selected = action == current,
                    onClick = { onSelect(action) },
                    label = { Text(action.label) },
                )
            }
        }
        SettingSummary("A left swipe on a note does this; a right swipe pins it.")
    }
}

/** Model downloads on mobile data: ask, always, or wait for Wi-Fi. */
@Composable
private fun CellularDownloadsSetting(current: com.voicepad.models.MobileData, onSelect: (com.voicepad.models.MobileData) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            SettingTitle(
                "Downloads on mobile data",
                info = "Speech models and the on-device LLM are hundreds of MB to a few GB. Ask first shows the size " +
                    "before using mobile data; Wait for Wi-Fi holds off until you're on Wi-Fi. A copy in the model folder " +
                    "never needs the network.",
            )
        }
        Spacer(Modifier.width(12.dp))
        Box {
            TextButton(onClick = { open = true }) {
                Text(current.label)
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                com.voicepad.models.MobileData.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = { open = false; onSelect(option) },
                        leadingIcon = if (option == current) {
                            { Icon(Icons.Default.Check, contentDescription = "Selected") }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}
