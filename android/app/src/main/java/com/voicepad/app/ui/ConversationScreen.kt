package com.voicepad.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.voicepad.app.speech.LocalVoice
import com.voicepad.speechoutput.SpeechState
import com.voicepad.speechoutput.VoiceStatus
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.nl.translate.TranslateLanguage
import com.voicepad.app.RecordingController
import com.voicepad.app.RecordingController.EngineStatus
import com.voicepad.app.conversation.ConversationController
import com.voicepad.app.conversation.ConversationController.Readiness
import com.voicepad.app.conversation.ConversationLayout
import com.voicepad.app.conversation.LanguageNames
import com.voicepad.app.conversation.SpeakerRef
import com.voicepad.app.conversation.SpeakerSource
import com.voicepad.app.conversation.Stage
import com.voicepad.app.conversation.Turn
import com.voicepad.app.zh.BreakdownRequest
import com.voicepad.app.glasses.BrightnessControl
import com.voicepad.app.glasses.GlassesController
import com.voicepad.app.glasses.GlassesScope
import com.voicepad.app.glasses.GlassesScreen
import com.voicepad.app.glasses.GlassesStatus
import com.voicepad.app.transcription.EngineChoice
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Conversation mode: live two-way translation in big text.
 *
 * Face to face (default): the screen is split in two, the far half upside
 * down, each half showing the whole conversation in one language — what its
 * reader said, and what the other person said translated. Controls sit in
 * the middle where both can reach them.
 */
@Composable
fun ConversationScreen(conversation: ConversationController, notes: RecordingController, glasses: GlassesController) {
    val state by conversation.state.collectAsStateWithLifecycle()
    val notesState by notes.state.collectAsStateWithLifecycle()
    val speechState by conversation.speech.state.collectAsStateWithLifecycle()
    val glassesState by glasses.status.collectAsStateWithLifecycle()
    var showSettings by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<Side?>(null) }
    val context = LocalContext.current

    // Turning the glasses on asks for Bluetooth first (Android 12 and later).
    val glassesPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) conversation.setGlasses(true)
    }
    val setGlasses: (Boolean) -> Unit = { on ->
        if (on && glasses.needsPermission()) glassesPermission.launch(glasses.permissions())
        else conversation.setGlasses(on)
    }
    val lookForGlasses: () -> Unit = {
        if (glasses.needsPermission()) setGlasses(true) else glasses.retry()
    }

    BackHandler { conversation.close() }
    // Nobody should have to tap the screen to keep it awake mid-conversation.
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    var levels by remember { mutableStateOf(FloatArray(1)) }
    LaunchedEffect(state.listening) {
        while (state.listening) {
            levels = conversation.channelLevels
            delay(80)
        }
        levels = FloatArray(state.recordingChannels)
    }

    val settings = state.settings
    // Read while drawing, so the microphone level moves the glow without recomposing the text.
    val level = { levels.maxOrNull() ?: 0f }
    val coverActive = state.cover == ConversationController.Cover.ACTIVE
    val controls: @Composable () -> Unit = {
        ControlStrip(
            state = state,
            notesState = notesState,
            levels = levels,
            onClose = conversation::close,
            onToggle = conversation::toggleListening,
            onPick = { picking = it },
            onSwap = conversation::swapLanguages,
            onSettings = { showSettings = true },
            onToggleSpeak = {
                val on = !state.settings.autoSpeak
                conversation.setAutoSpeak(on)
                Toast.makeText(context, if (on) "Reading translations aloud" else "Not reading aloud", Toast.LENGTH_SHORT).show()
            },
            onCycleLayout = {
                val layout = conversation.cycleLayout()
                Toast.makeText(context, layout.label, Toast.LENGTH_SHORT).show()
            },
            onSetLayout = conversation::setLayout,
            onDismissMessage = conversation::dismissMessage,
            onRetryModels = { conversation.retryModels(); if (notesState.engineStatus is EngineStatus.Failed) notes.loadEngine() },
            onUseEngine = notes::selectModel,
            glasses = glassesState,
            onToggleGlasses = { setGlasses(!state.settings.glasses) },
            onLookForGlasses = lookForGlasses,
        )
    }

    // Tapping a word of a Chinese turn opens its breakdown.
    var breakdown by remember { mutableStateOf<BreakdownRequest?>(null) }
    CompositionLocalProvider(
        LocalSpeak provides SpeakActions(speechState, onSpeak = conversation::speak, onDismissError = conversation.speech::dismissError),
        LocalWordTap provides { breakdown = it },
    ) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (state.fold != null || coverActive) {
            LaptopLayout(state, level, controls)
        } else Column(Modifier.fillMaxSize().systemBarsPadding()) {
            when (settings.layout) {
                ConversationLayout.FACE_TO_FACE -> {
                    StagePane(
                        settings.theirLanguage, state, settings.textSize, level,
                        Modifier.weight(1f).fillMaxWidth().graphicsLayer { rotationZ = 180f },
                    )
                    controls()
                    StagePane(settings.myLanguage, state, settings.textSize, level, Modifier.weight(1f).fillMaxWidth())
                }
                ConversationLayout.FACE_TO_FACE_SIDEWAYS -> {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        StagePane(settings.myLanguage, state, settings.textSize, level, Modifier.weight(1f).fillMaxHeight())
                        VerticalDivider()
                        StagePane(
                            settings.theirLanguage, state, settings.textSize, level,
                            Modifier.weight(1f).fillMaxHeight().graphicsLayer { rotationZ = 180f },
                        )
                    }
                    controls()
                }
                ConversationLayout.SIDE_BY_SIDE -> {
                    Row(Modifier.weight(1f).fillMaxWidth()) {
                        StagePane(settings.myLanguage, state, settings.textSize, level, Modifier.weight(1f).fillMaxHeight())
                        VerticalDivider()
                        StagePane(settings.theirLanguage, state, settings.textSize, level, Modifier.weight(1f).fillMaxHeight())
                    }
                    controls()
                }
                ConversationLayout.TRANSCRIPT -> {
                    TranscriptPane(state, settings.textSize, Modifier.weight(1f).fillMaxWidth())
                    controls()
                }
            }
        }
    }
    }

    breakdown?.let { WordBreakdownSheet(it, onDismiss = { breakdown = null }) }
    picking?.let { side ->
        SideLanguageDialog(
            title = if (side == Side.MINE) "You speak" else "They speak",
            selected = if (side == Side.MINE) settings.myLanguage else settings.theirLanguage,
            onPick = { code ->
                if (side == Side.MINE) conversation.setLanguages(code, settings.theirLanguage)
                else conversation.setLanguages(settings.myLanguage, code)
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
    if (showSettings) {
        ConversationSettingsSheet(
            conversation, state, notesState, notes.conversationMicChannels(), glassesState,
            glassesController = glasses,
            onPick = { picking = it },
            onToggleGlasses = setGlasses,
            onLookForGlasses = lookForGlasses,
            onDismiss = { showSettings = false },
        )
    }
}

internal enum class Side { MINE, THEIRS }

/** Speaking turns aloud; absent (e.g. in previews, or on the cover screen) the speaker icons are hidden. */
internal class SpeakActions(
    val state: SpeechState<LocalVoice>,
    val onSpeak: (Turn, String) -> Unit,
    val onDismissError: () -> Unit,
)

internal val LocalSpeak = staticCompositionLocalOf<SpeakActions?> { null }

/** Speaker icon: says the turn in [language]; while it's being said, a stop icon; while the voice
 * is still being generated, bars that move so it's clear something is happening. */
@Composable
internal fun SpeakButton(turn: Turn, language: String, tint: Color) {
    val speak = LocalSpeak.current ?: return
    if (turn.id < 0 || turn.textIn(language) == null) return
    val active = speak.state.activeId == ConversationController.speechId(turn.id, language)
    val generating = active && speak.state.generating
    IconButton(onClick = { speak.onSpeak(turn, language) }, modifier = Modifier.size(32.dp)) {
        if (generating) {
            MakingVoiceBars(tint)
        } else {
            Icon(
                if (active) Icons.Default.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = if (active) "Stop" else "Say it",
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * A foldable standing half open like a laptop, or showing their side on its
 * cover screen: the upright half is the stage, the flat half under your hands
 * holds the controls and the conversation so far in both languages.
 *
 * With the cover screen showing their language to the person opposite, the
 * upright half is all yours; without it, both languages share it side by side.
 */
@Composable
private fun LaptopLayout(state: ConversationController.UiState, level: () -> Float, controls: @Composable () -> Unit) {
    val settings = state.settings
    val fold = state.fold
    val coverActive = state.cover == ConversationController.Cover.ACTIVE
    val stage: @Composable (Modifier) -> Unit = { modifier ->
        if (coverActive) {
            StagePane(settings.myLanguage, state, settings.textSize, level, modifier, showHistory = fold == null)
        } else Row(modifier) {
            StagePane(settings.myLanguage, state, settings.textSize, level, Modifier.weight(1f).fillMaxHeight(), showHistory = false)
            VerticalDivider()
            StagePane(settings.theirLanguage, state, settings.textSize, level, Modifier.weight(1f).fillMaxHeight(), showHistory = false)
        }
    }
    if (fold == null) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            stage(Modifier.weight(1f).fillMaxWidth())
            TheirScreenLine(state)
            controls()
        }
        return
    }
    val density = LocalDensity.current
    Column(Modifier.fillMaxSize()) {
        stage(Modifier.height(with(density) { fold.top.toDp() }).fillMaxWidth().statusBarsPadding())
        Spacer(Modifier.height(with(density) { (fold.bottom - fold.top).toDp() }))
        Column(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
            TheirScreenLine(state)
            TranscriptPane(state, 18, Modifier.weight(1f).fillMaxWidth())
            controls()
        }
    }
}

/** You can't see the cover screen from your side: this says what the other person is looking at. */
@Composable
private fun TheirScreenLine(state: ConversationController.UiState) {
    if (state.cover != ConversationController.Cover.ACTIVE) return
    val stage = state.stage
    val turn = stage.turn
    val showing = when {
        turn == null -> "waiting for someone to speak"
        turn.language == state.settings.theirLanguage ->
            if (stage.phase == Stage.Phase.SPEAKING) "their own words, as they speak" else "their own words"
        else -> when (stage.phase) {
            Stage.Phase.SPEAKING -> "your words, translated as you speak"
            Stage.Phase.HOLDING -> "waiting while you think"
            Stage.Phase.WORKING -> "your translation, on its way"
            else -> "your translation"
        }
    }
    Text(
        "Their screen: $showing",
        style = MaterialTheme.typography.labelLarge,
        color = SpeakerColors[1],
        modifier = Modifier.padding(start = 16.dp, top = 8.dp),
    )
}

/**
 * What a foldable's cover screen shows the person opposite: the stage in
 * their language, and nothing to tap.
 */
@Composable
fun CoverStage(conversation: ConversationController) {
    val state by conversation.state.collectAsStateWithLifecycle()
    var levels by remember { mutableStateOf(FloatArray(1)) }
    LaunchedEffect(state.listening) {
        while (state.listening) {
            levels = conversation.channelLevels
            delay(80)
        }
        levels = FloatArray(1)
    }
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        StagePane(
            state.settings.theirLanguage, state, state.settings.textSize, { levels.maxOrNull() ?: 0f },
            Modifier.fillMaxSize().quarterTurns(state.settings.coverRotation).systemBarsPadding(),
        )
    }
}

/** One list with each turn's original, its romanisation and its translation. */
@Composable
internal fun TranscriptPane(state: ConversationController.UiState, textSize: Int, modifier: Modifier) {
    val listState = rememberLazyListState()
    val all = state.turns + listOfNotNull(state.live)
    LaunchedEffect(all.size, all.lastOrNull()?.text, all.lastOrNull()?.translation) {
        if (listState.firstVisibleItemIndex <= 1) listState.animateScrollToItem(0)
    }
    LazyColumn(
        state = listState,
        reverseLayout = true,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = modifier,
    ) {
        val newestFirst = all.asReversed()
        items(newestFirst, key = { it.id }) { turn ->
            val isLive = turn.id < 0
            val newest = turn === newestFirst.first()
            val size = if (newest) textSize else (textSize * 0.7f).toInt()
            val color = speakerColor(turn.speaker)
            // Double-tap types the translation if there is one, else what was said.
            val typed = if (isLive) "" else turn.translation ?: turn.text
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).doubleTapToType(typed)) {
                Box(Modifier.width(5.dp).fillMaxHeight().background(color, RoundedCornerShape(3.dp)))
                Spacer(Modifier.width(10.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            (if (turn.speaker == null) "" else ConversationController.speakerLabel(turn) + " · ") +
                                LanguageNames.native(turn.language) + if (isLive) " · speaking…" else "",
                            style = MaterialTheme.typography.labelLarge,
                            color = color,
                        )
                        // Says the translation, for the other person.
                        SpeakButton(turn, turn.target, color)
                    }
                    // Tap a word (when one side is Chinese) for its breakdown.
                    val spokenLayout = remember { TextLayoutRef() }
                    Text(
                        turn.text,
                        fontSize = (size * 0.8f).sp,
                        lineHeight = (size * 0.95f).sp,
                        fontStyle = if (isLive) FontStyle.Italic else FontStyle.Normal,
                        onTextLayout = { spokenLayout.value = it },
                        modifier = Modifier.tapWordsOf(turn, tappedTranslation = false, spokenLayout, typed),
                    )
                    turn.romanization?.let {
                        Text(it, fontSize = (size * 0.45f).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val translatedLayout = remember { TextLayoutRef() }
                    Text(
                        "→ " + (turn.translation ?: if (turn.translationFailed) "(not translated)" else "…"),
                        fontSize = size.sp,
                        lineHeight = (size * 1.2f).sp,
                        fontWeight = if (newest) FontWeight.SemiBold else FontWeight.Normal,
                        color = MaterialTheme.colorScheme.primary,
                        onTextLayout = { translatedLayout.value = it },
                        modifier = Modifier.tapWordsOf(turn, tappedTranslation = true, translatedLayout, typed, prefix = 2),
                    )
                    turn.translationRomanization?.let {
                        Text(it, fontSize = (size * 0.45f).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Close, the two languages, the microphone, and what's still loading. */
@Composable
internal fun ControlStrip(
    state: ConversationController.UiState,
    notesState: RecordingController.UiState,
    levels: FloatArray,
    onClose: () -> Unit,
    onToggle: () -> Unit,
    onPick: (Side) -> Unit,
    onSwap: () -> Unit,
    onSettings: () -> Unit,
    onDismissMessage: () -> Unit,
    onRetryModels: () -> Unit,
    onUseEngine: (EngineChoice) -> Unit,
    onCycleLayout: () -> Unit = {},
    onSetLayout: (ConversationLayout) -> Unit = {},
    onToggleSpeak: () -> Unit = {},
    glasses: GlassesStatus = GlassesStatus.Off,
    onToggleGlasses: () -> Unit = {},
    onLookForGlasses: () -> Unit = {},
) {
    val settings = state.settings
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp)) {
            StatusLines(state, notesState, onDismissMessage, onRetryModels, onUseEngine, glasses, onLookForGlasses)
            val languages = @Composable { modifier: Modifier ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier, horizontalArrangement = Arrangement.Center) {
                    LanguageButton(settings.myLanguage, caption = "You speak") { onPick(Side.MINE) }
                    IconButton(onClick = onSwap, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.SwapHoriz, contentDescription = "Swap languages")
                    }
                    LanguageButton(settings.theirLanguage, caption = "They speak") { onPick(Side.THEIRS) }
                }
            }
            // On a phone-width screen the languages get a row of their own above the buttons.
            BoxWithConstraints(Modifier.fillMaxWidth()) {
            val narrow = maxWidth < 440.dp
            Column {
            if (narrow) languages(Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Leave conversation mode") }
                val layoutButton = @Composable {
                    // Tap to cycle through the layouts; drag up (or long-press) to pick one,
                    // like the split button. The icon shows the current one.
                    DragUpMenu(
                        title = "Layout",
                        options = ConversationLayout.entries,
                        selected = state.layout,
                        label = { it.label },
                        icon = ::layoutIcon,
                        onSelect = onSetLayout,
                        onTap = onCycleLayout,
                        description = "Layout: ${state.layout.label}. Tap for the next one; drag up or long-press to choose.",
                        modifier = Modifier.size(40.dp).clip(CircleShape),
                    ) {
                        Icon(layoutIcon(state.layout), contentDescription = null)
                    }
                }
                if (narrow) {
                    layoutButton()
                    Spacer(Modifier.weight(1f))
                } else {
                    languages(Modifier.weight(1f))
                }
                MicButton(
                    state.listening, levels.maxOrNull() ?: 0f, onToggle,
                    motion = rememberMotionEnabled(settings.forceAnimations),
                    hold = state.hold, refilled = state.hearing || state.live != null,
                    holdColor = stageColor(state.stage.turn, settings.myLanguage),
                )
                // Read translations aloud: on (speaker) or off (crossed out).
                IconButton(onClick = onToggleSpeak, modifier = Modifier.size(44.dp)) {
                    Icon(
                        if (settings.autoSpeak) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                        contentDescription = if (settings.autoSpeak) "Reading translations aloud. Tap to stop." else "Not reading aloud. Tap to read translations aloud.",
                        tint = if (settings.autoSpeak) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Show the conversation on Even Realities G1 glasses; dimmed while they're not connected.
                IconButton(onClick = onToggleGlasses, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Default.Subtitles,
                        contentDescription = when {
                            !settings.glasses -> "Show the conversation on Even Realities G1 glasses."
                            glasses is GlassesStatus.Connected -> "Showing on the G1 glasses. Tap to stop."
                            else -> "The G1 glasses aren't connected. Tap to stop showing on them."
                        },
                        tint = when {
                            !settings.glasses -> MaterialTheme.colorScheme.onSurfaceVariant
                            glasses is GlassesStatus.Connected -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        },
                    )
                }
                Spacer(Modifier.width(2.dp))
                if (state.listening && state.recordingChannels > 1) ChannelMeters(levels)
                if (narrow) Spacer(Modifier.weight(1f)) else layoutButton()
                IconButton(onClick = onSettings, modifier = Modifier.size(40.dp)) { Icon(Icons.Default.Settings, contentDescription = "Conversation settings") }
            }
            }
            }
        }
    }
}

private fun layoutIcon(layout: ConversationLayout): ImageVector = when (layout) {
    ConversationLayout.FACE_TO_FACE -> Icons.Default.ViewAgenda
    ConversationLayout.FACE_TO_FACE_SIDEWAYS -> Icons.Default.VerticalSplit
    ConversationLayout.SIDE_BY_SIDE -> Icons.Default.ViewColumn
    ConversationLayout.TRANSCRIPT -> Icons.AutoMirrored.Filled.ViewList
}

@Composable
private fun LanguageButton(code: String, caption: String, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .widthIn(max = 140.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        // Whose side this is: the near half is yours, the far half theirs.
        Text(
            caption,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            LanguageNames.native(code),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MicButton(
    listening: Boolean, level: Float, onClick: () -> Unit,
    motion: Boolean,
    hold: ConversationController.Hold?, refilled: Boolean, holdColor: Color,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(60.dp)
            // Listening is hands-free: rings keep spreading from the button even in
            // silence, so it reads as "on and listening", not "press to talk".
            .then(if (listening) Modifier.listeningRings(RecordingRed, motion) else Modifier)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = if (listening) {
                    "Listening hands-free: just talk. Tap to pause listening."
                } else {
                    "Paused. Tap to start listening."
                }
            },
    ) {
        if (listening) {
            Box(Modifier.size(60.dp).scale(0.8f + level * 0.4f).background(RecordingRed.copy(alpha = 0.22f), CircleShape))
            Box(Modifier.size(48.dp).background(RecordingRed, CircleShape))
            Icon(Icons.Default.Mic, contentDescription = null, tint = Color.White)
            HoldRing(hold, refilled, holdColor, Modifier.size(60.dp))
        } else {
            Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape))
            Icon(Icons.Default.MicOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Two rings that keep spreading out from a listening mic and fading, drawn
 * just outside its bounds. With animations off, one steady ring instead.
 */
@Composable
private fun Modifier.listeningRings(color: Color, motion: Boolean): Modifier {
    if (!motion) {
        return drawBehind {
            drawCircle(color.copy(alpha = 0.45f), radius = size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
        }
    }
    val phase by rememberInfiniteTransition(label = "listening").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 2000, easing = LinearEasing)),
        label = "listening-rings",
    )
    return drawBehind {
        val from = 24.dp.toPx() // the red disc's edge
        val to = size.minDimension / 2 + 5.dp.toPx() // a little past the button
        for (offset in listOf(0f, 0.5f)) {
            val t = (phase + offset) % 1f
            drawCircle(
                color.copy(alpha = 0.6f * (1f - t)),
                radius = from + (to - from) * t,
                style = Stroke(2.dp.toPx()),
            )
        }
    }
}

/** A small level bar per channel, in its speaker's colour, so you can see which mic is which. */
@Composable
private fun ChannelMeters(levels: FloatArray) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(28.dp),
    ) {
        levels.forEachIndexed { channel, level ->
            Box(Modifier.width(5.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp))) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(level.coerceIn(0.05f, 1f))
                        .background(SpeakerColors[channel % SpeakerColors.size], RoundedCornerShape(2.dp))
                )
            }
        }
    }
}

/** What's loading or wrong, most important first; each line says what to do about it. */
@Composable
private fun StatusLines(
    state: ConversationController.UiState,
    notesState: RecordingController.UiState,
    onDismissMessage: () -> Unit,
    onRetry: () -> Unit,
    onUseEngine: (EngineChoice) -> Unit,
    glasses: GlassesStatus = GlassesStatus.Off,
    onLookForGlasses: () -> Unit = {},
) {
    val settings = state.settings
    val lines = buildList<@Composable () -> Unit> {
        state.message?.let { add { StatusText(it, error = true, action = "OK", onAction = onDismissMessage) } }
        when (val s = notesState.engineStatus) {
            is EngineStatus.Loading -> add {
                StatusText(if (s.downloading) "Downloading speech model… ${(s.progress * 100).toInt()}%" else "Loading speech model…")
            }
            is EngineStatus.Failed -> add { StatusText("Speech model failed: ${s.message}", error = true, action = "Retry", onAction = onRetry) }
            else -> {}
        }
        val engine = notesState.activeEngine
        val missing = listOf(settings.myLanguage, settings.theirLanguage).filterNot(engine::understands)
        if (missing.isNotEmpty()) {
            val recommended = EngineChoice.recommendedFor(settings.myLanguage, settings.theirLanguage, notesState.installedEngines)
            add {
                StatusText(
                    "${engine.shortName} doesn't understand ${missing.joinToString(" or ") { LanguageNames.english(it) }}." +
                        if (recommended in notesState.installedEngines) "" else " ${recommended.shortName} is a ${recommended.approximateSize.removeSuffix(" download")} download.",
                    error = true,
                    action = "Use ${recommended.shortName}",
                    onAction = { onUseEngine(recommended) },
                )
            }
        }
        when (val t = state.translation) {
            is Readiness.Preparing -> add { StatusText("Getting translation packs (about 30 MB per language, once)…") }
            is Readiness.Failed -> add { StatusText("Translation unavailable: ${t.message}", error = true, action = "Retry", onAction = onRetry) }
            else -> {}
        }
        if (state.speakerSource != SpeakerSource.CHANNEL && settings.identifyVoices) {
            when (val v = state.voiceModel) {
                is Readiness.Preparing -> add {
                    StatusText(v.progress?.let { "Downloading voice model to tell speakers apart… ${(it * 100).toInt()}%" } ?: "Loading voice model…")
                }
                is Readiness.Failed -> add { StatusText("Can't tell voices apart: ${v.message}", action = "Retry", onAction = onRetry) }
                else -> {}
            }
        }
        if (state.listening && state.channelsIdentical) {
            add { StatusText("Your mic's channels carry the same sound, so speakers are told apart by voice instead.") }
        }
        LocalSpeak.current?.let { speak ->
            speak.state.error?.let { add { StatusText(it, error = true, action = "OK", onAction = speak.onDismissError) } }
            speak.state.voices.forEach { (voice, status) ->
                if (status is VoiceStatus.Downloading) {
                    add { StatusText("Downloading ${voice.displayName} voice… ${(status.progress * 100).toInt()}% (the phone's voice speaks meanwhile)") }
                }
            }
        }
        if (settings.glasses) {
            when (val g = glasses) {
                GlassesStatus.Scanning -> add { StatusText("Looking for G1 glasses…") }
                is GlassesStatus.Connecting -> add { StatusText("Connecting to ${g.name}…") }
                GlassesStatus.NotFound -> add {
                    StatusText(
                        "No G1 glasses found: turn them on, and quit the Even Realities app.",
                        action = "Look again", onAction = onLookForGlasses,
                    )
                }
                GlassesStatus.Disconnected -> add {
                    StatusText("The G1 glasses disconnected.", action = "Look again", onAction = onLookForGlasses)
                }
                is GlassesStatus.Failed -> add {
                    StatusText("Glasses: ${g.message}", error = true, action = "Try again", onAction = onLookForGlasses)
                }
                GlassesStatus.NeedsPermission -> add {
                    StatusText("The glasses need permission to use Bluetooth.", error = true)
                }
                else -> {}
            }
        }
        if (!state.listening) add { StatusText("Paused — tap the microphone to listen.") }
    }
    lines.take(3).forEach { it() }
}

@Composable
private fun StatusText(text: String, error: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(vertical = 2.dp),
        )
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

/** A language a side can pick, with the speech model that transcribes it. */
private data class SideModel(val code: String, val model: String)

/** Chinese runs on SenseVoice and English on Parakeet: both live in the automatic
 * engine, which already routes each language to the right model, so picking the
 * language here is the whole choice — nothing about engine selection changes. */
private val SIDE_MODELS = listOf(SideModel("zh", "SenseVoice"), SideModel("en", "Parakeet"))

/** A side's picker: the two conversation languages up front with their models,
 * the full ML Kit list behind "More languages…". */
@Composable
private fun SideLanguageDialog(title: String, selected: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var showAllLanguages by remember { mutableStateOf(false) }
    if (showAllLanguages) {
        LanguagePickerDialog(title = title, selected = selected, onPick = onPick, onDismiss = onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Pick what this side speaks. The speech model follows the language.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SIDE_MODELS.forEach { choice ->
                    val isSelected = choice.code == selected
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onPick(choice.code) }
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            )
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                LanguageNames.native(choice.code),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            )
                            val english = LanguageNames.english(choice.code)
                            if (english != LanguageNames.native(choice.code)) {
                                Text(
                                    english,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                "Speech model",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(choice.model, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showAllLanguages = true }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        "More languages…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Every language on-device translation offers, common ones first. */
@Composable
private fun LanguagePickerDialog(title: String, selected: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val languages = remember {
        val all = TranslateLanguage.getAllLanguages().toSet()
        LanguageNames.COMMON.filter { it in all } + all.filterNot { it in LanguageNames.COMMON }.sortedBy(LanguageNames::english)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.height(420.dp)) {
                items(languages, key = { it }) { code ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onPick(code) }
                            .background(if (code == selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(LanguageNames.native(code), Modifier.weight(1f), fontWeight = if (code == selected) FontWeight.SemiBold else FontWeight.Normal)
                        Text(LanguageNames.english(code), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ConversationSettingsSheet(
    conversation: ConversationController,
    state: ConversationController.UiState,
    notesState: RecordingController.UiState,
    micChannels: Int,
    glasses: GlassesStatus,
    glassesController: GlassesController,
    onPick: (Side) -> Unit,
    onToggleGlasses: (Boolean) -> Unit,
    onLookForGlasses: () -> Unit,
    onDismiss: () -> Unit,
) {
    val settings = state.settings
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Conversation", style = MaterialTheme.typography.titleMedium)

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Text size", Modifier.weight(1f))
                IconButton(onClick = { conversation.setTextSize(settings.textSize - 4) }) { Icon(Icons.Default.Remove, "Smaller") }
                Text("${settings.textSize}", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { conversation.setTextSize(settings.textSize + 4) }) { Icon(Icons.Default.Add, "Bigger") }
            }

            SectionTitle("Layout")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConversationLayout.entries.forEach { layout ->
                    FilterChip(selected = state.layout == layout, onClick = { conversation.setLayout(layout) }, label = { Text(layout.label) })
                }
            }
            Text(
                when (state.layout) {
                    ConversationLayout.FACE_TO_FACE -> "Lay the phone between you: the far half is upside down, in their language."
                    ConversationLayout.FACE_TO_FACE_SIDEWAYS ->
                        "Lay a wide or unfolded screen between you, one at each end: their half is turned round to face them."
                    ConversationLayout.SIDE_BY_SIDE -> "One column per language, for a wide or unfolded screen you both look at."
                    ConversationLayout.TRANSCRIPT -> "Original, pronunciation and translation together, for following along yourself."
                },
                style = MaterialTheme.typography.bodySmall, color = muted,
            )

            SectionTitle("Languages")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("You speak", Modifier.weight(1f))
                OutlinedButton(onClick = { onPick(Side.MINE) }) { Text(LanguageNames.english(settings.myLanguage)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("They speak", Modifier.weight(1f))
                OutlinedButton(onClick = { onPick(Side.THEIRS) }) { Text(LanguageNames.english(settings.theirLanguage)) }
            }
            val engine = notesState.activeEngine
            val recommended = EngineChoice.recommendedFor(settings.myLanguage, settings.theirLanguage, notesState.installedEngines)
            Text(
                "Speech model: ${engine.displayName}. " +
                    if (engine.understands(settings.myLanguage) && engine.understands(settings.theirLanguage)) "It understands both languages."
                    else "Best for these languages: ${recommended.displayName} (${recommended.approximateSize}).",
                style = MaterialTheme.typography.bodySmall, color = muted,
            )

            SectionTitle("Microphone channels")
            val maxChannels = maxOf(2, micChannels)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1, 2, 4, 6, 8).filter { it <= maxChannels }.forEach { n ->
                    FilterChip(selected = settings.channels == n, onClick = { conversation.setChannels(n) }, label = { Text("$n") })
                }
            }
            Text(
                "1: one microphone; people are told apart by the sound of their voice. " +
                    "2 or more: one mic per person — e.g. a two-transmitter wireless kit in stereo mode, a " +
                    "multi-channel USB interface, or the phone's own top and bottom mics with the phone between " +
                    "you. Each channel is one speaker, and speech that leaks into the other mics is ignored. " +
                    "The mic is the one chosen in Settings → Microphone" +
                    (notesState.inputDevices.firstOrNull { it.key == notesState.selectedInputKey }?.let { " (${it.name})." } ?: " (automatic)."),
                style = MaterialTheme.typography.bodySmall, color = muted,
            )

            SectionTitle("Thinking pause")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 3, 5, 8).forEach { seconds ->
                    FilterChip(
                        selected = settings.thinkingPause == seconds,
                        onClick = { conversation.setThinkingPause(seconds) },
                        label = { Text(if (seconds == 0) "Off" else "$seconds s") },
                    )
                }
            }
            Text(
                "When someone stops mid-sentence, their turn is held open this long (the ring round the " +
                    "microphone drains) so they can find their words; it's translated when they finish the " +
                    "sentence or the time runs out. Finished sentences are translated straight away.",
                style = MaterialTheme.typography.bodySmall, color = muted,
            )

            SectionTitle("Cover screen")
            ToggleRow(
                title = "Show their side on the cover screen",
                subtitle = "On an unfolded foldable, the outside screen shows the person opposite the conversation in " +
                    "their language, and the inside is yours. Stand the phone half open like a laptop and the " +
                    "flat half holds the controls. This phone: ${state.cover.label.replaceFirstChar { it.lowercase() }}.",
                checked = settings.coverScreen,
                onChange = conversation::setCoverScreen,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Turn its picture", Modifier.weight(1f))
                listOf(0, 1, 2, 3).forEach { turns ->
                    FilterChip(
                        selected = settings.coverRotation == turns,
                        onClick = { conversation.setCoverRotation(turns) },
                        label = { Text("${turns * 90}°") },
                    )
                }
            }

            SectionTitle("Even Realities G1 glasses")
            ToggleRow(
                title = "Show the conversation on the glasses",
                subtitle = when (val g = glasses) {
                    is GlassesStatus.Connected ->
                        "Connected to ${g.name}${g.battery?.let { " · $it%" } ?: ""}. The glasses show five lines of 40 characters, " +
                            "newest at the bottom; the phone keeps its own screen."
                    GlassesStatus.Scanning -> "Looking for the glasses…"
                    is GlassesStatus.Connecting -> "Connecting to ${g.name}…"
                    GlassesStatus.NotFound -> "Not found: turn them on, and quit the Even Realities app (it holds the connection)."
                    GlassesStatus.Disconnected -> "The glasses disconnected. Turn them on again."
                    is GlassesStatus.Failed -> "Couldn't reach them: ${g.message}"
                    else -> "Five lines of 40 characters: the newest words at the bottom, older ones scrolling off the top."
                },
                checked = settings.glasses,
                onChange = onToggleGlasses,
            )
            if (settings.glasses) {
                Text(
                    "Leaving conversation mode blanks the display but leaves the glasses connected; after a minute " +
                        "with nothing new they say they're turning the display off to save power, and the next " +
                        "words bring it back. Only turning this off releases them.",
                    style = MaterialTheme.typography.bodySmall, color = muted,
                    modifier = Modifier.padding(top = 4.dp),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    GlassesScope.entries.forEach { scope ->
                        FilterChip(
                            selected = settings.glassesScope == scope,
                            onClick = { conversation.setGlassesScope(scope) },
                            label = { Text(scope.label) },
                        )
                    }
                }
                Text(settings.glassesScope.description, style = MaterialTheme.typography.bodySmall, color = muted)
                if (glasses is GlassesStatus.Connected) {
                    // The level lives on the glasses (temple taps move it too): the
                    // link mirrors it back, so a drag only commits one write, on release.
                    val brightness by glassesController.brightness.collectAsStateWithLifecycle()
                    val scope = rememberCoroutineScope()
                    var dragging by remember { mutableStateOf<Int?>(null) }
                    val shown = dragging ?: brightness
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Text("Display brightness", Modifier.weight(1f))
                        Text(
                            if (shown != null) "$shown / ${BrightnessControl.MAX_LEVEL}" else "…",
                            style = MaterialTheme.typography.bodySmall, color = muted,
                        )
                    }
                    Slider(
                        value = (shown ?: BrightnessControl.DEFAULT_LEVEL).toFloat(),
                        onValueChange = { dragging = it.toInt() },
                        onValueChangeFinished = {
                            val target = dragging ?: brightness ?: BrightnessControl.DEFAULT_LEVEL
                            dragging = null
                            scope.launch { glassesController.setBrightness(target) }
                        },
                        valueRange = BrightnessControl.MIN_LEVEL.toFloat()..BrightnessControl.MAX_LEVEL.toFloat(),
                        steps = BrightnessControl.MAX_LEVEL - BrightnessControl.MIN_LEVEL - 1,
                    )
                }
                GlassesPreview(state)
                when (glasses) {
                    GlassesStatus.NotFound, GlassesStatus.Disconnected, GlassesStatus.NeedsPermission -> {
                        TextButton(onClick = onLookForGlasses) { Text("Look for the glasses again") }
                    }
                    is GlassesStatus.Failed -> TextButton(onClick = onLookForGlasses) { Text("Try again") }
                    else -> {}
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            ToggleRow(
                title = "Tell voices apart",
                subtitle = "With one channel, recognise who is speaking by their voice and number them Speaker 1, 2… " +
                    "Downloads a ${com.voicepad.app.conversation.SpeakerEmbedder.SIZE_LABEL} voice model once; runs on the phone. " +
                    "Off: turns are labelled by language.",
                checked = settings.identifyVoices,
                onChange = conversation::setIdentifyVoices,
            )
            SpeechSettings(conversation, settings)
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            val systemAnimations = rememberSystemAnimationsOn()
            ToggleRow(
                title = "Animate even when the phone's animations are off",
                subtitle = (if (systemAnimations) "The phone's animations are on, so the stage animates already. "
                else "The phone's animations are off right now (often power saving), so the glow, the flickering " +
                    "text while a translation is on its way and the thinking dots are switched off. ") +
                    "Turn this on to show them anyway.",
                checked = settings.forceAnimations,
                onChange = conversation::setForceAnimations,
            )
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            ToggleRow(
                title = "Open when the phone is unfolded",
                subtitle = "On a foldable, unfolding it opens conversation mode; folding it again goes back to notes.",
                checked = settings.openOnUnfold,
                onChange = conversation::setOpenOnUnfold,
            )
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Text(
                "Listening carries on with the app in the background or the phone locked: a Conversation " +
                    "notification stays in the status bar, with Pause and Leave. Leaving conversation mode stops it. " +
                    "Every conversation is also saved as a note, with its audio and the transcript with translations.",
                style = MaterialTheme.typography.bodySmall, color = muted,
            )
            TextButton(onClick = { conversation.clearTurns(); onDismiss() }) { Text("Clear the screen") }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Reading aloud: automatically, and which voices. */
@Composable
private fun SpeechSettings(conversation: ConversationController, settings: ConversationController.Settings) {
    val speech by conversation.speech.state.collectAsStateWithLifecycle()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ToggleRow(
        title = "Read translations aloud",
        subtitle = "Says each translation once its speaker pauses. The microphone ignores the phone's own voice " +
            "meanwhile, so speak after it finishes. Tap the speaker icon on any turn to hear it again.",
        checked = settings.autoSpeak,
        onChange = conversation::setAutoSpeak,
    )
    ToggleRow(
        title = "Use on-device voices",
        subtitle = "Kitten for English and MeloTTS for Mandarin, run on the phone and downloaded the first time " +
            "they're needed. Other languages, and English words Kitten doesn't know, use the phone's own voice. " +
            "Every clip is kept, so replaying is instant.",
        checked = speech.useLocalVoices,
        onChange = conversation.speech::setUseLocalVoices,
    )
    if (speech.useLocalVoices) {
        LocalVoice.entries.forEach { voice ->
            val status = speech.voices[voice]
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 4.dp)) {
                Text("${voice.displayName} · ${voice.sizeLabel}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                when (status) {
                    VoiceStatus.Ready -> Text("Ready", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    is VoiceStatus.Downloading -> Text("${(status.progress * 100).toInt()}%", color = muted, style = MaterialTheme.typography.bodySmall)
                    else -> TextButton(onClick = { conversation.speech.download(voice) }) {
                        Text(if (status is VoiceStatus.Failed) "Retry download" else "Download")
                    }
                }
            }
        }
    }
}

/**
 * What the glasses are showing, as the settings sheet draws it: the five
 * 40-column lines, in the waveguide's green on black. It's the same page the
 * glasses get, so the display's limits are visible while choosing.
 */
@Composable
internal fun GlassesPreview(state: ConversationController.UiState, modifier: Modifier = Modifier) {
    val settings = state.settings
    val page = remember(state.stage, settings.myLanguage, settings.theirLanguage, settings.glassesScope, state.listening) {
        GlassesScreen.of(state.stage, settings.myLanguage, settings.theirLanguage, settings.glassesScope, state.listening)
    }
    Column(
        modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0A120B))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        page.forEach { line ->
            Text(
                line.ifEmpty { " " },
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                lineHeight = 13.sp,
                color = Color(0xFF7EF29A),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
