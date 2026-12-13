package com.voicepad.app.ui

import android.text.format.DateUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.voicepad.app.RecordingController
import kotlin.math.abs
import kotlin.math.roundToInt
import com.voicepad.app.conversation.CaptionLines
import com.voicepad.app.RecordingController.EngineStatus
import com.voicepad.app.transcription.Qwen3AsrEngine
import com.voicepad.app.data.DiffSpan
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteSearch
import com.voicepad.app.data.RevisionSource
import com.voicepad.app.data.TranscriptionStatus
import com.voicepad.app.data.NoteRewrite
import com.voicepad.app.data.NoteTranslation
import com.voicepad.app.data.TextDiff
import com.voicepad.app.data.TextSimilarity
import com.voicepad.app.data.TranslationStatus
import com.voicepad.app.data.TranslationFocus
import com.voicepad.app.transcription.DeviceRomanizer
import com.voicepad.app.zh.BreakdownRequest
import com.voicepad.app.transcription.LanguageTags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BubbleShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 4.dp)

/**
 * A saved note. Shows its transcript, or where its audio is in the
 * transcription pipeline, with copy / edit / history / play / share actions
 * and a Retry button when a model run failed.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NoteBubble(
    note: Note,
    engineStatus: EngineStatus,
    isPlaying: Boolean,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onHistory: () -> Unit,
    onRetranscribe: () -> Unit,
    onTogglePin: () -> Unit,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    /** Search terms to highlight (already folded by NoteSearch). */
    highlightTerms: List<String> = emptyList(),
    /** The search matched an earlier version, not the current text. */
    matchedInEarlierRevision: Boolean = false,
    onTranslate: () -> Unit = {},
    /** Translate into a language the user picks (ISO code), or null when unavailable. */
    onTranslateTo: ((String) -> Unit)? = null,
    onCopyText: (String) -> Unit = {},
    onArchive: () -> Unit = {},
    /** Types the note on the paired Bluetooth host (menu item and double-tap); null when not connected. */
    onType: (() -> Unit)? = null,
    /** Small window: only the date and Copy under the bubble; the rest is in the long-press menu. */
    compact: Boolean = false,
    /** What a single tap does (Settings > "Tap a note to"). */
    tapAction: NoteTapAction = NoteTapAction.EDIT,
    /** What a swipe to the left does (Settings > "Swipe left on a note"); a right swipe pins. */
    swipeLeftAction: SwipeLeftAction = SwipeLeftAction.ARCHIVE,
    /**
     * Keyboard mode: a tap types the note on the computer (overriding [tapAction]),
     * and the long-press menu leads with the rewrites in [typePrompts].
     */
    keyboardMode: Boolean = false,
    /** The final pass (Qwen3-ASR) is re-transcribing this note right now. */
    polishing: Boolean = false,
    /** Rewrites offered in keyboard mode, as (label, instruction), most useful first. */
    typePrompts: List<Pair<String, String>> = emptyList(),
    /** Types the note as dictated (null) or rewritten with an instruction. */
    onTypeWith: (String?) -> Unit = {},
    /** Keyboard mode's tap: types the note the way auto-send would; defaults to as dictated. */
    onKeyboardTap: (() -> Unit)? = null,
    /** Joins this note onto the one above it; null when there is none (or it's archived). */
    onMergeWithPrevious: (() -> Unit)? = null,
    /** Splits a merged note back into its two notes; null once that's no longer possible. */
    onUndoMerge: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var breakdown by remember { mutableStateOf<BreakdownRequest?>(null) }
    val colors = MaterialTheme.colorScheme
    val failed = note.status == TranscriptionStatus.FAILED
    val working = note.status == TranscriptionStatus.IN_PROGRESS
    val hasText = note.currentText.isNotEmpty()
    val hasAudio = note.audioFileName != null
    // Text in a failed or waiting note is only what was recovered so far.
    val bodyText = if (hasText) note.currentText else note.partialText.orEmpty()
    val solid = hasText || note.status == TranscriptionStatus.DONE
    val translated = note.currentTranslation?.takeIf { it.status == TranslationStatus.DONE }
    val rewrite = note.currentRewrite?.takeIf { it.text.isNotBlank() && it.text != bodyText }
    val copyTranslation = translated?.let { t ->
        { onCopyText(listOfNotNull(t.romanization, t.english).joinToString("\n")) }
    }
    val copyRewrite = rewrite?.let { rw -> { onCopyText(rw.text) } }
    // Opens the word breakdown sheet; only for notes with Chinese in them.
    val openBreakdown: (() -> Unit)? =
        if (hasText && isMandarin(bodyText, note.currentTranslation?.language)) {
            { breakdown = BreakdownRequest(bodyText, translated?.english, "en") }
        } else null
    // Same actions as the long-press menu; null where the action doesn't apply.
    val onTap: (() -> Unit)? = if (keyboardMode) {
        (onKeyboardTap ?: { onTypeWith(null) }).takeIf { hasText }
    } else when (tapAction) {
        NoteTapAction.EDIT -> onEdit
        NoteTapAction.COPY -> onCopy
        NoteTapAction.TYPE -> onType?.takeIf { hasText }
        NoteTapAction.COPY_TRANSLATION -> copyTranslation
        NoteTapAction.TRANSLATE -> onTranslate.takeIf { hasText && translated == null }
        NoteTapAction.WORD_BREAKDOWN -> openBreakdown
        NoteTapAction.PIN -> onTogglePin
        NoteTapAction.HISTORY -> onHistory
        NoteTapAction.PLAY -> onPlay.takeIf { hasAudio }
        NoteTapAction.SHARE -> onShare.takeIf { hasAudio }
        NoteTapAction.RETRANSCRIBE -> onRetranscribe.takeIf { hasAudio && engineStatus == EngineStatus.Ready && !working }
        NoteTapAction.ARCHIVE -> onArchive
        NoteTapAction.DELETE -> onDelete
        NoteTapAction.NOTHING -> null
    }

    var pickTarget by remember { mutableStateOf(false) }
    if (pickTarget) {
        TranslateTargetSheet(
            onPick = { target ->
                pickTarget = false
                onTranslateTo?.invoke(target)
            },
            onDismiss = { pickTarget = false },
        )
    }

    // Swipe: horizontal only, so the list still scrolls vertically and a tap
    // still reaches the bubble. The row is a trigger-and-return gesture: it
    // slides with the finger, fires on release past the threshold, and springs
    // back; the action itself updates the list.
    val scope = rememberCoroutineScope()
    val swipeOffset = remember { Animatable(0f) }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeThreshold = with(density) { 72.dp.toPx() }
    val swipeMax = with(density) { 128.dp.toPx() }
    // Set while a swipe is in flight (and while it springs back), so the
    // release that ends a swipe can't also count as a tap.
    var swiping by remember { mutableStateOf(false) }
    var dragTarget by remember { mutableFloatStateOf(0f) }
    val swipeDrag = rememberDraggableState { delta ->
        dragTarget = (dragTarget + delta).coerceIn(-swipeMax, swipeMax)
        scope.launch { swipeOffset.snapTo(dragTarget) }
    }
    val swipeModifier = Modifier
        .offset { IntOffset(swipeOffset.value.roundToInt(), 0) }
        .draggable(
            state = swipeDrag,
            orientation = Orientation.Horizontal,
            onDragStarted = {
                swiping = true
                dragTarget = swipeOffset.value
            },
            onDragStopped = {
                val dragged = dragTarget
                dragTarget = 0f
                if (abs(dragged) >= swipeThreshold) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (dragged > 0f) {
                        onTogglePin()
                    } else when (swipeLeftAction) {
                        SwipeLeftAction.ARCHIVE -> onArchive()
                        SwipeLeftAction.DELETE -> onDelete()
                        SwipeLeftAction.EDIT -> onEdit()
                    }
                }
                swipeOffset.animateTo(0f, tween(durationMillis = 180))
                swiping = false
            },
        )

    breakdown?.let { WordBreakdownSheet(it, onDismiss = { breakdown = null }) }
    Column(BubbleStartInset, horizontalAlignment = Alignment.End) {
        Box {
            Column(
                Modifier
                    .then(swipeModifier)
                    .background(if (solid) colors.primary else colors.surfaceVariant, BubbleShape)
                    .then(if (failed) Modifier.border(1.5.dp, colors.error, BubbleShape) else Modifier)
                    .combinedClickable(
                        onClickLabel = (if (keyboardMode) "Type on the computer" else tapAction.label).takeIf { onTap != null },
                        onClick = { if (!swiping) onTap?.invoke() },
                        onLongClickLabel = if (keyboardMode) "Type with a rewrite" else null,
                        onLongClick = { if (!swiping) menuOpen = true },
                        // Only while a keyboard is connected, so a single tap
                        // otherwise edits without waiting out a double-tap.
                        // Keyboard mode already types on a single tap.
                        onDoubleClick = (onType?.takeIf { hasText && !keyboardMode })?.let { type -> { if (!swiping) type() } },
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                val textColor = if (solid) colors.onPrimary else colors.onSurfaceVariant
                val translation = note.currentTranslation.takeIf { hasText }
                if (bodyText.isNotEmpty()) {
                    TextWithTranslation(bodyText, translation, textColor, highlightTerms, onTranslate)
                } else if (note.status == TranscriptionStatus.DONE) {
                    Text("No speech detected", color = textColor.copy(alpha = 0.8f), fontStyle = FontStyle.Italic)
                }
                rewrite?.let { rw ->
                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = textColor.copy(alpha = 0.3f))
                    RewriteSection(rw, textColor, bodyText)
                }
                if (!hasText || working) {
                    StatusLine(note, engineStatus, textColor, onRetranscribe)
                }
                if (polishing && hasText && !working) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        CircularProgressIndicator(Modifier.size(12.dp), color = textColor, strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Polishing with ${Qwen3AsrEngine.DISPLAY_NAME}…",
                            color = textColor,
                            style = MaterialTheme.typography.labelMedium,
                            fontStyle = FontStyle.Italic,
                        )
                    }
                }
                if (matchedInEarlierRevision) {
                    Text(
                        "Matched an earlier version · open history",
                        color = textColor.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.labelSmall,
                        fontStyle = FontStyle.Italic,
                        modifier = Modifier.padding(top = 4.dp).clickable(onClick = onHistory),
                    )
                }
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                // Keyboard mode: the rewrites come first; the usual actions follow below.
                if (keyboardMode && hasText) {
                    Text(
                        "Type on the computer",
                        style = MaterialTheme.typography.labelMedium,
                        color = KeyboardBlue,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                    MenuItem("As dictated", Icons.Default.Keyboard) { menuOpen = false; onTypeWith(null) }
                    typePrompts.forEach { (label, instruction) ->
                        MenuItem(label, Icons.Default.AutoAwesome) { menuOpen = false; onTypeWith(instruction) }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                }
                MenuItem("Copy", Icons.Default.ContentCopy) { menuOpen = false; onCopy() }
                if (onType != null && note.currentText.isNotBlank() && !keyboardMode) {
                    MenuItem("Type on paired device", Icons.Default.Keyboard) { menuOpen = false; onType() }
                }
                if (copyTranslation != null) {
                    MenuItem("Copy translation", Icons.Default.Translate) {
                        menuOpen = false
                        copyTranslation()
                    }
                } else if (hasText) {
                    MenuItem("Translate to English", Icons.Default.Translate) { menuOpen = false; onTranslate() }
                }
                if (hasText && onTranslateTo != null) {
                    MenuItem("Translate to\u2026", Icons.Default.Translate) {
                        menuOpen = false
                        pickTarget = true
                    }
                }
                if (hasText && isMandarin(bodyText, note.currentTranslation?.language)) {
                    MenuItem("Word breakdown", Icons.Default.Translate) {
                        menuOpen = false
                        breakdown = BreakdownRequest(bodyText, translated?.english, "en")
                    }
                }
                if (copyRewrite != null) {
                    MenuItem("Copy rewrite", Icons.Default.Keyboard) {
                        menuOpen = false
                        copyRewrite()
                    }
                }
                MenuItem(if (note.pinned) "Unpin" else "Pin", Icons.Default.PushPin) { menuOpen = false; onTogglePin() }
                MenuItem("Edit", Icons.Default.Edit) { menuOpen = false; onEdit() }
                MenuItem("Revision history", Icons.Default.History) { menuOpen = false; onHistory() }
                if (onMergeWithPrevious != null) {
                    MenuItem("Merge with previous note", Icons.AutoMirrored.Filled.MergeType, enabled = !working) {
                        menuOpen = false; onMergeWithPrevious()
                    }
                }
                if (onUndoMerge != null) {
                    MenuItem("Undo merge", Icons.AutoMirrored.Filled.CallSplit) { menuOpen = false; onUndoMerge() }
                }
                if (hasAudio) {
                    MenuItem(if (isPlaying) "Stop playback" else "Play recording", if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow) {
                        menuOpen = false; onPlay()
                    }
                    MenuItem("Share recording", Icons.Default.Share) { menuOpen = false; onShare() }
                    MenuItem(
                        if (hasText) "Re-transcribe" else "Retry transcription",
                        Icons.Default.Refresh,
                        enabled = engineStatus == EngineStatus.Ready && !working,
                    ) { menuOpen = false; onRetranscribe() }
                }
                MenuItem(if (note.archived) "Unarchive" else "Archive", if (note.archived) Icons.Default.Unarchive else Icons.Default.Archive) {
                    menuOpen = false; onArchive()
                }
                MenuItem("Delete", Icons.Default.Delete, tint = colors.error) { menuOpen = false; onDelete() }
            }
            // Swipe feedback: a pill on the side being dragged toward, fading in
            // with the drag. Left = the chosen action, right = pin.
            val dx = swipeOffset.value
            if (dx != 0f) {
                val frac = (abs(dx) / swipeThreshold).coerceIn(0f, 1f)
                val toLeft = dx < 0f
                val deleting = toLeft && swipeLeftAction == SwipeLeftAction.DELETE
                val tint = if (deleting) colors.error else colors.primary
                val onTint = if (deleting) colors.onError else colors.onPrimary
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .align(if (toLeft) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 8.dp)
                        .background(tint.copy(alpha = 0.92f * frac), RoundedCornerShape(50))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Icon(
                        if (toLeft) {
                            when (swipeLeftAction) {
                                SwipeLeftAction.ARCHIVE -> Icons.Default.Archive
                                SwipeLeftAction.DELETE -> Icons.Default.Delete
                                SwipeLeftAction.EDIT -> Icons.Default.Edit
                            }
                        } else {
                            Icons.Default.PushPin
                        },
                        contentDescription = null,
                        tint = onTint.copy(alpha = frac),
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (toLeft) swipeLeftAction.label else "Pin",
                        style = MaterialTheme.typography.labelSmall,
                        color = onTint.copy(alpha = frac),
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (note.pinned) {
                Icon(Icons.Default.PushPin, contentDescription = "Pinned", modifier = Modifier.size(12.dp), tint = colors.primary)
                Spacer(Modifier.width(3.dp))
                Text("Pinned", style = MaterialTheme.typography.labelSmall, color = colors.primary, maxLines = 1)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                metadata(note),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (compact) {
                if (note.pinned) {
                    Icon(Icons.Default.PushPin, contentDescription = "Pinned", modifier = Modifier.padding(horizontal = 4.dp).size(14.dp), tint = colors.primary)
                }
                SmallAction(Icons.Default.ContentCopy, "Copy", onCopy)
                return@Row
            }
            IconButton(onClick = onTogglePin, modifier = Modifier.size(32.dp)) {
                Icon(
                    if (note.pinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                    contentDescription = if (note.pinned) "Unpin" else "Pin",
                    modifier = Modifier.size(16.dp),
                    tint = if (note.pinned) colors.primary else colors.onSurfaceVariant,
                )
            }
            if (hasAudio) {
                SmallAction(if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow, if (isPlaying) "Stop" else "Play", onPlay)
            }
            SmallAction(Icons.Default.ContentCopy, "Copy", onCopy)
            SmallAction(Icons.Default.Edit, "Edit", onEdit)
            SmallAction(Icons.Default.History, "Revision history", onHistory)
            if (note.revisions.size > 1) {
                Text("${note.revisions.size}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** Pinyin above a Mandarin transcript, so it reads as annotation over the characters. */
@Composable
private fun PinyinLine(pinyin: String, color: Color, highlightTerms: List<String>) {
    Text(
        highlighted(pinyin, highlightTerms),
        color = color.copy(alpha = 0.85f),
        fontStyle = FontStyle.Italic,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(bottom = 2.dp),
    )
}

/**
 * A note's words. When the note tells speakers apart ("Speaker 1: …" paragraphs), each
 * one gets its speaker's colour and name above it, the way conversation mode shows
 * turns; otherwise the text is drawn as it always was.
 */
@Composable
private fun CaptionBodyText(text: String, color: Color, highlightTerms: List<String>) {
    val lines = remember(text) { CaptionLines.parse(text) }
    if (lines.none { it.speaker != null }) {
        Text(highlighted(text, highlightTerms), color = color)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        lines.forEach { line ->
            val speakerColor = line.speaker?.let { SpeakerColors[it % SpeakerColors.size] }
            Column {
                val label = line.label
                if (label != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(5.dp).background(speakerColor ?: color, CircleShape))
                        Spacer(Modifier.width(5.dp))
                        Text(label, style = MaterialTheme.typography.labelSmall, color = speakerColor ?: color)
                    }
                    Spacer(Modifier.height(1.dp))
                }
                Text(highlighted(line.text, highlightTerms), color = color)
            }
        }
    }
}

/**
 * The transcript and, for speech that wasn't English, its romanisation
 * (pinyin for Mandarin) and English translation. Side by side when there's
 * room (landscape, tablets), stacked on a phone held upright.
 */
@Composable
internal fun TextWithTranslation(
    text: String,
    translation: NoteTranslation?,
    color: Color,
    highlightTerms: List<String>,
    onRetry: () -> Unit,
) {
    // Mandarin always gets its pinyin: the translation's when there is one,
    // else worked out here (no translation yet, translation off, or still live).
    val pinyin = remember(text, translation?.romanization, translation?.language) {
        translation?.romanization ?: DeviceRomanizer.mandarinPinyin(text, translation?.language)
    }
    // Also collapses notes saved before this check existed. Remembered: it compares
    // every word with every word, and the list redraws often.
    val sameWords = remember(translation?.english, text) { TextSimilarity.nearlySame(translation?.english, text) }
    if (translation == null || translation.status == TranslationStatus.NOT_NEEDED || sameWords) {
        Column {
            pinyin?.let { PinyinLine(it, color, highlightTerms) }
            CaptionBodyText(text, color, highlightTerms)
        }
        return
    }
    val original: @Composable () -> Unit = {
        Column {
            translation.language?.let { LanguageLabel(LanguageTags.displayName(it), color) }
            pinyin?.let { PinyinLine(it, color, highlightTerms) }
            CaptionBodyText(text, color, highlightTerms)
        }
    }
    val english: @Composable () -> Unit = {
        Column {
            LanguageLabel("English", color)
            when (translation.status) {
                TranslationStatus.DONE -> {
                    // A long, nearly all-English transcript: only the words that changed.
                    val spots = remember(text, translation.english) {
                        TranslationFocus.spots(text, translation.english.orEmpty())
                    }
                    if (spots == null) {
                        Text(highlighted(translation.english.orEmpty(), highlightTerms), color = color)
                    } else {
                        TranslationSpots(spots, text, translation, color)
                    }
                }
                TranslationStatus.PENDING -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(12.dp), color = color, strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Translating…", color = color, fontStyle = FontStyle.Italic, style = MaterialTheme.typography.bodyMedium)
                }
                TranslationStatus.FAILED -> Column {
                    Text(
                        translation.error ?: "Translation failed.",
                        color = color.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                    )
                    TextButton(onClick = onRetry, contentPadding = PaddingValues(0.dp)) {
                        Icon(Icons.Default.Refresh, null, Modifier.size(16.dp), tint = color)
                        Spacer(Modifier.width(4.dp))
                        Text("Retry translation", color = color)
                    }
                }
                TranslationStatus.NOT_NEEDED -> {}
            }
        }
    }
    BoxWithConstraints {
        if (maxWidth >= 480.dp) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.weight(1f)) { original() }
                VerticalDivider(Modifier.padding(horizontal = 12.dp), color = color.copy(alpha = 0.3f))
                Box(Modifier.weight(1f)) { english() }
            }
        } else {
            Column {
                original()
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = color.copy(alpha = 0.3f))
                english()
            }
        }
    }
}

/**
 * Each changed place as "…the 市场 to buy…" over "…the market to buy…", the
 * changed words in bold, and a link to the full translation.
 */
@Composable
private fun TranslationSpots(
    spots: List<TranslationFocus.Spot>,
    text: String,
    translation: NoteTranslation,
    color: Color,
) {
    var showFull by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        spots.forEach { spot ->
            Column {
                Text(
                    focused(spot.original, spot.originalFocus),
                    color = color.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(focused(spot.english, spot.englishFocus), color = color)
            }
        }
        TextButton(onClick = { showFull = true }, contentPadding = PaddingValues(0.dp)) {
            Text("Full translation", color = color)
        }
    }
    if (showFull) {
        AlertDialog(
            onDismissRequest = { showFull = false },
            confirmButton = { TextButton(onClick = { showFull = false }) { Text("Close") } },
            title = { Text("Full translation") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val onSurface = MaterialTheme.colorScheme.onSurface
                    translation.language?.let { LanguageLabel(LanguageTags.displayName(it), onSurface) }
                    Text(text)
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    LanguageLabel("English", onSurface)
                    Text(translation.english.orEmpty())
                }
            },
        )
    }
}

private fun focused(text: String, focus: IntRange): AnnotatedString = buildAnnotatedString {
    append(text)
    if (!focus.isEmpty()) addStyle(SpanStyle(fontWeight = FontWeight.Bold), focus.first, focus.last + 1)
}

@Composable
private fun LanguageLabel(name: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 2.dp)) {
        Icon(Icons.Default.Translate, null, Modifier.size(12.dp), tint = color.copy(alpha = 0.7f))
        Spacer(Modifier.width(4.dp))
        Text(name.uppercase(), color = color.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * The difference between the spoken [original] and the model's [rewritten]
 * text, as one annotated string: removed words struck through, added words
 * highlighted, unchanged words plain. With nothing changed the rewrite is
 * drawn without decoration.
 */
@Composable
internal fun DiffText(original: String, rewritten: String, color: Color, modifier: Modifier = Modifier) {
    // A rewrite redraws on every streamed word, and a long note's diff is too slow
    // for the main thread there: short ones are worked out on the spot, long ones on
    // a worker while the last diff (or the plain rewrite) stays on screen.
    val quick = remember(original, rewritten) {
        if (TextDiff.isQuick(original, rewritten)) TextDiff.diff(original, rewritten) else null
    }
    var slow by remember { mutableStateOf<List<DiffSpan>?>(null) }
    LaunchedEffect(original, rewritten) {
        if (quick == null) slow = withContext(Dispatchers.Default) { TextDiff.diff(original, rewritten) }
    }
    val spans = quick ?: slow
    if (spans == null || spans.all { it is DiffSpan.Unchanged }) {
        Text(rewritten, color = color, modifier = modifier)
        return
    }
    val annotated = buildAnnotatedString {
        spans.forEach { span ->
            when (span) {
                is DiffSpan.Unchanged -> append(span.text)
                is DiffSpan.Removed -> withStyle(
                    SpanStyle(
                        color = color.copy(alpha = 0.55f),
                        textDecoration = TextDecoration.LineThrough,
                    ),
                ) { append(span.text) }
                is DiffSpan.Added -> withStyle(
                    SpanStyle(
                        background = color.copy(alpha = 0.22f),
                        textDecoration = TextDecoration.Underline,
                    ),
                ) { append(span.text) }
            }
        }
    }
    Text(annotated, color = color, modifier = modifier)
}

/** The LLM's rewrite of a note, shown below the transcript like a translation. */
@Composable
private fun RewriteSection(rewrite: NoteRewrite, color: Color, original: String) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 2.dp)) {
            Icon(Icons.Default.Keyboard, null, Modifier.size(12.dp), tint = color.copy(alpha = 0.7f))
            Spacer(Modifier.width(4.dp))
            Text((rewrite.prompt ?: "Rewritten").uppercase(), color = color.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
        }
        DiffText(original, rewrite.text, color)
    }
}

/** [text] with every search-term match emphasised. */
private fun highlighted(text: String, terms: List<String>): AnnotatedString {
    val ranges = NoteSearch.matchRanges(text, terms)
    if (ranges.isEmpty()) return AnnotatedString(text)
    val style = SpanStyle(
        background = Color(0xFFFFEB3B).copy(alpha = 0.55f),
        color = Color.Black,
        fontWeight = FontWeight.SemiBold,
    )
    return buildAnnotatedString {
        append(text)
        ranges.forEach { addStyle(style, it.first, it.last + 1) }
    }
}

/** "Waiting for model", "Transcribing…" or "Failed · Retry" under a bubble's text. */
@Composable
private fun StatusLine(note: Note, engineStatus: EngineStatus, color: Color, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        when (note.status) {
            TranscriptionStatus.IN_PROGRESS -> {
                CircularProgressIndicator(Modifier.size(12.dp), color = color, strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text("Transcribing…", color = color, style = MaterialTheme.typography.labelMedium, fontStyle = FontStyle.Italic)
            }
            TranscriptionStatus.PENDING, TranscriptionStatus.RECORDING -> {
                Icon(Icons.Default.Schedule, null, Modifier.size(14.dp), tint = color)
                Spacer(Modifier.width(6.dp))
                val why = when (engineStatus) {
                    is EngineStatus.Loading -> if (engineStatus.downloading) "model downloading ${(engineStatus.progress * 100).toInt()}%" else "model loading"
                    is EngineStatus.Failed -> "model failed to load"
                    else -> "queued"
                }
                Text("Audio saved · waiting ($why)", color = color, style = MaterialTheme.typography.labelMedium)
            }
            TranscriptionStatus.FAILED -> {
                Column {
                    Text(
                        "Transcription failed · audio saved",
                        color = colors.error,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    note.lastError?.let {
                        Text(it, color = color, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    }
                    TextButton(
                        onClick = onRetry,
                        enabled = engineStatus == EngineStatus.Ready,
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Default.Refresh, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (engineStatus == EngineStatus.Ready) "Retry" else "Retry when model is ready")
                    }
                }
            }
            TranscriptionStatus.DONE -> {}
        }
    }
}

/** Languages offered by "Translate to…": the ones people dictating usually want. */
private val TRANSLATE_TARGETS = listOf(
    "en" to "English", "zh" to "中文 (简体)", "zh-Hant" to "中文 (繁體)", "ja" to "日本語", "ko" to "한국어",
    "es" to "Español", "fr" to "Français", "de" to "Deutsch", "it" to "Italiano", "pt" to "Português",
    "ru" to "Русский", "ar" to "العربية", "hi" to "हिन्दी", "th" to "ไทย", "vi" to "Tiếng Việt",
    "id" to "Bahasa Indonesia", "ms" to "Bahasa Melayu", "tr" to "Türkçe", "nl" to "Nederlands",
    "pl" to "Polski", "uk" to "Українська", "sv" to "Svenska", "da" to "Dansk", "fi" to "Suomi",
    "no" to "Norsk", "cs" to "Čeština", "el" to "Ελληνικά", "he" to "עברית", "fa" to "فارسی",
    "ur" to "اردو", "bn" to "বাংলা", "ta" to "தமிழ்", "ro" to "Română", "hu" to "Magyar",
)

/**
 * Picks the language to translate a note into. The models are Google ML Kit's
 * on-device packs, one per pair, downloaded the first time that pair is used.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun TranslateTargetSheet(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(
                "Translate into",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            TRANSLATE_TARGETS.forEach { (code, name) ->
                DropdownMenuItem(
                    text = { Text(name) },
                    trailingIcon = {
                        Text(code, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    },
                    onClick = { onPick(code) },
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun MenuItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label, color = if (tint != Color.Unspecified) tint else Color.Unspecified) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = if (tint != Color.Unspecified) tint else MaterialTheme.colorScheme.onSurface) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun SmallAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun metadata(note: Note): String {
    val parts = mutableListOf(
        DateUtils.getRelativeTimeSpanString(note.createdAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    )
    if (note.durationSeconds > 0) parts += DateUtils.formatElapsedTime(note.durationSeconds.toLong())
    note.revisions.lastOrNull()?.source?.takeIf { it != RevisionSource.TRANSCRIPTION }?.let { parts += it.label.lowercase() }
    if (note.archived) parts += "archived"
    return parts.joinToString(" · ")
}

/**
 * The model's version of what is being said, under the live transcript: a quiet
 * row of dots while it waits (the model is loading, or thinking), then the words
 * as they are written with a caret while it is still going. Words already settled
 * never change again.
 */
@Composable
private fun LiveTransformSection(transform: RecordingController.LiveTransform, color: Color, original: String) {
    val muted = color.copy(alpha = 0.7f)
    Column(Modifier.padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 2.dp)) {
            Icon(Icons.Default.AutoAwesome, null, Modifier.size(12.dp), tint = muted)
            Spacer(Modifier.width(4.dp))
            Text(
                transform.label.ifBlank { "Rewrite" }.uppercase(),
                color = muted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        val status = transform.status
        val text = transform.text
        when {
            status == RecordingController.LiveTransform.Status.FAILED && text.isEmpty() -> Text(
                "Couldn't rewrite this.",
                color = muted,
                fontStyle = FontStyle.Italic,
                style = MaterialTheme.typography.bodyMedium,
            )
            // Settled words stay put while the rest is redone, so the text only ever
            // grows: dots for "still working", a caret for "words arriving now".
            text.isEmpty() -> WaitingDots(color)
            else -> Row(verticalAlignment = Alignment.Bottom) {
                DiffText(original, text, color)
                when (status) {
                    RecordingController.LiveTransform.Status.WRITING -> WritingCaret(color)
                    RecordingController.LiveTransform.Status.WAITING -> WaitingDots(color)
                    else -> Unit
                }
            }
        }
    }
}

/** Three dots that breathe in turn, rather than a spinner: the model is working on it. */
@Composable
private fun WaitingDots(color: Color) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 3.dp),
    ) {
        repeat(3) { index ->
            val alpha by rememberInfiniteTransition(label = "dots").animateFloat(
                initialValue = 0.18f,
                targetValue = 0.95f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 520, delayMillis = index * 165),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot-$index",
            )
            Box(Modifier.size(5.dp).background(color.copy(alpha = alpha), CircleShape))
        }
    }
}

/** A thin blinking bar after the text while the model is still writing. */
@Composable
private fun WritingCaret(color: Color) {
    val alpha by rememberInfiniteTransition(label = "caret").animateFloat(
        initialValue = 0.9f,
        targetValue = 0.1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 550), RepeatMode.Reverse),
        label = "caret-alpha",
    )
    Box(Modifier.padding(start = 2.dp, bottom = 3.dp).width(2.dp).height(15.dp).background(color.copy(alpha = alpha)))
}

/** The bubble for the recording in progress; text streams in live. */
@Composable
fun LiveBubble(state: RecordingController.UiState) {
    val colors = MaterialTheme.colorScheme
    val text = state.liveText.ifEmpty {
        when (val s = state.engineStatus) {
            EngineStatus.Ready -> "Listening…"
            is EngineStatus.Loading ->
                if (s.downloading) "Recording… downloading model ${(s.progress * 100).toInt()}%" else "Recording… loading model"
            is EngineStatus.Failed -> "Recording… (model unavailable)"
            EngineStatus.Idle -> "Recording…"
        }
    }
    Column(BubbleStartInset, horizontalAlignment = Alignment.End) {
        Box(
            Modifier
                .background(colors.surfaceVariant, BubbleShape)
                .border(1.5.dp, recordingColor(state).copy(alpha = 0.6f), BubbleShape)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (state.liveText.isEmpty()) {
                Text(text, color = colors.onSurfaceVariant, fontStyle = FontStyle.Italic)
            } else if (state.liveTransform != null) {
                // Original (with its pinyin); the model's version takes the translation's place.
                Column {
                    TextWithTranslation(state.liveText, null, colors.onSurface, emptyList(), onRetry = {})
                    LiveTransformSection(state.liveTransform, colors.onSurface, state.liveText)
                }
            } else {
                // Original, pinyin and English update together as you speak.
                TextWithTranslation(state.liveText, state.liveTranslation, colors.onSurface, emptyList(), onRetry = {})
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(top = 6.dp),
        ) {
            if (state.isRecording) {
                PulsingDot(size = 8.dp, color = recordingColor(state))
                Text(
                    "Live" + (if (state.keyboardMode) " · keyboard mode" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = recordingColor(state),
                )
            } else {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                Text("Finishing transcript…", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** Chinese characters read as Mandarin (not Japanese or Cantonese). */
private fun isMandarin(text: String, language: String?): Boolean =
    language !in setOf("ja", "yue", "ko") && LanguageTags.containsHan(text) && !LanguageTags.containsKana(text)
