package com.voicepad.app.ui

import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.voicepad.app.RecordingController
import kotlinx.coroutines.delay
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.IconButton

@Composable
fun RecordBar(controller: RecordingController, state: RecordingController.UiState, compact: Boolean = false) {
    // Wider than tall (a handheld on its side, a tablet on a stand): there is room across,
    // not up and down, so the bar becomes one strip instead of three stacked rows.
    val configuration = LocalConfiguration.current
    val wide = configuration.screenWidthDp > configuration.screenHeightDp
    // Small windows: smaller button and less spacing.
    val button = when {
        wide -> 54.dp
        compact -> 64.dp
        else -> 80.dp
    }
    val inner = when {
        wide -> 42.dp
        compact -> 52.dp
        else -> 64.dp
    }
    var level by remember { mutableFloatStateOf(0f) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(state.isRecording) {
        while (state.isRecording) {
            level = controller.level
            now = System.currentTimeMillis()
            delay(50)
        }
        level = 0f
    }

    Surface(tonalElevation = 3.dp) {
        if (wide) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                state.errorMessage?.let { message ->
                    ErrorLine(message) { controller.dismissError() }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    RecordButton(controller, state, level, button, inner)
                    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ElapsedText(state, now)
                        LevelMeter(if (state.isRecording) level else 0f, Modifier.padding(top = 2.dp))
                    }
                    Text(
                        statusText(state, terse = true),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (state.isRecording) recordingColor(state) else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    SplitButton(controller, state, Modifier)
                }
            }
        } else {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = if (compact) 6.dp else 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                state.errorMessage?.let { message ->
                    ErrorLine(message) { controller.dismissError() }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp),
                ) {
                    Column(Modifier.width(72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ElapsedText(state, now)
                        LevelMeter(if (state.isRecording) level else 0f, Modifier.padding(top = 4.dp))
                    }
                    RecordButton(controller, state, level, button, inner)
                    // Split: tap for a new note now; drag up or long-press for auto-split.
                    // Sits on the same baseline as the level meter, so the scissors and the
                    // bars read as one row of controls either side of the button.
                    SplitButton(
                        controller,
                        state,
                        Modifier.align(Alignment.Bottom).offset(y = if (compact) 4.dp else 6.dp),
                    )
                }
                Text(
                    statusText(state, terse = compact),
                    style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                    color = if (state.isRecording) recordingColor(state) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (compact) 2.dp else 6.dp, start = 12.dp, end = 12.dp),
                )
            }
        }
    }
}

/** Recording state and its badges in one line; [terse] drops the tap hints. */
private fun statusText(state: RecordingController.UiState, terse: Boolean): String {
    val auto = state.autoSplit.badge
    val recording = if (state.keyboardMode) "Recording \u2192 keyboard" else "Recording"
    return when {
        state.isRecording && terse ->
            recording + (if (auto != null) " · $auto auto" else "") +
                (if (state.backgroundVoices) " · bg voices" else "")
        state.isRecording ->
            recording + (if (state.backgroundVoices) " · background voices" else "") +
                (if (auto != null) " · auto-split $auto" else "") + " — tap ■ to stop"
        terse -> "Not recording"
        else -> "Not recording — tap ● to start"
    }
}

@Composable
private fun ElapsedText(state: RecordingController.UiState, now: Long) {
    val started = state.startedAt
    Text(
        if (state.isRecording && started != null) {
            DateUtils.formatElapsedTime(((now - started) / 1000).coerceAtLeast(0))
        } else {
            "--:--"
        },
        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
        color = if (state.isRecording) recordingColor(state) else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ErrorLine(message: String, onDismiss: () -> Unit) {
    Text(
        message,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clickable { onDismiss() },
    )
}

/** The round record/stop button, with the ring that moves with the voice while recording. */
@Composable
private fun RecordButton(
    controller: RecordingController,
    state: RecordingController.UiState,
    level: Float,
    button: Dp,
    inner: Dp,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(button)
            .semantics { contentDescription = if (state.isRecording) "Stop recording" else "Start recording" }
            .clip(CircleShape)
            .clickable { controller.toggle() },
    ) {
        if (state.isRecording) {
            Box(
                Modifier
                    .size(button)
                    .scale(1f + level * 0.3f)
                    .background(recordingColor(state).copy(alpha = 0.22f), CircleShape)
            )
            Box(Modifier.size(inner).background(recordingColor(state), CircleShape))
            Box(Modifier.size(inner * 0.38f).background(Color.White, RoundedCornerShape(5.dp)))
        } else {
            // Idle looks clearly different: an outlined ring with a red dot, like a camera.
            Box(Modifier.size(inner).border(4.dp, MaterialTheme.colorScheme.outline, CircleShape))
            Box(Modifier.size(inner * 0.7f).background(recordingColor(state), CircleShape))
        }
    }
}

val RecordingRed = Color(0xFFD32F2F)

/** Recording in keyboard mode: what's said goes to a computer, so it gets its own colour. */
val KeyboardBlue = Color(0xFF1565C0)

/** The colour of "recording now": red, or blue in keyboard mode. */
fun recordingColor(state: RecordingController.UiState): Color = if (state.keyboardMode) KeyboardBlue else RecordingRed

/** A red dot that pulses, for "recording now". */
@Composable
fun PulsingDot(modifier: Modifier = Modifier, color: Color = RecordingRed, size: androidx.compose.ui.unit.Dp = 10.dp) {
    val alpha by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "pulse-alpha",
    )
    Box(modifier.size(size).background(color.copy(alpha = alpha), CircleShape))
}

@Composable
private fun LevelMeter(level: Float, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(7) { i ->
            val active = level > i / 7f
            Box(
                Modifier
                    .width(4.dp)
                    .height((8 + minOf(i, 6 - i) * 6).dp)
                    .background(
                        if (active) Color(0xFFE53935) else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                        RoundedCornerShape(2.dp),
                    )
            )
        }
    }
}
