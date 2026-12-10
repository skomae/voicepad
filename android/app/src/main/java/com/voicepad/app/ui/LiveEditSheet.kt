package com.voicepad.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voicepad.app.RecordingController
import com.voicepad.app.RecordingController.LiveEditOutcome
import com.voicepad.app.data.VoiceCursorBuffer
import kotlinx.coroutines.delay

/**
 * The words being transcribed, open for editing while you keep talking.
 * Settled words go in at the cursor (tinted the recording colour); the words
 * still being heard show underneath until they settle. Nothing is copied or
 * typed until you choose, and a swipe away never throws words away: it saves
 * them on a note the New note action began (see [RecordingController.UiState.liveEditIsNew])
 * and keeps the transcript, sending nothing, on any other live edit.
 * Shown while [RecordingController.UiState.liveEditNoteId] is set, so it comes
 * back after the activity is recreated.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveEditSheet(controller: RecordingController, state: RecordingController.UiState) {
    // Saved across a fold or rotation, so typed edits survive the activity being recreated.
    var buffer by rememberSaveable(stateSaver = BufferSaver) { mutableStateOf(VoiceCursorBuffer.start(state.liveEditCommitted)) }
    var field by remember { mutableStateOf(buffer.toField()) }
    var finished by remember { mutableStateOf(false) }
    // Still recording into this note: the mic can be closed and reopened from here.
    val recordingHere = state.liveEditNoteId != null && state.liveEditNoteId == state.recordingNoteId
    val listening = recordingHere && !state.micPaused
    val red = recordingColor(state)

    // Newly settled words go in at the cursor (or replace selected text, if said
    // after selecting it), but never in the middle of an input-method composition
    // (Chinese, Japanese): they wait for it to end.
    LaunchedEffect(state.liveEditCommitted, field.composition) {
        if (field.composition != null) return@LaunchedEffect
        val next = buffer.receive(state.liveEditCommitted)
        if (next != buffer) {
            buffer = next
            field = next.toField(highlight = red.copy(alpha = 0.18f))
        }
    }
    // The voice highlight fades after a moment.
    LaunchedEffect(buffer.lastInserted) {
        if (buffer.lastInserted == null) return@LaunchedEffect
        delay(1200)
        field = field.copy(annotatedString = AnnotatedString(field.text))
    }

    fun finish(outcome: LiveEditOutcome) {
        if (finished) return
        finished = true
        // Words still being heard go in too, so nothing said is left out.
        // Words still being heard count as settled: they go in at the cursor, or
        // replace a selection made before they were said.
        val final = if (outcome == LiveEditOutcome.CANCEL) buffer else buffer.receive(heardSoFar(state))
        controller.endLiveEdit(outcome, final.text)
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    ModalBottomSheet(
        // A swipe away (or Back) never throws words away. On a note the New note action began
        // that means keeping them, as Save does, with nothing sent; an ordinary live edit
        // keeps today's Cancel, which keeps the transcript and sends nothing either.
        onDismissRequest = {
            finish(if (state.liveEditIsNew) LiveEditOutcome.SAVE else LiveEditOutcome.CANCEL)
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { true }),
    ) {
        Column(Modifier.padding(horizontal = 20.dp).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Edit while recording", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (recordingHere) {
                    // Close the mic to edit without anything new coming in; open it to carry on.
                    FilledTonalIconToggleButton(
                        checked = listening,
                        onCheckedChange = { on -> controller.setMicPaused(!on) },
                        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                            checkedContainerColor = red.copy(alpha = 0.18f),
                            checkedContentColor = red,
                        ),
                    ) {
                        Icon(
                            if (listening) Icons.Default.Mic else Icons.Default.MicOff,
                            if (listening) "Turn the microphone off" else "Turn the microphone on",
                        )
                    }
                } else {
                    Icon(Icons.Default.MicOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        listening -> "Keep talking: new words go in at the cursor, or replace what you select"
                        recordingHere -> "Mic off: nothing new is transcribed. Tap the mic to carry on"
                        else -> "Recording stopped: finish your edits"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = field,
                onValueChange = { value ->
                    field = value
                    buffer = buffer.userEdited(value.text, value.selection.min, value.selection.max, heardSoFar(state).length)
                },
                colors = TextFieldDefaults.colors(cursorColor = red),
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).focusRequester(focus),
            )
            if (state.liveEditTail.isNotBlank()) {
                Text(
                    "Hearing: ${state.liveEditTail}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = FontStyle.Italic,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "Held: nothing is copied or typed until you choose.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 24.dp)) {
                // Ordinary edits keep their words on Cancel. A note the New note action began
                // is thrown away by it (and says so with a toast), so the button says so too.
                TextButton(
                    onClick = { finish(LiveEditOutcome.CANCEL) },
                    colors = if (state.liveEditIsNew) {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
                ) {
                    Text(if (state.liveEditIsNew) "Discard" else "Cancel")
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { finish(LiveEditOutcome.SAVE) }) { Text("Save") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { finish(LiveEditOutcome.SAVE_AND_SEND) }) { Text("Save & send") }
            }
        }
    }
}

/** The transcript so far, settled words and the ones still being heard. */
private fun heardSoFar(state: RecordingController.UiState): String {
    val tail = state.liveEditTail.trim()
    val committed = state.liveEditCommitted
    return when {
        tail.isEmpty() -> committed
        committed.isEmpty() || committed.last().isWhitespace() -> committed + tail
        else -> "$committed $tail"
    }
}

private val BufferSaver = listSaver<VoiceCursorBuffer, Any>(
    save = { listOf(it.text, it.selectionStart, it.selectionEnd, it.consumed, it.heardAtSelection ?: -1, it.cursorBeforeSelection) },
    restore = {
        VoiceCursorBuffer(
            it[0] as String, it[1] as Int, it[2] as Int, null, it[3] as String,
            (it[4] as Int).takeIf { h -> h >= 0 }, it[5] as Int,
        )
    },
)

/** The buffer as a text field value, with the words that just came in by voice tinted. */
private fun VoiceCursorBuffer.toField(highlight: androidx.compose.ui.graphics.Color? = null): TextFieldValue {
    val inserted = lastInserted
    val annotated = if (highlight != null && inserted != null && inserted.last < text.length) {
        buildAnnotatedString {
            append(text)
            addStyle(SpanStyle(background = highlight), inserted.first, inserted.last + 1)
        }
    } else {
        AnnotatedString(text)
    }
    return TextFieldValue(annotated, TextRange(selectionStart, selectionEnd))
}
