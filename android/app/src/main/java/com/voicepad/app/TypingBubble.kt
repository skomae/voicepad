package com.voicepad.app

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.voicepad.app.transcription.DeviceRomanizer
import com.voicepad.app.ui.ThemeMode
import com.voicepad.app.ui.VoicePadTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A floating capsule drawn over other apps. Whether it shows is a setting
 * (Off / While recording / Always); while recording it shows the live text
 * and, when a translation is active, the translation beneath it, plus a bar
 * draining toward the next auto-split and two actions — cut now (split) and
 * stop; holding the cut and dragging picks the split-silence seconds. When
 * recording stops, Always keeps a small "tap to record" pill; While recording
 * removes the capsule. Tap the text to return to the app in its live editor;
 * drag the grip to move it. A Large size draws it wider, with bigger text and
 * more lines. Needs "Display over other apps".
 */
object TypingBubble {

    /**
     * Intent extra that asks VoicePad to open straight into the live editor for
     * the note being recorded (see [openApp]). MainActivity consumes it; when
     * nothing is recording it's a no-op and the app just opens as usual.
     */
    const val EXTRA_OPEN_LIVE_EDIT = "com.voicepad.app.extra.OPEN_LIVE_EDIT"

    /** What the bubble shows, pushed by the controller a few times a second. */
    data class Ui(
        val recording: Boolean = false,
        val text: String = "",
        /**
         * The translation of [text], shown as a second, smaller line under it;
         * null/blank when there is none to show. Conversation mode's translation
         * of the live turn, and — in note recording — the live translation when
         * auto-translate is on and it differs from [text].
         */
        val translation: String? = null,
        /** Annotate the text's Chinese characters with inline pinyin, e.g. 汉hàn. */
        val pinyin: Boolean = false,
        /** The Large widget size: wider, bigger text, more lines (see [BubbleLook]). */
        val large: Boolean = false,
        /** 1 = the split wait just started, 0 = it's due now; null = no timer running. */
        val splitWait: Float? = null,
        val level: Float = 0f,
        /** Current custom silence seconds — the starting point for the drag-to-set. */
        val splitSeconds: Int = 3,
        /** A Bluetooth keyboard is connected and receiving the typing. */
        val bluetoothConnected: Boolean = false,
        /** Shizuku is ready, so text types into this device's focused field. */
        val shizukuReady: Boolean = false,
        /** The note waiting for a vocal hum, while the confirm gate is armed. */
        val confirmingText: String? = null,
        /** Remaining fraction of the confirm window (1 = just armed, 0 = due). */
        val confirmWait: Float? = null,
        /** No audio is arriving while recording (the microphone stopped delivering). */
        val noAudio: Boolean = false,
    )

    private val _ui = MutableStateFlow(Ui())
    private var view: View? = null
    private var manager: WindowManager? = null
    private var owner: OverlayLifecycleOwner? = null

    private var onCut: () -> Unit = {}
    private var onStop: () -> Unit = {}
    private var onStart: () -> Unit = {}
    private var onSetSeconds: (Int) -> Unit = {}
    private var onToggleBluetooth: () -> Unit = {}
    private var onConfirm: () -> Unit = {}

    val isShowing: Boolean get() = view != null

    fun show(
        context: Context,
        onCut: () -> Unit,
        onStop: () -> Unit,
        onStart: () -> Unit,
        onSetSeconds: (Int) -> Unit,
        onToggleBluetooth: () -> Unit = {},
        onConfirm: () -> Unit = {},
    ) {
        if (view != null) return
        this.onCut = onCut
        this.onStop = onStop
        this.onStart = onStart
        this.onSetSeconds = onSetSeconds
        this.onToggleBluetooth = onToggleBluetooth
        this.onConfirm = onConfirm
        val app = context.applicationContext
        val lifecycleOwner = OverlayLifecycleOwner().apply { start() }
        owner = lifecycleOwner
        val compose = ComposeView(app).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                VoicePadTheme(ThemeMode.DARK) {
                    val ui by _ui.collectAsState()
                    Bubble(ui)
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            // Below the status bar (the top-bar items), clear of the edge.
            val statusBarHeight = app.resources.getIdentifier("status_bar_height", "dimen", "android")
                .let { if (it > 0) app.resources.getDimensionPixelSize(it) else 0 }
            y = statusBarHeight + (12 * app.resources.displayMetrics.density).toInt()
        }
        val wm = app.getSystemService(WindowManager::class.java)
        wm.addView(compose, params)
        manager = wm
        view = compose
    }

    /** Pushes the latest state into the bubble. */
    fun update(
        recording: Boolean,
        text: String,
        translation: String? = null,
        pinyin: Boolean = false,
        large: Boolean = false,
        splitWait: Float?,
        level: Float,
        splitSeconds: Int,
        bluetoothConnected: Boolean = false,
        shizukuReady: Boolean = false,
        confirmingText: String? = null,
        confirmWait: Float? = null,
        noAudio: Boolean = false,
    ) {
        _ui.value = Ui(
            recording = recording,
            text = text,
            translation = translation,
            pinyin = pinyin,
            large = large,
            splitWait = splitWait,
            level = level.coerceIn(0f, 1f),
            splitSeconds = splitSeconds,
            bluetoothConnected = bluetoothConnected,
            shizukuReady = shizukuReady,
            confirmingText = confirmingText,
            confirmWait = confirmWait,
            noAudio = noAudio,
        )
    }

    fun cut() = onCut()
    fun stop() = onStop()
    fun start() = onStart()
    fun setSeconds(seconds: Int) = onSetSeconds(seconds)
    fun toggleBluetooth() = onToggleBluetooth()
    /** Confirms the note waiting at the confirm gate, as a hum would. */
    fun confirm() = onConfirm()

    /** Drags the bubble by the given pixel delta, clamped to the screen. */
    fun move(dx: Float, dy: Float) {
        val v = view ?: return
        val m = manager ?: return
        val p = v.layoutParams as? WindowManager.LayoutParams ?: return
        val metrics = v.context.resources.displayMetrics
        // CENTER_HORIZONTAL gravity: x is measured from the screen centre, so
        // the free range is ±half the remaining width (negative = left of centre).
        val halfX = (metrics.widthPixels - v.width) / 2
        val maxY = (metrics.heightPixels - v.height).coerceAtLeast(0)
        p.x = (p.x + dx.toInt()).coerceIn(-halfX, halfX)
        // Gravity.TOP measures y from the top edge, so a downward drag
        // (positive dy) increases y; clamping keeps it grabbable.
        p.y = (p.y + dy.toInt()).coerceIn(0, maxY)
        runCatching { m.updateViewLayout(v, p) }
    }

    /**
     * Brings VoicePad back to the front. With [intoLiveEdit] the app opens
     * straight into the live editor of the note being recorded; MainActivity
     * only acts on it while a recording runs (`beginLiveEdit` decides), so the
     * bubble can set it without knowing the controller's state.
     */
    fun openApp(intoLiveEdit: Boolean = false) {
        val ctx = view?.context ?: return
        val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intoLiveEdit) putExtra(EXTRA_OPEN_LIVE_EDIT, true)
        }
        if (intent != null) runCatching { ctx.startActivity(intent) }
    }

    fun hide() {
        val v = view ?: return
        runCatching { manager?.removeView(v) }
        view = null
        manager = null
        owner?.stop()
        owner = null
    }
}

/**
 * The widget's size-dependent measures. Each text shows a tail of [tailChars]:
 * maxLines truncates from the end, so the tail must fit in [maxLines] or the
 * newest words would be the ones cut off.
 */
private data class BubbleLook(
    val maxWidth: Dp,
    val text: TextStyle,
    val maxLines: Int,
    val tailChars: Int,
    val translation: TextStyle,
    val translationLines: Int,
    val translationTail: Int,
    val label: TextStyle,
)

@Composable
private fun bubbleLook(large: Boolean): BubbleLook {
    val type = MaterialTheme.typography
    return if (large) {
        BubbleLook(
            maxWidth = 340.dp,
            text = type.bodyLarge.copy(fontSize = 20.sp, lineHeight = 26.sp),
            maxLines = 7,
            tailChars = 180,
            translation = type.bodyLarge.copy(fontSize = 16.sp, lineHeight = 21.sp),
            translationLines = 4,
            translationTail = 130,
            label = type.labelLarge,
        )
    } else {
        BubbleLook(
            maxWidth = 200.dp,
            text = type.bodyMedium,
            maxLines = 3,
            tailChars = 90,
            translation = type.labelSmall,
            translationLines = 3,
            translationTail = 90,
            label = type.labelMedium,
        )
    }
}

/** How long the last text stays after the live text goes blank, before the bubble shrinks back to the pill. */
private const val TEXT_LINGER_MS = 1200L

/** Duration of the grow/shrink size animation, so the bubble doesn't jump between sizes. */
private const val GROW_MS = 20

@Composable
private fun Bubble(ui: TypingBubble.Ui) {
    // Debounce the shrink so a brief gap in the live text (a split, a pause)
    // doesn't make the bubble flicker; the last text lingers, then it shrinks.
    var hasText by remember { mutableStateOf(ui.text.isNotBlank()) }
    var displayText by remember { mutableStateOf(ui.text) }
    LaunchedEffect(ui.text) {
        if (ui.text.isNotBlank()) {
            displayText = ui.text
            hasText = true
        } else {
            delay(TEXT_LINGER_MS)
            hasText = false
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xF0222228),
        contentColor = Color.White,
        shadowElevation = 8.dp,
        modifier = Modifier
            .widthIn(max = bubbleLook(ui.large).maxWidth)
            .animateContentSize(animationSpec = tween(GROW_MS)),
    ) {
        when {
            ui.confirmingText != null -> ConfirmingBubble(ui)
            !ui.recording -> StoppedBubble(ui.large)
            !hasText -> CompactBubble(ui.level, ui.noAudio)
            else -> ExpandedBubble(displayText, ui)
        }
    }
}

/** Recording stopped: a small pill that restarts recording on tap. */
@Composable
private fun StoppedBubble(large: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Icon(
            Icons.Default.DragHandle,
            contentDescription = "Drag to move",
            tint = Color.White.copy(alpha = 0.45f),
            modifier = Modifier
                .size(20.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        TypingBubble.move(dragAmount.x, dragAmount.y)
                    }
                },
        )
        Spacer(Modifier.width(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clickable { TypingBubble.start() },
        ) {
            Icon(
                Icons.Default.Mic,
                contentDescription = "Start recording",
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "Tap to record",
                style = bubbleLook(large).label,
                color = Color.White.copy(alpha = 0.7f),
            )
        }
    }
}

/** Recording with words: the full layout — text, timer, cut and stop. */
/**
 * A note is waiting for confirmation: its text and a yellow timeout bar. A hum
 * confirms it, and so does a tap anywhere below the grip (the grip still drags).
 */
@Composable
private fun ConfirmingBubble(ui: TypingBubble.Ui) {
    val look = bubbleLook(ui.large)
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        DragStrip(ui.level, ui.noAudio)
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Send") { TypingBubble.confirm() },
        ) {
            Text(
                ui.confirmingText.orEmpty().takeLast(look.tailChars),
                style = look.text,
                color = Color.White,
                maxLines = look.maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            Text(
                "Hum or tap to send",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFFFC107),
                modifier = Modifier.padding(bottom = 4.dp),
            )
            TimerBar(ui.confirmWait, Color(0xFFFFC107))
        }
    }
}

@Composable
private fun ExpandedBubble(text: String, ui: TypingBubble.Ui) {
    val look = bubbleLook(ui.large)
    var selecting by remember { mutableStateOf(false) }
    var seconds by remember { mutableFloatStateOf(ui.splitSeconds.toFloat()) }
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        DragStrip(ui.level, ui.noAudio)

        if (selecting) {
            Text(
                "Split after ${seconds.roundToInt()} s of silence",
                style = look.text,
                color = Color(0xFFFF5A5A),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
        } else {
            // The live text; tapping it (not the grip or the buttons) opens the
            // app in the live editor for this recording, so the newest words can
            // be edited while the mic keeps running.
            // A short tail so the newest words stay visible: maxLines truncates from
            // the end, so a longer window would show its older part instead.
            // Under it, when there is one, the translation: a second, smaller line.
            val translation = ui.translation?.takeIf { it.isNotBlank() }
            // The tail with inline pinyin when the setting is on; Chinese-free text is unchanged.
            val shown = remember(text, ui.pinyin, look.tailChars) {
                val tail = text.takeLast(look.tailChars)
                if (ui.pinyin) DeviceRomanizer.inlinePinyin(tail) ?: tail else tail
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { TypingBubble.openApp(intoLiveEdit = true) }
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    shown,
                    style = look.text,
                    color = Color.White,
                    maxLines = look.maxLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (translation != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        translation.takeLast(look.translationTail),
                        style = look.translation,
                        color = Color.White.copy(alpha = 0.66f),
                        maxLines = look.translationLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        TimerBar(ui.splitWait)

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        ) {
            IconButton(
                onClick = { TypingBubble.cut() },
                modifier = Modifier.pointerInput(ui.splitSeconds) {
                    detectDragGestures(
                        onDragStart = {
                            selecting = true
                            seconds = ui.splitSeconds.toFloat()
                        },
                        onDragEnd = {
                            selecting = false
                            TypingBubble.setSeconds(seconds.roundToInt())
                        },
                        onDragCancel = { selecting = false },
                    ) { change, dragAmount ->
                        change.consume()
                        seconds = (seconds + dragAmount.x / 14f).coerceIn(1f, 30f)
                    }
                },
            ) {
                Icon(
                    Icons.Default.ContentCut,
                    contentDescription = "Cut now",
                    tint = if (selecting) Color(0xFFFF5A5A) else Color.White,
                )
            }
            when {
                ui.bluetoothConnected -> IconButton(onClick = { TypingBubble.toggleBluetooth() }) {
                    Icon(
                        Icons.Default.Bluetooth,
                        contentDescription = "Typing to Bluetooth — tap for this device",
                        tint = Color(0xFF4FC3F7),
                    )
                }
                ui.shizukuReady -> IconButton(onClick = { TypingBubble.toggleBluetooth() }) {
                    Icon(
                        Icons.Default.Smartphone,
                        contentDescription = "Typing to this phone — tap to type to Bluetooth",
                        tint = Color.White.copy(alpha = 0.85f),
                    )
                }
            }
            IconButton(onClick = { TypingBubble.stop() }) {
                Icon(Icons.Default.Stop, contentDescription = "Stop recording", tint = Color(0xFFFF5A5A))
            }
        }
    }
}

/** No words yet: a compact pill with the recording indicator and the stop button. */
@Composable
private fun CompactBubble(level: Float, noAudio: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        // The mic and voice meter double as the drag handle in this form.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    TypingBubble.move(dragAmount.x, dragAmount.y)
                }
            },
        ) {
            Icon(
                Icons.Default.Mic,
                contentDescription = if (noAudio) "No audio" else null,
                tint = if (noAudio) Color(0xFFFFC107) else Color(0xFFFF5A5A),
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Waveform(level)
            if (noAudio) {
                Spacer(Modifier.width(6.dp))
                Text("No audio", style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFC107))
            }
        }
        Spacer(Modifier.width(10.dp))
        IconButton(onClick = { TypingBubble.stop() }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.Stop, contentDescription = "Stop recording", tint = Color(0xFFFF5A5A))
        }
    }
}

/** The drag handle strip: grip, mic and voice meter. */
@Composable
private fun DragStrip(level: Float, noAudio: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    TypingBubble.move(dragAmount.x, dragAmount.y)
                }
            },
    ) {
        Icon(
            Icons.Default.DragHandle,
            contentDescription = "Drag to move",
            tint = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.Default.Mic,
            contentDescription = if (noAudio) "No audio" else null,
            tint = if (noAudio) Color(0xFFFFC107) else Color(0xFFFF5A5A),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Waveform(level)
        if (noAudio) {
            Spacer(Modifier.width(6.dp))
            Text("No audio", style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFC107))
        }
    }
}

/** Drains from full to empty as the next auto-split approaches; hidden when there's no timer. */
@Composable
private fun TimerBar(wait: Float?, color: Color = Color(0xFFFF5A5A)) {
    if (wait == null) return
    val fraction = wait.coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxWidth()
            .height(3.dp)
            .background(Color.White.copy(alpha = 0.15f), RoundedCornerShape(2.dp)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .background(color, RoundedCornerShape(2.dp)),
        )
    }
}

/** A few bars that pulse with [level], tallest in the middle, like a voice meter. */
@Composable
private fun Waveform(level: Float) {
    val smooth by animateFloatAsState(level, animationSpec = tween(120), label = "waveform")
    val bar = Color(0xFFFF5A5A)
    // Tapping the meter (not dragging it) is a shortcut back into the app.
    Canvas(
        Modifier
            .size(width = 22.dp, height = 14.dp)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { TypingBubble.openApp() })
            },
    ) {
        val count = 5
        val slot = size.width / (count * 2 - 1)
        val barWidth = slot
        val maxH = size.height
        for (i in 0 until count) {
            val mid = abs(i - (count - 1) / 2f) / ((count - 1) / 2f)
            val h = (0.25f + 0.75f * smooth * (1f - mid * 0.55f)) * maxH
            val x = i * (barWidth + slot)
            val y = (maxH - h) / 2
            drawRoundRect(bar, Offset(x, y), Size(barWidth, h), CornerRadius(barWidth / 2))
        }
    }
}

/**
 * A [LifecycleOwner] for the bubble's ComposeView, which lives in a window
 * rather than an activity. Kept RESUMED for as long as the bubble is shown,
 * so the waveform keeps animating even while VoicePad's activity sits behind
 * another app (the overlay's whole point).
 */
private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    fun start() {
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun stop() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}
