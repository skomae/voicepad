package com.voicepad.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voicepad.app.RecordingController
import com.voicepad.app.data.Note
import com.voicepad.app.data.PinBoard
import com.voicepad.app.tasks.TaskBacklog
import com.voicepad.app.tasks.TaskScanState
import com.voicepad.app.tasks.TaskSignals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What the pinned screen needs to show and steer the task reader. */
class TaskScanUi(
    val state: TaskScanState,
    val modelOn: Boolean,
    /** "Qwen3.5 2B · ready", "loading 40%", … */
    val modelLine: String,
    /** The scan-all-notes setting: on, the reader goes through every note on its own. */
    val readsAllNotes: Boolean,
    val threads: Int,
    val cores: Int,
    /** Other work competing for the phone right now, in words. */
    val alsoBusy: List<String>,
    val scanAll: () -> Unit,
    val stop: () -> Unit,
    /** Opens the live processor and memory view; null hides the link. */
    val openUnderTheHood: (() -> Unit)? = null,
    /** A note is recording right now (the microphone is capturing or paused). */
    val recording: Boolean = false,
    /** The recording is paused (the microphone is closed; the note is not ended). */
    val recordingPaused: Boolean = false,
    /** Pauses/resumes recording through the controller's existing pause path; null hides the toggle. */
    val toggleRecordingPause: (() -> Unit)? = null,
)

/** The backlog and the head of the queue, worked out off the main thread (the phrase match is regex-heavy). */
private class Outlook(val counts: TaskBacklog.Counts, val upNext: List<Pair<Note, String>>)

@Composable
private fun rememberOutlook(notes: List<Note>, scan: TaskScanUi): Outlook? {
    val includeUnpinned = PinBoard.suggestionsShown(scan.readsAllNotes, scan.state.manual)
    val outlook by produceState<Outlook?>(null, notes, includeUnpinned) {
        value = withContext(Dispatchers.Default) {
            val counts = TaskBacklog.counts(notes, RecordingController.MAX_AUTO_ATTEMPTS, System.currentTimeMillis())
            val upNext = TaskSignals.queue(notes, emptySet(), RecordingController.MAX_AUTO_ATTEMPTS, includeUnpinned)
                .filter { it.id != scan.state.currentNoteId }
                .take(5)
                .map { it to TaskSignals.reason(it.currentText) }
            Outlook(counts, upNext)
        }
    }
    return outlook
}

private fun countsLine(c: TaskBacklog.Counts) = "Today ${c.today} · Yesterday ${c.yesterday} · Older ${c.older}"

/**
 * One line at the top of the pinned screen: what the model is reading, or how
 * many notes it hasn't read yet by day, with "Scan all" to read them now. Tap
 * it to look behind the curtain.
 */
@Composable
fun TaskScanStrip(notes: List<Note>, scan: TaskScanUi, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val outlook = rememberOutlook(notes, scan)
    val colors = MaterialTheme.colorScheme
    val s = scan.state
    val left = outlook?.counts?.total ?: 0
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                s.running -> Sparkle()
                s.paused != null -> Icon(Icons.Default.PauseCircle, null, tint = colors.outline, modifier = Modifier.size(20.dp))
                left == 0 && outlook != null -> Icon(Icons.Default.CheckCircle, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                else -> Icon(Icons.Default.AutoAwesome, null, tint = colors.tertiary, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    when {
                        !scan.modelOn -> "On-device model is off"
                        s.running -> "Reading “${s.currentTitle}”"
                        s.paused != null -> "Task reading paused"
                        outlook == null -> "Counting notes…"
                        left == 0 -> "Every note has been read for tasks"
                        else -> "$left ${if (left == 1) "note" else "notes"} not read for tasks yet"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        !scan.modelOn -> "Turn it on in Settings to find tasks in notes."
                        s.running && outlook != null -> "${s.readThisRun} read · $left left · ${countsLine(outlook.counts)}"
                        s.paused != null -> s.paused
                        outlook != null && left > 0 -> countsLine(outlook.counts)
                        else -> "Tap to see what the model is doing"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                !scan.modelOn -> {}
                s.manual -> TextButton(onClick = scan.stop) { Text("Stop") }
                left > 0 && !s.running -> FilledTonalButton(onClick = scan.scanAll) { Text("Scan all") }
                else -> Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight, "What the model is doing",
                    tint = colors.outline, modifier = Modifier.padding(end = 6.dp),
                )
            }
        }
    }
}

/** A sparkle that breathes while the model works. */
@Composable
private fun Sparkle() {
    val glow by rememberInfiniteTransition(label = "sparkle").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
        label = "glow",
    )
    Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(20.dp).alpha(glow))
}

/**
 * Behind the curtain: the note being read and why it was picked, what's next,
 * what was just read and how long it took, how much is left by day, and what
 * is competing for the phone, so a slow phone has a reason you can see.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskActivitySheet(notes: List<Note>, scan: TaskScanUi, onDismiss: () -> Unit) {
    val outlook = rememberOutlook(notes, scan)
    val colors = MaterialTheme.colorScheme
    val s = scan.state
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.running) {
        while (s.running) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("What the model is doing", style = MaterialTheme.typography.titleLarge)

            // ---- Recording pause/resume ----
            scan.toggleRecordingPause?.let { toggle ->
                val paused = scan.recording && scan.recordingPaused
                Button(
                    onClick = toggle,
                    enabled = scan.recording,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        if (scan.recording && !paused) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            !scan.recording -> "Not recording"
                            paused -> "Resume recording"
                            else -> "Pause recording"
                        },
                    )
                }
                if (scan.recording) {
                    Body(
                        if (paused) "Paused: the microphone is closed and the note is waiting. Resume to pick up where you left off."
                        else "Pauses the microphone without ending the note. What was just said is still transcribed.",
                    )
                }
            }

            // ---- Now ----
            Section("Now") {
                when {
                    !scan.modelOn -> Body("The on-device model is off, so no note is being read. Turn it on in Settings.")
                    s.running -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Sparkle()
                            Spacer(Modifier.width(8.dp))
                            Text("“${s.currentTitle}”", style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        val secs = ((now - (s.startedAt ?: now)) / 1000).coerceAtLeast(0)
                        Body("Picked because it ${s.currentReason} · ${secs} s so far" + (s.averageMillis?.let { " (usually %.1f s)".format(it / 1000.0) } ?: ""))
                        if (s.manual) Body("Scanning every note once. ${s.readThisRun} read so far.")
                    }
                    s.paused != null -> Body(s.paused)
                    else -> Body("Idle. Nothing is being read right now.")
                }
            }

            // ---- Why it may be slow ----
            Section("Why your phone may feel slow") {
                Body(scan.modelLine)
                Body(
                    "Each model gets ${scan.threads} of the phone's ${scan.cores} cores and runs at low priority, " +
                        "so a tap always wins. The model reads one note at a time.",
                )
                if (scan.alsoBusy.isEmpty()) {
                    Body("Nothing else is busy right now.")
                } else {
                    scan.alsoBusy.forEach { Body("• $it") }
                }
                scan.openUnderTheHood?.let { open ->
                    TextButton(onClick = open, modifier = Modifier.padding(start = 0.dp)) { Text("Processor and memory, live ›") }
                }
            }

            // ---- Backlog ----
            Section("Not read yet") {
                if (outlook == null) {
                    Body("Counting…")
                } else {
                    val c = outlook.counts
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Tile("today", c.today.toString(), Modifier.weight(1f))
                        Tile("yesterday", c.yesterday.toString(), Modifier.weight(1f))
                        Tile("older", c.older.toString(), Modifier.weight(1f))
                    }
                    if (c.tooShort > 0) Body("${c.tooShort} more are too short to hold a task (“Yeah.”) and are skipped.")
                    if (!scan.readsAllNotes) {
                        Body("On its own, the model only reads pinned notes. Scan all reads every note once, in the same order.")
                    }
                }
                Body(
                    "Order: notes that say “remind me”, “appointment” or 提醒 first, then ones naming a meeting or the calendar, " +
                        "then ones with an action or a day (“call”, “tomorrow”), then the newest.",
                )
            }

            // ---- Up next ----
            val upNext = outlook?.upNext.orEmpty()
            AnimatedVisibility(upNext.isNotEmpty()) {
                Section("Up next") {
                    upNext.forEach { (note, reason) -> Line(PinBoard.title(note, maxWords = 8), reason) }
                }
            }

            // ---- Just read ----
            if (s.recent.isNotEmpty()) {
                Section("Just read") {
                    s.recent.forEach { r ->
                        Line(
                            r.title,
                            when {
                                r.failed -> "couldn't read it"
                                r.found == 0 -> "nothing to do"
                                r.found == 1 -> "found 1 task"
                                else -> "found ${r.found} tasks"
                            } + " · %.1f s".format(r.millis / 1000.0),
                        )
                    }
                }
            }

            HorizontalDivider()
            if (scan.modelOn) {
                if (s.manual) {
                    OutlinedButton(onClick = scan.stop, modifier = Modifier.fillMaxWidth()) { Text("Stop after this note") }
                } else {
                    FilledTonalButton(
                        onClick = scan.scanAll,
                        enabled = (outlook?.counts?.total ?: 0) > 0,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Scan all notes now")
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(2.dp))
        content()
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Line(title: String, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(
            detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            maxLines = 1,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}
