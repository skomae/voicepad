package com.voicepad.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicepad.app.RecordingController
import com.voicepad.app.conversation.CaptionLines
import com.voicepad.app.data.Note
import com.voicepad.app.transcription.LanguageTags
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.TextButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voicepad.app.glasses.GlassesStatus
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Caption view: what's being said, as a teleprompter. Like conversation mode's
 * stage, without translation. The newest paragraph is big at the bottom, its
 * last few words brightest while they arrive; earlier paragraphs and the last
 * few notes sit above it, smaller and dimmer (scroll up to read back). With
 * *Separate speakers* on, each paragraph carries its speaker's colour and name.
 *
 * OLED mode takes the whole screen and strips everything back to the words: a
 * black field, plain white captions, and a gentle band of colour that drifts
 * across the line only while speech is still arriving — it fades out a moment
 * after the text settles, and nothing is redrawn until the next words come.
 * The only furniture is a small exit button beside a blinking record dot.
 * [RecordingController.UiState.captionHz] caps how often the screen redraws,
 * so a VRR display can idle down and save battery.
 */
@Composable
fun CaptionStage(
    controller: RecordingController,
    state: RecordingController.UiState,
    /** Notes finished before this one, oldest first: shown above, for context. */
    earlier: List<Note>,
    modifier: Modifier = Modifier,
) {
    // Nothing but the words: no toasts across them, in either caption variant.
    DisposableEffect(Unit) {
        Quiet.captions = true
        onDispose { Quiet.captions = false }
    }

    val textSize = state.captionTextSize
    val oled = state.captionOled
    val hz = state.captionHz.coerceIn(RecordingController.CAPTION_HZ)
    // The G1 glasses mirror the captions when a pair is connected; here is their
    // status and a way to connect or retry, since caption view has nowhere else for it.
    val glasses = controller.glasses
    val glassesStatus by remember(glasses) {
        glasses?.status ?: MutableStateFlow<GlassesStatus>(GlassesStatus.Off)
    }.collectAsStateWithLifecycle()
    val glassesPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) controller.setCaptionGlasses(true)
    }
    val connectGlasses: () -> Unit = {
        controller.glasses?.let { g ->
            if (g.needsPermission()) glassesPermission.launch(g.permissions()) else controller.setCaptionGlasses(true)
        }
    }
    val disconnectGlasses: () -> Unit = { controller.setCaptionGlasses(false) }
    // Debug builds can seed captions for screenshots (see [DemoCaption]); the seed
    // gives way the moment real words arrive, so it can never stand in for speech
    // that was not there.
    LaunchedEffect(state.liveText) {
        if (state.liveText.isNotBlank()) DemoCaption.text = null
    }
    val liveText = state.liveText.ifBlank { DemoCaption.text.orEmpty() }
    // What was said, in order, with when: the sentences of notes finished a moment ago
    // count too. Otherwise every new part (or a stopped and restarted recording) would
    // shrink what was just said, which reads as the text dying under you.
    val liveSentences = remember(liveText) {
        CaptionLines.parse(liveText).flatMap(CaptionLines::sentences)
    }
    // One stamp per sentence of this note, added as each one first appears.
    val saidAt = remember { mutableStateListOf<Long>() }
    LaunchedEffect(liveSentences.size) {
        val now = SystemClock.elapsedRealtime()
        while (saidAt.size < liveSentences.size) saidAt += now
        while (saidAt.size > liveSentences.size) saidAt.removeAt(saidAt.lastIndex)
    }
    val nowWall = System.currentTimeMillis()
    val nowElapsed = SystemClock.elapsedRealtime()
    // Earlier notes are stamped with when they were written, on the same clock.
    fun saidTime(wall: Long) = nowElapsed - (nowWall - wall)
    val said = remember(liveSentences, saidAt.size, earlier) {
        earlier.flatMap { note ->
            val lines = CaptionLines.parse(note.currentText).flatMap(CaptionLines::sentences)
            // Spread the note's sentences across the time it took to record, so the last
            // words of a long note are not treated as if they were said at its start.
            val span = (note.durationSeconds * 1000).toLong().coerceAtLeast(0L)
            lines.mapIndexed { i, line ->
                val offset = if (lines.size > 1) span * i / (lines.size - 1) else span
                Said(line, saidTime(note.createdAt + offset))
            }
        } + liveSentences.mapIndexed { i, line -> Said(line, saidAt.getOrElse(i) { nowElapsed }) }
    }
    val lastSaid = said.maxOfOrNull { it.at } ?: 0L
    // Only what is older than the keep window steps back, and only the newest line is
    // guaranteed to stay big whatever its age.
    val firstFresh = minOf(
        said.indexOfFirst { it.at >= lastSaid - CAPTION_KEEP_MS }.coerceAtLeast(0),
        (said.size - 1).coerceAtLeast(0),
    )
    val fresh = said.drop(firstFresh)
    val hero = fresh.lastOrNull()?.line
    val history = said.take(firstFresh).map { it.line }.takeLast(if (oled) 2 else 40)
    // Red while recording, blue in keyboard mode, like the rest of the recording screen.
    val accent = recordingColor(state)
    val heroColor = hero?.speaker?.let { SpeakerColors[it % SpeakerColors.size] } ?: accent

    var level by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.isRecording) {
        while (state.isRecording) {
            level = controller.level
            delay(60)
        }
        level = 0f
    }

    // The ripple runs only while words are still arriving: the sweep continues
    // while the text keeps changing, fades out shortly after the last change,
    // and then no frame is drawn at all until the next words arrive.
    var ripple by remember { mutableFloatStateOf(0f) }
    var rippleStrength by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(oled, hz, liveText) {
        if (!oled) return@LaunchedEffect
        val step = (1000L / hz).coerceAtLeast(1L)
        val started = SystemClock.uptimeMillis()
        while (true) {
            val elapsed = SystemClock.uptimeMillis() - started
            if (elapsed >= RIPPLE_LINGER_MS) break
            ripple = (ripple + step / RIPPLE_SWEEP_MS) % 1f
            rippleStrength = ((RIPPLE_LINGER_MS - elapsed) / (RIPPLE_LINGER_MS * 0.35f)).coerceIn(0f, 1f)
            delay(step)
        }
        rippleStrength = 0f
    }

    // Ask the display to slow down while OLED captions roll: a VRR panel can then
    // sit at the cap (or below) instead of pushing its fastest mode for nothing.
    val view = LocalView.current
    DisposableEffect(oled, hz) {
        val window = view.context.findActivity()?.window
        if (!oled || window == null) {
            onDispose { }
        } else {
            val before = window.attributes
            val oldRate = before.preferredRefreshRate
            val oldMode = before.preferredDisplayModeId
            val oldRequested = if (Build.VERSION.SDK_INT >= 35) view.requestedFrameRate else 0f
            // The slowest mode that still draws at least hz times a second.
            val modes = view.display?.supportedModes.orEmpty()
            val mode = (modes.filter { it.refreshRate <= hz + 0.01f }.maxByOrNull { it.refreshRate }
                ?: modes.minByOrNull { it.refreshRate })
            runCatching {
                val attrs = window.attributes
                attrs.preferredRefreshRate = hz.toFloat()
                mode?.let { attrs.preferredDisplayModeId = it.modeId }
                window.attributes = attrs
                if (Build.VERSION.SDK_INT >= 35) view.setRequestedFrameRate(hz.toFloat())
            }
            onDispose {
                runCatching {
                    val attrs = window.attributes
                    attrs.preferredRefreshRate = oldRate
                    attrs.preferredDisplayModeId = oldMode
                    window.attributes = attrs
                    if (Build.VERSION.SDK_INT >= 35) view.setRequestedFrameRate(oldRequested)
                }
            }
        }
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Following the newest words is the default. Scrolling back to read earlier ones
    // stops the jump: the list then holds still while new words arrive, and the button
    // at the bottom of the captions puts you back on the newest line.
    var following by remember { mutableStateOf(true) }
    var unseen by remember { mutableStateOf(false) }
    // Set while this code is the one moving the list, so its own scroll is not mistaken
    // for the reader scrolling back.
    var programmatic by remember { mutableStateOf(false) }
    fun atEnd(): Boolean {
        val info = listState.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull() ?: return true
        return last.index >= info.totalItemsCount - 1
    }
    // Only a hand on the list stops the follow, never a moment where it is still being
    // laid out; landing back at the end starts it again.
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling) {
                if (!programmatic) following = false
            } else if (atEnd()) {
                following = true
                unseen = false
            }
        }
    }
    LaunchedEffect(liveText, history.size, fresh.size) {
        if (following) {
            val last = listState.layoutInfo.totalItemsCount - 1
            if (last >= 0) {
                programmatic = true
                listState.animateScrollToItem(last)
                programmatic = false
            }
        } else if (atEnd().not()) {
            unseen = true
        }
    }

    Box(modifier.background(if (oled) Color.Black else Color.Transparent)) {
        // A glow from the top edge that follows the voice. Not in OLED mode: black is the point.
        if (!oled) {
            Canvas(Modifier.fillMaxSize()) {
                val alpha = if (state.isRecording) 0.08f + level.coerceIn(0f, 1f) * 0.30f else 0.04f
                drawRect(
                    Brush.radialGradient(
                        listOf(heroColor.copy(alpha = alpha), Color.Transparent),
                        center = Offset(size.width / 2, 0f),
                        radius = size.width * 0.9f,
                    ),
                )
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .then(if (oled) Modifier.windowInsetsPadding(WindowInsets.systemBars) else Modifier),
        ) {
            if (!oled) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp)) {
                    Text(
                        if (state.isRecording) "Live captions" else "Finishing…",
                        style = MaterialTheme.typography.labelLarge,
                        color = accent,
                    )
                    if (state.isRecording) {
                        Spacer(Modifier.width(10.dp))
                        LevelBars(accent) { level }
                    }
                }
            }
            // One glasses line per view: at the top here, at the bottom in OLED mode.
            if (!oled) GlassesCaptionControl(state.captionGlasses, glassesStatus, connectGlasses, disconnectGlasses, connectGlasses, oled = false)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (hero == null && !oled) {
                    Text(
                        if (state.isRecording) "Listening…" else "",
                        fontSize = textSize.sp,
                        lineHeight = (textSize * 1.2f).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )
                }
                Column(Modifier.fillMaxSize()) {
                    // Short content sinks to the bottom of the screen, where the newest
                    // words belong; once it overflows the list fills the height and
                    // scrolls. (A LazyColumn's own arrangement will not do this.)
                    Spacer(Modifier.weight(1f))
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(if (oled) 18.dp else 14.dp),
                        contentPadding = PaddingValues(
                            start = if (oled) 22.dp else 16.dp,
                            end = if (oled) 22.dp else 16.dp,
                            top = 16.dp,
                            bottom = 16.dp,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        itemsIndexed(history) { _, line ->
                            if (oled) OledPastCaption(line, textSize) else PastCaption(line, textSize)
                        }
                        itemsIndexed(fresh, key = { i, _ -> "said-$i" }) { i, said ->
                            val line = said.line
                            val newest = i == fresh.lastIndex
                            val color = line.speaker?.let { SpeakerColors[it % SpeakerColors.size] } ?: accent
                            if (oled) {
                                // Only the newest line ripples; the earlier big ones are plain white.
                                OledHeroCaption(
                                    line.text,
                                    textSize,
                                    ripple,
                                    if (newest) rippleStrength else 0f,
                                    label = line.label,
                                    labelColor = line.speaker?.let { SpeakerColors[it % SpeakerColors.size] } ?: CaptionInk,
                                )
                            } else {
                                HeroCaption(line, textSize, color, arriving = newest && state.isRecording)
                            }
                        }
                    }
                }
                if (!following) {
                    // New words came in while you were reading back: hold the list still
                    // and offer the way back, instead of yanking you to the bottom.
                    Surface(
                        onClick = {
                            following = true
                            unseen = false
                            scope.launch {
                                val last = listState.layoutInfo.totalItemsCount - 1
                                if (last >= 0) {
                                    programmatic = true
                                    listState.animateScrollToItem(last)
                                    programmatic = false
                                }
                            }
                        },
                        shape = RoundedCornerShape(50),
                        color = if (oled) Color(0xFF1E1E20) else MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = if (oled) CaptionInk else MaterialTheme.colorScheme.onSecondaryContainer,
                        tonalElevation = if (oled) 0.dp else 2.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 12.dp)
                            .semantics { contentDescription = "Back to the newest words" },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                if (unseen) "New words" else "Latest",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
            if (oled) {
                // The only furniture in OLED mode: the record light, and a way out.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 4.dp),
                ) {
                    if (state.isRecording) PulsingDot(size = 7.dp)
                    IconButton(onClick = { controller.setCaptionOled(false) }, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Leave OLED captions",
                            tint = Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            if (oled) GlassesCaptionControl(state.captionGlasses, glassesStatus, connectGlasses, disconnectGlasses, connectGlasses, oled = true)
        }
    }
}

/** A sentence and when it was said, on the same clock for notes and live text. */
private data class Said(val line: CaptionLines.Line, val at: Long)

private const val RIPPLE_LINGER_MS = 1200L
private const val RIPPLE_SWEEP_MS = 1500f
/** How long what was said stays in the big type before stepping back to small. */
private const val CAPTION_KEEP_MS = 5 * 60 * 1000L

/** What captions settle to in OLED mode: plain, slightly warm white. */
private val CaptionInk = Color(0xFFF2F2F4)

/**
 * The headline in OLED mode: plain white words with a soft, narrow band of
 * colour around [ripple] (0..1 across the line), faded by [strength]. At zero
 * strength it is simply white text.
 */
@Composable
private fun OledHeroCaption(
    text: String,
    textSize: Int,
    ripple: Float,
    strength: Float,
    label: String? = null,
    labelColor: Color = CaptionInk,
) {
    var width by remember { mutableFloatStateOf(0f) }
    val brush = remember(ripple, strength, width) { rippleBrush(ripple, strength, width) }
    Column(Modifier.fillMaxWidth()) {
        if (label != null) {
            Text(
                label,
                color = labelColor.copy(alpha = 0.9f),
                fontSize = (textSize * 0.28f).coerceAtLeast(10f).sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
            )
            Spacer(Modifier.height(3.dp))
        }
        Text(
            text,
            style = TextStyle(
                brush = brush,
                fontSize = textSize.sp,
                lineHeight = (textSize * 1.22f).sp,
                fontWeight = FontWeight.SemiBold,
            ),
            onTextLayout = { width = it.size.width.toFloat() },
            // TalkBack and braille displays follow the captions as they change.
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** An earlier paragraph in OLED mode: two lines of dim grey, so the screen stays mostly black. */
@Composable
private fun OledPastCaption(line: CaptionLines.Line, textSize: Int) {
    val size = (textSize * 0.5f).coerceAtLeast(14f)
    val speaker = line.speaker?.let { SpeakerColors[it % SpeakerColors.size] }
    val label = line.label
    Column(Modifier.fillMaxWidth()) {
        if (label != null) {
            Text(
                label,
                color = (speaker ?: Color.White).copy(alpha = 0.45f),
                fontSize = (size * 0.5f).coerceAtLeast(9f).sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.6.sp,
            )
            Spacer(Modifier.height(1.dp))
        }
        Text(
            line.text,
            fontSize = size.sp,
            lineHeight = (size * 1.25f).sp,
            color = Color.White.copy(alpha = 0.26f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * White text with a narrow, low-saturation band of colour around [phase]
 * (0..1 across the line), scaled by [strength]. A ripple on white, not a
 * rainbow: most of the line is untouched, and the tint is pastel.
 */
private fun rippleBrush(phase: Float, strength: Float, width: Float): Brush {
    if (strength <= 0.01f) return Brush.linearGradient(listOf(CaptionInk, CaptionInk))
    val colors = List(17) { i ->
        val p = i / 16f
        var distance = abs(p - phase)
        if (distance > 0.5f) distance = 1f - distance
        val band = exp(-(distance * distance) / (0.13f * 0.13f))
        val hue = ((p - phase + 1f) % 1f) * 360f
        val tint = Color.hsv(hue, 0.30f, 1f)
        lerp(CaptionInk, tint, band * strength * 0.45f)
    }
    return Brush.linearGradient(
        colors,
        start = Offset(0f, 0f),
        end = Offset(width.coerceAtLeast(1f), 0f),
    )
}

/** The paragraph being spoken: large, with the words still arriving at full brightness. */
@Composable
private fun HeroCaption(line: CaptionLines.Line, textSize: Int, color: Color, arriving: Boolean) {
    val ink = MaterialTheme.colorScheme.onSurface
    val text = line.text
    val settled = if (arriving) CaptionLines.settledLength(text, dense = LanguageTags.containsHan(text)) else 0
    Column(Modifier.fillMaxWidth()) {
        line.label?.let {
            // A small dot in the speaker's colour instead of a bar down the side: it says
            // who is talking without eating into the line's width.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(5.dp).background(color, CircleShape))
                Spacer(Modifier.width(5.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = color)
            }
            Spacer(Modifier.height(2.dp))
        }
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = ink.copy(alpha = 0.7f))) { append(text.take(settled)) }
                append(text.drop(settled))
            },
            fontSize = textSize.sp,
            lineHeight = (textSize * 1.22f).sp,
            fontWeight = FontWeight.SemiBold,
            color = ink,
            // TalkBack and braille displays follow the captions as they change.
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** An earlier paragraph: smaller and dimmer, still marked with its speaker's colour. */
@Composable
private fun PastCaption(line: CaptionLines.Line, textSize: Int) {
    val size = (textSize * 0.55f).coerceAtLeast(16f)
    val color = line.speaker?.let { SpeakerColors[it % SpeakerColors.size] } ?: MaterialTheme.colorScheme.outline
    Column(Modifier.fillMaxWidth()) {
        line.label?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(4.dp).background(color.copy(alpha = 0.7f), CircleShape))
                Spacer(Modifier.width(5.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = color.copy(alpha = 0.8f))
            }
        }
        Text(
            line.text,
            fontSize = size.sp,
            lineHeight = (size * 1.25f).sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            maxLines = 8,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Five small bars that move with the microphone level: a voice is being heard. */
@Composable
private fun LevelBars(color: Color, level: () -> Float) {
    val shape = remember { floatArrayOf(0.55f, 1f, 0.7f, 0.9f, 0.5f) }
    Canvas(Modifier.size(width = 26.dp, height = 14.dp)) {
        val l = level().coerceIn(0f, 1f)
        val w = size.width / 9
        shape.forEachIndexed { i, s ->
            val h = size.height * (0.18f + 0.82f * l * s)
            drawRoundRect(color, Offset(i * 2 * w, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
        }
    }
}

/** The Activity behind a Compose view, however it is wrapped. */
private fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

/**
 * The G1 glasses control in caption view: connect/disconnect plus the live
 * connection state. Off offers Connect, connected offers Disconnect, and
 * otherwise the state is shown with a retry/grant action.
 */
@Composable
private fun GlassesCaptionControl(
    enabled: Boolean,
    status: GlassesStatus?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onRetry: () -> Unit,
    oled: Boolean,
) {
    val text: String
    val action: String?
    val onAction: () -> Unit
    when {
        !enabled -> { text = "G1 glasses off."; action = "Connect"; onAction = onConnect }
        status is GlassesStatus.Connected -> {
            text = "G1 connected" + (status.battery?.let { " · $it%" } ?: "") + "."
            action = "Disconnect"
            onAction = onDisconnect
        }
        status == null || status == GlassesStatus.Off -> return
        status == GlassesStatus.Scanning -> { text = "Looking for G1 glasses…"; action = null; onAction = {} }
        status is GlassesStatus.Connecting -> { text = "Connecting to ${status.name}…"; action = null; onAction = {} }
        status == GlassesStatus.NotFound -> { text = "No G1 glasses found."; action = "Look again"; onAction = onRetry }
        status == GlassesStatus.Disconnected -> { text = "G1 glasses disconnected."; action = "Look again"; onAction = onRetry }
        status is GlassesStatus.Failed -> { text = "Glasses: ${status.message}"; action = "Try again"; onAction = onRetry }
        status == GlassesStatus.NeedsPermission -> { text = "Glasses need Bluetooth permission."; action = "Grant"; onAction = onRetry }
        else -> return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = if (oled) 22.dp else 16.dp, vertical = 2.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (oled) Color.White.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}
