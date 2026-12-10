package com.voicepad.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voicepad.app.RecordingController
import com.voicepad.app.transmit.KeyboardSend
import com.voicepad.app.transmit.KeyboardSendTimer
import kotlinx.coroutines.delay

/** Sentinel for the "Custom\u2026" entry in the timer menu (never a real preset). */
private const val CUSTOM_TIMER = -1

/**
 * The keyboard-send interstitial: shows the raw transcription and the model's
 * rewrite side by side and sends the toggle's default when the timer runs out.
 * Tapping a button sends that version immediately. The rewrite button appears
 * only while rewriting is on; with it off, a "Transformed" preference sends
 * the transcription instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyboardSendSheet(controller: RecordingController, state: RecordingController.UiState) {
    val pending = state.pendingSend ?: return
    val total = state.keyboardSendTimerSeconds

    // Countdown: progress 0 -> 1 over [total] seconds, whole seconds left in the middle.
    var progress by remember { mutableFloatStateOf(0f) }
    var remaining by remember { mutableIntStateOf(total) }
    LaunchedEffect(pending, total) {
        progress = 0f
        remaining = total
        val deadline = System.currentTimeMillis() + total * 1000L
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) {
                progress = 1f
                remaining = 0
                break
            }
            progress = (1f - left / (total * 1000f)).coerceIn(0f, 1f)
            remaining = ((left + 999) / 1000).toInt()
            delay(50)
        }
    }

    ModalBottomSheet(
        onDismissRequest = controller::cancelKeyboardSend,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(
                "Typing to ${state.transmitHost ?: "the computer"}\u2026",
                style = MaterialTheme.typography.titleMedium,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Box {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(44.dp),
                    )
                    Text(
                        remaining.toString(),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                TimerPill(controller, state)
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            ) {
                SendChoice(
                    label = KeyboardSend.TRANSCRIBED.label,
                    icon = Icons.Default.Description,
                    subtitle = preview(pending.original),
                    accent = false,
                    dimmed = false,
                    onClick = { controller.chooseKeyboardSend(KeyboardSend.TRANSCRIBED) },
                    modifier = Modifier.weight(1f),
                )
                // No rewrite to offer while rewriting is off: the transcription
                // takes the whole row.
                if (state.rewriteEnabled) {
                    SendChoice(
                        label = KeyboardSend.TRANSFORMED.label,
                        icon = Icons.Default.AutoAwesome,
                        subtitle = when {
                            state.pendingRewrite != null -> preview(state.pendingRewrite)
                            state.pendingRewriteFailed -> "Unavailable"
                            else -> "Preparing\u2026"
                        },
                        accent = true,
                        dimmed = state.pendingRewriteFailed,
                        onClick = { controller.chooseKeyboardSend(KeyboardSend.TRANSFORMED) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // The timer sends the preference's version — but with rewriting off
            // a "Transformed" preference falls back to the transcription.
            val effectiveSend = if (!state.rewriteEnabled && state.keyboardSend == KeyboardSend.TRANSFORMED) {
                KeyboardSend.TRANSCRIBED
            } else {
                state.keyboardSend
            }
            Text(
                "You can also just wait \u2014 it sends ${effectiveSend.label.lowercase()} when the timer ends.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

/** First ~40 characters of [text], for the button subtitles. */
private fun preview(text: String?) = (text ?: "").take(40)

/** One of the two big send buttons: a clickable card with an icon and a preview line. */
@Composable
private fun SendChoice(
    label: String,
    icon: ImageVector,
    subtitle: String,
    accent: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = if (accent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val content = if (accent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = container,
        contentColor = content,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .alpha(if (dimmed) 0.5f else 1f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Column(Modifier.padding(start = 10.dp)) {
                Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The "3s" pill; drag up or long-press to pick a preset or type a custom timer. */
@Composable
private fun TimerPill(controller: RecordingController, state: RecordingController.UiState) {
    var showCustom by remember { mutableStateOf(false) }
    val options = remember { KeyboardSendTimer.PRESETS + CUSTOM_TIMER }
    DragUpMenu(
        title = "Send timer",
        options = options,
        selected = state.keyboardSendTimerSeconds,
        label = { if (it == CUSTOM_TIMER) "Custom\u2026" else "${it}s" },
        onSelect = { n ->
            if (n == CUSTOM_TIMER) showCustom = true else controller.setKeyboardSendTimerSeconds(n)
        },
        onTap = null,
        description = "Send timer: drag up or long-press to set how long the interstitial waits " +
            "(currently ${state.keyboardSendTimerSeconds}s)",
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Text(
                "${state.keyboardSendTimerSeconds}s",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
    if (showCustom) {
        CustomTimerDialog(
            current = state.keyboardSendTimerSeconds,
            onSet = { n ->
                controller.setKeyboardSendTimerSeconds(n)
                showCustom = false
            },
            onDismiss = { showCustom = false },
        )
    }
}

/**
 * Asks for a custom send timer in seconds. Invalid input is ignored: [onSet] is
 * only called with a parseable 1..30 value.
 */
@Composable
private fun CustomTimerDialog(current: Int, onSet: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(current.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send timer") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Seconds before it sends") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                text.toIntOrNull()?.takeIf { it in KeyboardSendTimer.RANGE }?.let(onSet)
            }) { Text("Set") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
