package com.voicepad.app.ui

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
import com.voicepad.app.RecordingController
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
                        title = { Text("Edit") },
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
    Text("Final pass", style = MaterialTheme.typography.titleSmall)
    Text(
        "When a note finishes, ${Qwen3AsrEngine.DISPLAY_NAME} transcribes the whole recording again — more " +
            "accurate, and it understands Mandarin and English mixed in one sentence — and that text is " +
            "copied and typed instead of the live words. The live text stays in the note's history, and is " +
            "used if the final pass takes over ${FinalPass.TIMEOUT_MS / 1000} seconds or looks wrong. Notes " +
            "over ${FinalPassCheck.MAX_SECONDS.toInt()} seconds keep their live text. Never runs in Battery " +
            "Saver. The model is a one-time ${Qwen3AsrEngine.APPROXIMATE_SIZE} and needs about 1 GB of memory " +
            "while turned on.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
    Text("Automatic clean-up", style = MaterialTheme.typography.titleSmall)
    Text(
        "Runs when the app opens and every 15 minutes while it's running. Notes still recording or " +
            "being transcribed are never touched.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    Text(title)
    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
    ) {
        NoteCleanup.AutoAge.entries.forEach { age ->
            FilterChip(selected = selected == age, onClick = { onSelect(age) }, label = { Text(age.label) })
        }
    }
}

/** True when [query] is blank (show everything) or any [haystack] contains it, case-insensitively. */
/** The functionalities the transcription-model picker offers, each backed by a model. */
private enum class ModelFeature(val title: String, val modelLine: String, val engine: EngineChoice) {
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
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Settings", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text("Search settings") },
            )
            Spacer(Modifier.height(8.dp))
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Record when app opens", "auto record", "start recording")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Record when app opens", Modifier.weight(1f))
                    Switch(checked = state.autoRecordOnOpen, onCheckedChange = controller::setAutoRecord)
                }
            }
            if (matches(query, "Theme", "dark", "light", "oled", "pure black")) {
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp, bottom = 12.dp).horizontalScroll(rememberScrollState()),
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
            if (matches(query, "Copy transcript when done", "clipboard", "copy")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Copy transcript when done")
                        Text(
                            "When a recording finishes transcribing (after Stop, a split or an auto-split), it's copied to the clipboard.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.copyWhenDone, onCheckedChange = controller::setCopyWhenDone)
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Tap a note to", "note action", "long-press", "double-tap", "edit")) {
                NoteTapSetting(state.noteTapAction, onSelect = controller::setNoteTapAction)
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Tabletop layout when half-folded", "foldable", "laptop", "half-folded")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Tabletop layout when half-folded")
                        Text(
                            "On a foldable stood up like a laptop: transcript on the top half, big controls " +
                                "(previous/next, send, send with LLM, pause, split) on the bottom half.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.tabletopLayout, onCheckedChange = controller::setTabletopLayout)
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(16.dp))
            }
            if (matches(query, "Spoken language", "language", "mandarin", "cantonese", "japanese", "korean", "sensevoice", "whisper")) {
                Text("Spoken language", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Auto decides per sentence and picks the model to match, which is right for mixed speech. " +
                        "Pinning one language sends every sentence to the model that knows it, so a familiar " +
                        "word or a name can't flip a Chinese sentence to English. SenseVoice and Whisper take " +
                        "the setting; Parakeet has no language to set (v2 is English-only, v3 detects European " +
                        "languages itself).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 4.dp).horizontalScroll(rememberScrollState()),
                ) {
                    SpokenLanguage.entries.forEach { language ->
                        FilterChip(
                            selected = state.spokenLanguage == language,
                            onClick = { controller.setSpokenLanguage(language) },
                            label = { Text(language.label) },
                        )
                    }
                }
                if (state.spokenLanguage.pinned && state.activeEngine.kind == com.voicepad.app.transcription.EngineChoice.Kind.TRANSDUCER) {
                    Text(
                        "The active model is ${state.activeEngine.shortName}, which has no language setting: " +
                            "this only takes effect with SenseVoice or Whisper.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Stable language detection", "language detection", "sentence")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Stable language detection")
                        Text(
                            "Hold the detected language for the whole sentence instead of re-deciding as you speak. " +
                                "Stops a single English-sounding word from flipping a Mandarin sentence to the English model. " +
                                "Auto models only.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.stableLanguage, onCheckedChange = controller::setStableLanguage)
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(16.dp))
            }
            if (matches(query, "Fast live preview", "preview", "power")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Fast live preview")
                        Text(
                            "Show a quicker preview while speaking and refine it once you pause. " +
                                "Uses less power during long recordings. Auto models only.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.quickPreview, onCheckedChange = controller::setQuickPreview)
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(16.dp))
            }
            // Where the keyboard role is missing, say so in the same place the other
            // device settings live, rather than in a toast nobody reads twice.
            if (!state.keyboardSupport.showsKeyboard) {
                if (query.isBlank()) {
                    Spacer(Modifier.height(16.dp))
                }
                if (matches(query, "Type as a keyboard", "type as keyboard", "keyboard", "hid", "bluetooth")) {
                    KeyboardUnavailableSection(state.keyboardSupport)
                }
            }
            if (matches(query, "Microphone", "microphone", "mic", "input", "headset")) {
                MicrophoneSection(state, onSelect = controller::setInputDevice)
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Microphone tuning", "tuning", "capture", "near field", "background voices", "announcements", "tv", "room", "whisper turbo")) {
                Column {
                    Text("Microphone tuning")
                    Text(
                        "Near field: close speech with the phone's noise-suppressing mic. " +
                            "Background: the whole room, evened loudness, Whisper turbo. " +
                            "Speaker announcements: a distant loudspeaker or PA, camcorder mic tuning, Whisper turbo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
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
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Separate speakers", "speaker", "diarization", "voices")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Separate speakers")
                        Text(
                            "Tell voices apart in notes, like conversation mode does: when a second person talks, " +
                                "the note is split into paragraphs labelled Speaker 1, Speaker 2… A note with one voice " +
                                "stays as it is. Uses the ${com.voicepad.app.conversation.SpeakerEmbedder.SIZE_LABEL} voice " +
                                "model (downloads once, runs on the phone). Applies from the next note; re-transcribe an " +
                                "older note to separate it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.separateSpeakers) state.speakerModelStatus?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.separateSpeakers, onCheckedChange = controller::setSeparateSpeakers)
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Caption view", "caption", "captions", "subtitles", "oled", "refresh rate", "size")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Caption view")
                        Text(
                            "While recording, show what's being said as large live captions, like conversation mode " +
                                "but without translation: the newest words big and bright, earlier ones smaller above. " +
                                "For reading speech, e.g. if you're hard of hearing. With Separate speakers on, each " +
                                "speaker gets their own colour. Also in the \u22ee menu. The CC button in the top bar " +
                                "opens the black OLED field.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.captionView, onCheckedChange = controller::setCaptionView)
                }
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
                        "Aa \u2014 how captions look",
                        fontSize = state.captionTextSize.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(10.dp))
                    if (state.captionView) {
                        Text(
                            "Screen refresh: ${state.captionHz} Hz",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        androidx.compose.material3.Slider(
                            value = state.captionHz.toFloat(),
                            onValueChange = { controller.setCaptionHz(it.toInt()) },
                            valueRange = RecordingController.CAPTION_HZ.first.toFloat()..RecordingController.CAPTION_HZ.last.toFloat(),
                            steps = (RecordingController.CAPTION_HZ.last - RecordingController.CAPTION_HZ.first) / 5 - 1,
                        )
                        Text(
                            "How often the OLED captions redraw, and how fast the screen may run while they do. " +
                                "Lower asks the display for fewer frames; screens with variable refresh can then slow " +
                                "to match and save battery. Below ~15 Hz the ripple steps instead of flowing \u2014 " +
                                "that is the trade.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (query.isBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
            }
            if (matches(query, "Automatic clean-up", "cleanup", "delete", "compress", "auto delete", "storage")) {
                AutoCleanupSection(state, controller)
            }
            if (query.isBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
            }
            if (matches(query, "Translate to English automatically", "translate", "translation", "english", "pinyin")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Translate to English automatically")
                        Text(
                            "Detects the spoken language (e.g. Mandarin, French, Spanish) and shows the English " +
                                "translation, plus pinyin for Mandarin. Runs on the phone; each language's " +
                                "translation pack (~30 MB) downloads once.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.autoTranslate, onCheckedChange = controller::setAutoTranslate)
                }
            }
            if (query.isBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
            }
            if (matches(query, "Conversation mode when unfolded", "unfold", "foldable", "two-way")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Conversation mode when unfolded")
                        Text(
                            "On a foldable phone, unfolding it opens conversation mode (live two-way " +
                                "translation in big text); folding it again goes back to notes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = openOnUnfold, onCheckedChange = onOpenOnUnfoldChange)
                }
            }
            if (query.isBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
            }
            if (matches(query, "Dictionaries", "dictionary", "dictionaries", "vocabulary", "correction", "words")) {
                DictionariesSection(controller.dictionaries)
            }
            if (query.isBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
            }
            if (matches(query, "Transcription model", "transcription model", "engine", "model", "auto western", "auto asian", "universal", "lightweight", "background", "parakeet", "sensevoice", "whisper", "english", "model folder", "download")) {
                Text("Transcription model", style = MaterialTheme.typography.titleSmall)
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
                            Text(
                                "${feature.modelLine} · ${choice.approximateSize}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Text(
                    "Auto Western covers English and European languages; Auto EN ↔ Asian covers " +
                        "Mandarin, Cantonese, Japanese, Korean and English. Both pick the model per " +
                        "sentence. Universal 50 is Whisper Small or Turbo, and Lightweight English is " +
                        "Parakeet v2 or Whisper Tiny. " +
                        "Models run entirely on the device and are downloaded once on first use. " +
                        "Recording starts immediately; text catches up once the model is ready.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                ModelFolderSection()
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                when (val status = state.engineStatus) {
                    EngineStatus.Idle -> Text("Model not loaded")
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
            if (query.isBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
            }
            if (matches(query, "Final pass", "final pass", "punctuation", "capitalization", "cleanup")) {
                FinalPassSection(controller.finalPass)
            }
            if (query.isBlank()) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
            }
            if (matches(query, "Keep the on-device LLM loaded", "llm", "rewrite", "on-device model")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Keep the on-device LLM loaded")
                        Text(
                            "A tiny on-device model rewrites text with your two prompts: the laptop-mode buttons " +
                                "and \"Auto send after LLM prompt\". Off, it loads only when a rewrite is asked for. " +
                                "Runs alongside the speech model; the picker recommends a size for this phone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.llmEnabled, onCheckedChange = controller::setLlmEnabled)
                }
            }
            if (matches(query, "Auto send", "auto send", "send", "keyboard")) {
                Text("Auto send", style = MaterialTheme.typography.titleSmall)
                AutoSendChooser(state.autoSend, onSelect = controller::setAutoSend)
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Confirm sends by voice", "hum", "uh huh", "nope", "vocal", "confirm")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Confirm sends by voice")
                        Text(
                            "After a recording finishes, wait a moment: say \u201cuh huh\u201d (a hum) to send it, " +
                                "\u201cnope\u201d or \u201cno\u201d to open it for editing, or nothing to leave it. " +
                                "Replaces auto-send while on.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.confirmSendsByVoice, onCheckedChange = controller::setConfirmSendsByVoice)
                }
            }
            if (matches(query, "Detect hum during speech", "hum", "snip", "cut", "speech", "vocal")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Detect hum during speech")
                        Text(
                            "A hum while recording cuts the note there and sends it at once, " +
                                "instead of waiting for the silence split.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.detectDuringSpeech, onCheckedChange = controller::setDetectDuringSpeech)
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Debug", "debug", "debug log", "log", "crash")) {
                Text("Debug", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Save debug log")
                        Text(
                            "Writes everything the app logs and toasts to a file on this device. " +
                                "Off by default; turn it on to capture a crash, then copy it below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.debugLogEnabled, onCheckedChange = controller::setDebugLog)
                }
                TextButton(onClick = {
                    val log = DebugLog.read()
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("VoicePad debug log", log))
                    Quiet.toast(context, if (log.isBlank()) "Debug log is empty" else "Debug log copied")
                }) {
                    Text("Copy debug log")
                }
            }
            if (query.isBlank()) {
                Spacer(Modifier.height(12.dp))
            }
            if (matches(query, "Type into this device", "shizuku", "inject", "focused field", "floating", "type")) {
                Text("Type into this device", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Shizuku typing")
                        Text(
                            state.shizukuStatus.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = state.shizukuTyping, onCheckedChange = controller::setShizukuTyping)
                }
                if (state.shizukuStatus == ShizukuStatus.NO_PERMISSION) {
                    TextButton(onClick = controller::requestShizukuPermission) {
                        Text("Grant Shizuku permission")
                    }
                } else if (state.shizukuStatus == ShizukuStatus.NOT_RUNNING) {
                    TextButton(onClick = controller::refreshShizuku) {
                        Text("Check again")
                    }
                }
            }
            if (state.llmEnabled && matches(query, "prompt", "prompts", "rewrite", "llm", "model", "qwen", "gemma", "lfm")) {
                Text("Prompts", style = MaterialTheme.typography.titleSmall)
                PromptSlots(controller, state)
                Text("Model", style = MaterialTheme.typography.titleSmall)
                LlmChoice.entries.forEach { choice ->
                    val advice = controller.llmAdvice(choice)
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
                        Column {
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
                            Text(
                                "${choice.approximateSize} · ${advice.reason}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                choice.explainer,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                when (val status = state.llmStatus) {
                    LlmStatus.Idle -> Text("Model not loaded")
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
            Spacer(Modifier.height(32.dp))
        }
    }
}

/** Lists connected microphones, shows which one is live, and lets you pick one. */
/**
 * The keyboard feature this device cannot do, explained in full: what it is, why it
 * isn't here, and whether anything could change that. Shown only where the
 * Bluetooth stack has no HID Device profile to offer.
 */
@Composable
private fun KeyboardUnavailableSection(support: com.voicepad.app.transmit.KeyboardSupport) {
    Column {
        Text("Type as a keyboard", style = MaterialTheme.typography.titleSmall)
        Text(
            "Not available on this device",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
        Text(
            support.explanation(Build.MODEL, Build.VERSION.RELEASE).orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MicrophoneSection(state: RecordingController.UiState, onSelect: (String?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val selected = state.selectedInputKey
    val selectedDevice = state.inputDevices.firstOrNull { it.key == selected }

    Text("Microphone", style = MaterialTheme.typography.titleSmall)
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
    Text("Model folder", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
    Text(
        when {
            state.unavailable -> "VoicePad can no longer reach the chosen folder (it may have been moved or deleted). Choose it again."
            state.folderName != null -> "Models, voices and translation packs are also kept in \u201c${state.folderName}\u201d. After reinstalling " +
                "VoicePad, choose the same folder and they're copied back instead of downloaded."
            else -> "Models, voices and translation packs are downloaded into VoicePad's own storage, which Android deletes " +
                "when the app is uninstalled. Choose a folder (e.g. in Download) to keep a copy there: a reinstall then " +
                "restores them from it in seconds instead of downloading them again."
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
}

/** "Tap a note to": any long-press menu action, or nothing. */
@Composable
private fun NoteTapSetting(current: NoteTapAction, onSelect: (NoteTapAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Tap a note to")
            Text(
                "Long-press still opens the full menu, and double-tap types the note while a keyboard is connected.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
