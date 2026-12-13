package com.voicepad.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voicepad.app.data.ExtractionStatus
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteTask
import com.voicepad.app.data.NoteTasks
import com.voicepad.app.data.TaskKind
import kotlinx.coroutines.delay
import java.util.Calendar

/** What a pinned card can do with the tasks the model found in it. */
class TaskActions(
    val find: (noteId: String) -> Unit,
    val setDone: (noteId: String, taskId: String, done: Boolean) -> Unit,
    val dismiss: (noteId: String, taskId: String) -> Unit,
    val setReminder: (noteId: String, task: NoteTask, at: Long?) -> Unit,
)

/** Most task rows on one card; the rest are counted. */
private const val MAX_ROWS = 5

/**
 * The to-dos, reminders and events found in [note], under its text on a pinned
 * card. Nothing happens on its own: an event goes to your calendar app, and a
 * reminder is set, only when you tap it.
 */
@Composable
fun PinnedTaskList(note: Note, actions: TaskActions) {
    val extraction = note.extraction ?: return
    val colors = MaterialTheme.colorScheme
    val items = NoteTasks.visible(extraction.items)
    val reading = extraction.status == ExtractionStatus.PENDING
    if (items.isEmpty() && !reading) return
    // Tasks already there when the card first drew just show; ones the model
    // finds while you watch slide in one after another, so a finished read
    // feels like the note answering rather than the list jumping.
    val seen = remember(note.id) { items.map { it.id }.toSet() }
    Column(Modifier.padding(top = 6.dp, end = 4.dp).animateContentSize()) {
        AnimatedVisibility(visible = reading, enter = fadeIn(), exit = fadeOut() + shrinkVertically()) {
            ReadingHint()
        }
        items.take(MAX_ROWS).forEachIndexed { index, task ->
            key(task.id) {
                if (task.id in seen) {
                    TaskRow(note, task, actions)
                } else {
                    val shown = remember { MutableTransitionState(false) }
                    LaunchedEffect(Unit) {
                        delay(index * 90L)
                        shown.targetState = true
                    }
                    AnimatedVisibility(
                        visibleState = shown,
                        enter = fadeIn(tween(320)) + expandVertically(tween(320)) + slideInHorizontally(tween(320)) { -it / 8 },
                    ) { TaskRow(note, task, actions) }
                }
            }
        }
        if (items.size > MAX_ROWS) {
            Text(
                "+${items.size - MAX_ROWS} more",
                style = MaterialTheme.typography.labelSmall,
                color = colors.outline,
                modifier = Modifier.padding(start = 30.dp, top = 2.dp),
            )
        }
    }
}

/** A sparkle and a soft shimmer across the words while the model reads the note. */
@Composable
private fun ReadingHint() {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "reading")
    val sweep by transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
        label = "sweep",
    )
    val glow by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "glow",
    )
    val brush = Brush.linearGradient(
        colors = listOf(colors.outline, colors.tertiary, colors.outline),
        start = Offset(sweep * 300f - 150f, 0f),
        end = Offset(sweep * 300f + 150f, 0f),
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 2.dp)) {
        Icon(
            Icons.Default.AutoAwesome, null,
            tint = colors.tertiary,
            modifier = Modifier.padding(end = 4.dp).size(14.dp).alpha(glow),
        )
        Text(
            "Reading your note…",
            style = MaterialTheme.typography.labelSmall.copy(brush = brush),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskRow(note: Note, task: NoteTask, actions: TaskActions) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val remind = { pickReminder(context, task) { at -> actions.setReminder(note.id, task, at) } }
    val calendar = { addToCalendar(context, task, note.currentText) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().combinedClickable(
                onClick = { actions.setDone(note.id, task.id, !task.done) },
                onLongClick = { menu = true },
            ),
        ) {
            Icon(
                if (task.done) Icons.Default.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                if (task.done) "Mark not done" else "Mark done",
                tint = if (task.done) colors.primary else colors.outline,
                modifier = Modifier.padding(end = 6.dp).size(20.dp),
            )
            Column(Modifier.weight(1f).padding(vertical = 3.dp)) {
                Text(
                    task.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (task.done) colors.outline else colors.onSurface,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                subtitle(context, task)?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!task.done) when (task.kind) {
                TaskKind.EVENT -> IconButton(onClick = calendar, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Event, "Add to calendar", tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                TaskKind.REMINDER -> IconButton(
                    onClick = { if (task.reminderAt != null) actions.setReminder(note.id, task, null) else remind() },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        if (task.reminderAt != null) Icons.Default.NotificationsActive else Icons.Default.Notifications,
                        if (task.reminderAt != null) "Cancel reminder" else "Set reminder",
                        tint = if (task.reminderAt != null) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                TaskKind.TODO -> {}
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text("Add to calendar") },
                leadingIcon = { Icon(Icons.Default.Event, null) },
                onClick = { menu = false; calendar() },
            )
            DropdownMenuItem(
                text = { Text(if (task.reminderAt != null) "Cancel reminder" else "Remind me…") },
                leadingIcon = { Icon(Icons.Default.Notifications, null) },
                onClick = {
                    menu = false
                    if (task.reminderAt != null) actions.setReminder(note.id, task, null) else remind()
                },
            )
            DropdownMenuItem(
                text = { Text("Hide") },
                leadingIcon = { Icon(Icons.Outlined.VisibilityOff, null) },
                onClick = { menu = false; actions.dismiss(note.id, task.id) },
            )
        }
    }
}

/** "Reminder · Tomorrow, 3:00 PM", or the words as said when they couldn't be read as a date. */
private fun subtitle(context: Context, task: NoteTask): String? {
    task.reminderAt?.let { return "Reminder set · " + format(context, it, true) }
    val time = task.at?.let { format(context, it, task.hasTime) } ?: task.whenPhrase
    return time?.let { if (task.kind == TaskKind.TODO) it else "${task.kind.label} · $it" }
}

private fun format(context: Context, at: Long, hasTime: Boolean): String {
    val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL or
        (if (hasTime) DateUtils.FORMAT_SHOW_TIME else 0)
    return DateUtils.formatDateTime(context, at, flags)
}

/** Opens your calendar app with the event filled in; you save it there (no calendar permission needed). */
private fun addToCalendar(context: Context, task: NoteTask, noteText: String) {
    val intent = Intent(Intent.ACTION_INSERT)
        .setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, task.text)
        .putExtra(CalendarContract.Events.DESCRIPTION, noteText)
    task.at?.let { at ->
        intent.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, at)
        if (task.hasTime) {
            intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, at + 60 * 60_000L)
        } else {
            intent.putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
        }
    }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No calendar app to add this to.", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Sets the reminder at the task's own time when it has one still ahead; otherwise
 * asks for a day and a time, starting from the task's day or an hour from now.
 */
private fun pickReminder(context: Context, task: NoteTask, onPicked: (Long) -> Unit) {
    val now = System.currentTimeMillis()
    val at = task.at
    if (at != null && task.hasTime && at > now) {
        onPicked(at)
        Toast.makeText(context, "Reminder set for ${format(context, at, true)}", Toast.LENGTH_SHORT).show()
        return
    }
    val start = Calendar.getInstance().apply {
        timeInMillis = if (at != null && at > now - DateUtils.DAY_IN_MILLIS) at else now + 60 * 60_000L
        if (at != null && !task.hasTime) set(Calendar.HOUR_OF_DAY, 9)
    }
    DatePickerDialog(context, { _, year, month, day ->
        TimePickerDialog(context, { _, hour, minute ->
            val picked = Calendar.getInstance().apply {
                set(year, month, day, hour, minute, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            if (picked <= System.currentTimeMillis()) {
                Toast.makeText(context, "That time has passed.", Toast.LENGTH_SHORT).show()
            } else {
                onPicked(picked)
            }
        }, start.get(Calendar.HOUR_OF_DAY), start.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show()
    }, start.get(Calendar.YEAR), start.get(Calendar.MONTH), start.get(Calendar.DAY_OF_MONTH)).show()
}
