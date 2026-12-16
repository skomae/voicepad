package com.voicepad.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import android.text.format.DateUtils
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ToggleOff
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.mutableIntStateOf
import com.voicepad.app.data.NoteCleanup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.outlined.HearingDisabled
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.voicepad.app.transcription.EngineChoice
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.delay
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteMerge
import com.voicepad.app.data.NoteSearch
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voicepad.app.CaptureTuning
import com.voicepad.app.data.NoteTime
import com.voicepad.app.data.NoteWindow
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.lazy.itemsIndexed
import com.voicepad.app.RecordingController
import com.voicepad.app.RecordingController.LlmStatus
import com.voicepad.app.llm.LlmPrompt
import com.voicepad.app.RecordingController.EngineStatus
import com.voicepad.app.conversation.ConversationController
import com.voicepad.app.transmit.SinkStatus
import androidx.compose.material.icons.filled.Translate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePadScreen(controller: RecordingController, conversation: ConversationController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val conversationState by conversation.state.collectAsStateWithLifecycle()
    val notes by controller.store.notes.collectAsStateWithLifecycle()
    val finalPassState by controller.finalPass.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val pinUndo = rememberPinUndo(controller.store)

    var editingId by remember { mutableStateOf<String?>(null) }
    /** Words an edit just introduced, offered for a dictionary. */
    var newWords by remember { mutableStateOf<List<String>?>(null) }
    var historyId by remember { mutableStateOf<String?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var showArchive by remember { mutableStateOf(false) }
    var showPinned by remember { mutableStateOf(false) }
    var showUnderTheHood by remember { mutableStateOf(false) }
    // The note model is hot only while this page is open: opening it loads the model and frees
    // the speech models, closing it puts them back before the next recording (see Residency).
    DisposableEffect(showPinned) {
        controller.setPinnedPageVisible(showPinned)
        onDispose { if (showPinned) controller.setPinnedPageVisible(false) }
    }
    var showCleanup by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    val player = remember { AudioPlayer() }
    DisposableEffect(Unit) { onDispose { player.stop() } }

    // Pop-up / split-screen / small windows get a tighter layout. Measured from the
    // window rather than the screen, so a freeform window is sized as it appears.
    val container = LocalWindowInfo.current.containerSize
    val compact = with(LocalDensity.current) {
        container.width.toDp() < 420.dp || container.height.toDp() < 560.dp
    }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val searching = searchActive && query.isNotBlank()
    BackHandler(enabled = searchActive) { searchActive = false; query = "" }
    // The search bar collapses on the first scroll down and returns on scroll
    // up, taking the soft keyboard with it.
    var searchBarVisible by rememberSaveable { mutableStateOf(true) }
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(searchActive) { if (searchActive) searchFocusRequester.requestFocus() }

    val visibleNotes = notes.filter { it.id != state.recordingNoteId && !it.archived }
    val archivedNotes = notes.filter { it.archived }.sortedByDescending { it.archivedAt ?: it.createdAt }
    val pinnedNotes = visibleNotes.filter { it.pinned }.sortedByDescending { it.pinnedAt ?: 0L }
    val otherNotes = visibleNotes.filterNot { it.pinned }
    val results = remember(notes, query, searching) {
        // Search also finds archived notes.
        if (searching) NoteSearch.search(notes.filter { it.id != state.recordingNoteId }, query) else emptyList()
    }
    val terms = remember(query) { NoteSearch.terms(query) }

    val showLive = state.isRecording || state.recordingNoteId != null
    // OLED captions take the whole screen: no bars, no notes, only the words and
    // a small way out. Everything else in this screen steps aside.
    val immersiveCaptions = state.captionView && state.captionOled && showLive && !searching
    val listState = rememberLazyListState()
    // Only the last day is in the list at first; scrolling up adds six hours at a time.
    val noteTimes = remember(visibleNotes) { visibleNotes.map { it.createdAt } }
    var windowStart by rememberSaveable { mutableLongStateOf(NoteWindow.initialStart(noteTimes, System.currentTimeMillis())) }
    val shownNotes = remember(visibleNotes, windowStart) { visibleNotes.filter { it.createdAt >= windowStart } }
    val hasOlder = remember(noteTimes, windowStart) { NoteWindow.hasOlder(noteTimes, windowStart) }
    val needingText = visibleNotes.count { it.needsTranscription }
    val itemCount = (if (hasOlder) 1 else 0) + (if (needingText > 0) 1 else 0) +
        shownNotes.size + (if (showLive) 1 else 0)

    // Follow new notes and live text to the bottom, except while searching. Keyed on the
    // newest note, so earlier notes appearing above don't send the list to the end.
    LaunchedEffect(shownNotes.lastOrNull()?.id, showLive, state.liveText, searching) {
        if (!searching && itemCount > 0) listState.animateScrollToItem(itemCount - 1)
    }
    // Near the top with more behind: add the next six hours. The note at the top of the
    // screen keeps its place, so the earlier ones appear above it unnoticed. (Items are
    // keyed, but when the "Earlier notes" header is the first item the list would anchor on
    // it and stay at the top, loading everything, so the note is anchored by hand.)
    var anchor by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(listState, searching, hasOlder, windowStart, noteTimes) {
        if (searching || !hasOlder) return@LaunchedEffect
        // Only after scrolling up: the list starts at the top for a moment before it
        // jumps to the newest note, and that moment must not load anything.
        snapshotFlow {
            listState.firstVisibleItemIndex <= 2 && listState.layoutInfo.totalItemsCount > 0 &&
                listState.lastScrolledBackward
        }
            .collect { nearTop ->
                if (!nearTop || anchor != null) return@collect
                val shownIds = shownNotes.mapTo(HashSet()) { it.id }
                val top = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key in shownIds }
                if (top != null) anchor = top.key as String to top.offset
                windowStart = NoteWindow.extend(noteTimes, windowStart)
            }
    }
    LaunchedEffect(shownNotes) {
        val (id, offset) = anchor ?: return@LaunchedEffect
        anchor = null
        val index = shownNotes.indexOfFirst { it.id == id }
        if (index < 0) return@LaunchedEffect
        val before = (if (hasOlder) 1 else 0) + (if (needingText > 0) 1 else 0)
        // A note partly off the top has a negative offset; one below the header a positive one.
        listState.scrollToItem(before + index, maxOf(0, -offset))
        if (offset > 0) listState.scrollBy(-offset.toFloat())
    }

    // Hide the search bar on the first scroll down and bring it back on scroll up.
    val focusManager = LocalFocusManager.current
    LaunchedEffect(listState, searchActive) {
        if (!searchActive) {
            searchBarVisible = true
            return@LaunchedEffect
        }
        var lastIndex = listState.firstVisibleItemIndex
        var lastOffset = listState.firstVisibleItemScrollOffset
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                val down = index > lastIndex || (index == lastIndex && offset > lastOffset)
                val up = index < lastIndex || (index == lastIndex && offset < lastOffset)
                if (down && searchBarVisible) {
                    searchBarVisible = false
                    focusManager.clearFocus()
                } else if (up && !searchBarVisible) {
                    searchBarVisible = true
                }
                lastIndex = index
                lastOffset = offset
            }
    }

    // Copying also types the text when a Bluetooth keyboard host is connected.
    fun copy(text: String) {
        copyToClipboard(context, text)
        if (controller.sendToKeyboardIfConnected(text)) {
            Quiet.toast(context, "Copied and typing on ${state.transmitHost ?: "the paired device"}")
        }
    }

    // Keyboard mode's hold-a-note rewrites: the two active prompts, the other presets, then the user's recent ones.
    val typePrompts = remember(state.typePrompt, state.typePrompt2, state.recentPrompts) {
        (listOf(state.typePrompt, state.typePrompt2) + LlmPrompt.PRESETS.map { it.instruction } + state.recentPrompts)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .map { promptLabel(it) to it }
    }

    @Composable
    fun Bubble(
        note: Note,
        highlight: List<String> = emptyList(),
        matchedEarlier: Boolean = false,
        /** The pinned screen pins and unpins with its own undo. */
        onTogglePin: (() -> Unit)? = null,
    ) {
        val hasPrevious = remember(visibleNotes, note.id) { NoteMerge.previousOf(visibleNotes, note.id) != null }
        NoteBubble(
            compact = compact,
            tapAction = state.noteTapAction,
            swipeLeftAction = state.swipeLeftAction,
            note = note,
            engineStatus = state.engineStatus,
            polishing = note.id in finalPassState.polishing,
            isPlaying = player.playingId == note.id,
            highlightTerms = highlight,
            matchedInEarlierRevision = matchedEarlier,
            onCopy = { copy(note.currentText.ifEmpty { note.partialText.orEmpty() }) },
            onEdit = { editingId = note.id },
            onHistory = { historyId = note.id },
            onRetranscribe = { controller.retranscribe(note.id) },
            onTogglePin = onTogglePin ?: { pinUndo.toggle(notes, note) },
            onPlay = { player.toggle(context, note.id, controller.store.audioFile(note)) },
            onShare = { shareRecording(context, controller.store.audioFile(note), note.currentText) },
            onDelete = { confirmDeleteId = note.id },
            onTranslate = { controller.translateNow(note.id) },
            onTranslateTo = { target -> controller.translateNoteTo(note.id, target) },
            onArchive = { if (note.archived) controller.unarchive(note.id) else controller.archive(listOf(note.id)) },
            onCopyText = ::copy,
            onType = if (state.transmitStatus == SinkStatus.CONNECTED) {
                { controller.typeNote(note.id) }
            } else {
                null
            },
            keyboardMode = state.keyboardMode,
            // The hold-a-note rewrite menu is a rewrite affordance: no prompts
            // while rewriting is off (the note still types as dictated).
            typePrompts = if (state.rewriteEnabled) typePrompts else emptyList(),
            onTypeWith = { prompt -> controller.typeNoteWith(note.id, prompt) },
            onKeyboardTap = { controller.retypeNote(note.id) },
            onMergeWithPrevious = if (hasPrevious) {
                { controller.mergeWithPrevious(note.id) }
            } else {
                null
            },
            onUndoMerge = if (controller.canUndoMerge(note)) {
                { controller.undoMerge(note.id) }
            } else {
                null
            },
        )
    }

    Scaffold(
        topBar = {
          if (!immersiveCaptions) Column {
            if (searchActive && searchBarVisible) {
                SearchBar(
                    query = query,
                    onQueryChange = { query = it },
                    onClose = { searchActive = false; query = "" },
                    focusRequester = searchFocusRequester,
                )
            } else {
                val recording = state.isRecording
                val onBar = if (recording) Color.White else MaterialTheme.colorScheme.onSurface
                TopAppBar(
                    // Unmistakable: the whole bar turns red while the mic is on (blue in keyboard mode).
                    colors = if (recording) {
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = recordingColor(state),
                            titleContentColor = Color.White,
                            actionIconContentColor = Color.White,
                            navigationIconContentColor = Color.White,
                        )
                    } else {
                        TopAppBarDefaults.topAppBarColors()
                    },
                    title = {
                        if (recording) RecordingTitle(state, compact) else IdleTitle(compact)
                    },
                    navigationIcon = {
                        ModelSwitcher(controller, state, onBar, compact, onMoreModels = { showSettings = true })
                    },
                    actions = {
                        if (state.captionView) {
                            // Caption mode is on: the CC button takes the conversation
                            // button's place, and opens the black OLED field.
                            IconButton(onClick = { controller.setCaptionOled(true) }) {
                                Icon(Icons.Default.ClosedCaption, contentDescription = "OLED captions", tint = onBar)
                            }
                        } else {
                            IconButton(onClick = { conversation.open() }) {
                                Icon(Icons.Default.Translate, contentDescription = "Conversation mode")
                            }
                        }
                        // No keyboard role on this device: nothing to offer, and Settings says why.
                        if (state.keyboardSupport.showsKeyboard) {
                            KeyboardButton(controller, state, onRecordingBar = recording, onTypeLatest = {
                                val latest = notes.filter { !it.archived && it.currentText.isNotBlank() }
                                    .maxByOrNull { it.createdAt }
                                if (latest != null) {
                                    controller.typeNote(latest.id)
                                } else {
                                    Quiet.toast(context, "No note to type yet.")
                                }
                            })
                        }
                        IconButton(onClick = { searchActive = true }) {
                            Icon(Icons.Default.Search, contentDescription = "Search")
                        }
                        if (!compact) {
                            IconButton(onClick = { showSettings = true }) {
                                Icon(Icons.Default.Settings, contentDescription = "Settings")
                            }
                        }
                        Box {
                            IconButton(onClick = { overflowOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "More")
                            }
                            DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("New note") },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        // Dictated into the live editor, not typed. While a recording
                                        // is already running (the app records when it opens), lap it
                                        // so the new note starts empty.
                                        if (!controller.startLiveNote()) controller.splitLiveNote()
                                    },
                                )
                                HorizontalDivider()
                                if (compact) {
                                    // In a small window this lives here instead of on the bar.
                                    DropdownMenuItem(
                                        text = { Text("Settings") },
                                        leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                        onClick = { overflowOpen = false; showSettings = true },
                                    )
                                    HorizontalDivider()
                                }
                                DropdownMenuItem(
                                    text = { Text("Microphone tuning") },
                                    leadingIcon = { Icon(Icons.Default.Hearing, contentDescription = null) },
                                    trailingIcon = { Text(state.captureTuning.label, style = MaterialTheme.typography.labelSmall) },
                                    onClick = {
                                        val next = CaptureTuning.entries[(state.captureTuning.ordinal + 1) % CaptureTuning.entries.size]
                                        controller.setCaptureTuning(next)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy when done") },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                    trailingIcon = { MenuToggleState(state.copyWhenDone) },
                                    onClick = { controller.setCopyWhenDone(!state.copyWhenDone) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Caption view") },
                                    leadingIcon = { Icon(Icons.Default.ClosedCaption, contentDescription = null) },
                                    trailingIcon = { MenuToggleState(state.captionView) },
                                    onClick = { controller.setCaptionView(!state.captionView) },
                                )
                                if (state.captionView) {
                                    // The CC button takes the conversation button's place in
                                    // the bar, so that mode lives here instead.
                                    DropdownMenuItem(
                                        text = { Text("Conversation mode") },
                                        leadingIcon = { Icon(Icons.Default.Translate, contentDescription = null) },
                                        onClick = { overflowOpen = false; conversation.open() },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Separate speakers") },
                                    leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                                    trailingIcon = { MenuToggleState(state.separateSpeakers) },
                                    onClick = { controller.setSeparateSpeakers(!state.separateSpeakers) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Pinned notes (${pinnedNotes.size})") },
                                    leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
                                    onClick = { overflowOpen = false; showPinned = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Archived notes (${archivedNotes.size})") },
                                    leadingIcon = { Icon(Icons.Default.Archive, contentDescription = null) },
                                    onClick = { overflowOpen = false; showArchive = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Clean up…") },
                                    leadingIcon = { Icon(Icons.Default.CleaningServices, contentDescription = null) },
                                    onClick = { overflowOpen = false; showCleanup = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Export all notes…") },
                                    leadingIcon = { Icon(Icons.Default.FileDownload, contentDescription = null) },
                                    onClick = { overflowOpen = false; showExport = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Import notes…") },
                                    leadingIcon = { Icon(Icons.Default.FileUpload, contentDescription = null) },
                                    onClick = { overflowOpen = false; showImport = true },
                                )

                            }
                        }
                    },
                )
            }
            KeyboardModeStrip(state)
          }
        },
        bottomBar = { if (!immersiveCaptions) RecordBar(controller, state, compact, pinnedNotes.size) { showPinned = true } },
        snackbarHost = { SnackbarHost(pinUndo.host) },
    ) { padding ->
        if (immersiveCaptions) {
            CaptionStage(
                controller = controller,
                state = state,
                earlier = otherNotes.filter { it.currentText.isNotBlank() }.sortedBy { it.createdAt }.takeLast(8),
                modifier = Modifier.fillMaxSize(),
            )
        } else Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .then(if (state.isRecording) Modifier.border(3.dp, recordingColor(state).copy(alpha = 0.6f)) else Modifier)
        ) {
            if (!searching && visibleNotes.isEmpty() && !showLive) {
                EmptyState(Modifier.align(Alignment.Center))
            }
            if (searching && results.isEmpty()) {
                Text(
                    "No notes match \u201c${query.trim()}\u201d.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                )
            }
            // Caption view: while recording, a teleprompter of the speech instead of the notes.
            if (state.captionView && showLive && !searching) {
                CaptionStage(
                    controller = controller,
                    state = state,
                    earlier = otherNotes.filter { it.currentText.isNotBlank() }.sortedBy { it.createdAt }.takeLast(8),
                    modifier = Modifier.fillMaxSize(),
                )
            } else LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (searching) {
                    if (results.isNotEmpty()) {
                        item(key = "results-header") {
                            SectionHeader(if (results.size == 1) "1 result" else "${results.size} results")
                        }
                    }
                    items(results, key = { "result-" + it.note.id }) { result ->
                        Bubble(
                            result.note,
                            highlight = terms,
                            matchedEarlier = result.matchedIn == NoteSearch.MatchedIn.EARLIER_REVISION,
                        )
                    }
                    return@LazyColumn
                }
                if (hasOlder) {
                    item(key = "older") {
                        Text(
                            "Earlier notes\u2026",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            textAlign = TextAlign.Center,
                            // Tappable too, for a list too short to scroll.
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClickLabel = "Show earlier notes") {
                                    windowStart = NoteWindow.extend(noteTimes, windowStart)
                                }
                                .padding(vertical = 8.dp),
                        )
                    }
                }
                if (needingText > 0) {
                    item(key = "retry-banner") {
                        RetryBanner(needingText, state.engineStatus, onRetryAll = controller::retryAll)
                    }
                }
                val now = System.currentTimeMillis()
                itemsIndexed(shownNotes, key = { _, note -> note.id }) { i, note ->
                    // Inside the note's own item, so list positions (and scrolling to the end) don't change.
                    val divider = NoteTime.divider(shownNotes.getOrNull(i - 1)?.createdAt, note.createdAt, now)
                    if (divider != null) {
                        Column {
                            TimeDivider(divider)
                            Spacer(Modifier.height(10.dp))
                            Bubble(note)
                        }
                    } else {
                        Bubble(note)
                    }
                }
                if (showLive) {
                    item(key = "live") {
                        // Tap the words being transcribed to edit them while you keep talking.
                        Box(
                            Modifier.clickable(
                                enabled = state.isRecording,
                                onClickLabel = "Edit while recording",
                            ) { controller.beginLiveEdit() },
                        ) { LiveBubble(state) }
                    }
                }
            }
        }
    }

    editingId?.let { id ->
        controller.store.note(id)?.let { note ->
            EditNoteDialog(
                initialText = note.currentText,
                transformedText = note.rewrite?.text,
                onDismiss = { editingId = null },
                onSave = { text ->
                    val before = note.currentText
                    controller.store.addRevision(id, text, com.voicepad.app.data.RevisionSource.EDIT)
                    editingId = null
                    // Offer the words this edit brought in for a dictionary.
                    newWords = com.voicepad.app.data.DictionaryWords
                        .newWords(before, text, known = controller.dictionaries.allWords())
                        .takeIf { it.isNotEmpty() }
                },
            )
        }
    }
    newWords?.let { words ->
        SaveWordsDialog(words, controller.dictionaries, onDismiss = { newWords = null })
    }
    historyId?.let { id ->
        notes.firstOrNull { it.id == id }?.let { note ->
            HistorySheet(
                note = note,
                onCopy = ::copy,
                onRestore = { controller.store.restore(id, it) },
                onDismiss = { historyId = null },
            )
        }
    }
    confirmDeleteId?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmDeleteId = null },
            title = { Text("Delete recording?") },
            text = { Text("This permanently deletes the audio and every revision of its transcript.") },
            confirmButton = {
                TextButton(onClick = {
                    if (player.playingId == id) player.stop()
                    controller.delete(listOf(id))
                    confirmDeleteId = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteId = null }) { Text("Cancel") } },
        )
    }
    if (showSettings) {
        SettingsSheet(
            controller, state,
            openOnUnfold = conversationState.settings.openOnUnfold,
            onOpenOnUnfoldChange = conversation::setOpenOnUnfold,
            onDismiss = { showSettings = false },
        )
    }
    if (state.showSetup) {
        SetupSheet(
            controller = controller,
            state = state,
            onDismiss = { controller.dismissSetup() },
        )
    }
    if (showPinned) {
        PinnedScreen(
            notes = notes,
            store = controller.store,
            onCopy = ::copy,
            onDismiss = { showPinned = false },
            noteContent = { note, togglePin -> Bubble(note, onTogglePin = togglePin) },
            scanAllNotes = state.scanAllNotes,
            scan = TaskScanUi(
                state = state.taskScan,
                modelOn = state.llmEnabled,
                modelLine = state.llmChoice.displayName + " · " + when (val l = state.llmStatus) {
                    is LlmStatus.Ready -> "loaded"
                    is LlmStatus.Loading -> if (l.downloading) "downloading %.0f%%".format(l.progress * 100) else "loading %.0f%%".format(l.progress * 100)
                    is LlmStatus.Failed -> "couldn't load: ${l.message}"
                    LlmStatus.Idle -> "not loaded yet (loads when there's a note to read)"
                },
                readsAllNotes = state.scanAllNotes,
                threads = com.voicepad.app.ThreadBudget.threadsFor(recordingActive = state.isRecording && !state.micPaused),
                cores = com.voicepad.app.ThreadBudget.cores,
                alsoBusy = buildList {
                    if (state.isRecording) add("Recording: ${state.activeEngine.shortName} is transcribing live, and task reading waits.")
                    val polishing = finalPassState.polishing.size
                    if (polishing > 0) add("The final pass is polishing $polishing ${if (polishing == 1) "note" else "notes"}.")
                    val waiting = notes.count { it.needsTranscription && !it.archived }
                    if (waiting > 0) add("$waiting ${if (waiting == 1) "recording is" else "recordings are"} waiting to be transcribed.")
                    if (state.llmStatus is LlmStatus.Loading) add("Loading the on-device model into memory.")
                },
                scanAll = controller::scanAllNow,
                stop = controller::stopScan,
                openUnderTheHood = { showUnderTheHood = true },
                recording = state.isRecording,
                recordingPaused = state.micPaused,
                toggleRecordingPause = { controller.setMicPaused(!controller.state.value.micPaused) },
            ),
            tasks = TaskActions(
                find = controller::findTasks,
                setDone = controller::setTaskDone,
                dismiss = controller::dismissTask,
                setReminder = controller::setTaskReminder,
            ),
        )
    }
    if (showUnderTheHood) UnderTheHoodScreen(controller, state) { showUnderTheHood = false }
    if (showArchive) {
        ModalBottomSheet(onDismissRequest = { showArchive = false }) {
            Text(
                "Archived notes",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Text(
                "Audio is kept compressed. Long-press a note to unarchive or delete it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            if (archivedNotes.isEmpty()) {
                Text("Nothing archived yet.", modifier = Modifier.padding(20.dp))
            }
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(archivedNotes, key = { "archived-" + it.id }) { Bubble(it) }
            }
        }
    }
    if (state.liveEditNoteId != null) {
        LiveEditSheet(controller, state)
    }
    if (showExport) {
        ExportDialog(controller, onDismiss = { showExport = false })
    }
    if (showImport) {
        ImportDialog(controller, onDismiss = { showImport = false })
    }
    if (state.pendingSend != null) {
        KeyboardSendSheet(controller, state)
    }
    if (showCleanup) {
        CleanupDialog(controller, onDismiss = { showCleanup = false })
    }
}

/** Archive, compress, delete empty, or delete notes older than 1, 7 or 30 days (or any age). */
@Composable
private fun CleanupDialog(controller: RecordingController, onDismiss: () -> Unit) {
    var action by remember { mutableStateOf(NoteCleanup.Action.ARCHIVE) }
    var days by remember { mutableIntStateOf(7) }
    val matches = remember(action, days) { controller.cleanupCandidates(action, days) }
    val count = matches.size
    val sizes = remember(matches, action) {
        if (action == NoteCleanup.Action.COMPRESS || action == NoteCleanup.Action.ARCHIVE) controller.audioSizes(matches) else null
    }
    val destructive = action == NoteCleanup.Action.DELETE || action == NoteCleanup.Action.DELETE_EMPTY ||
        action == NoteCleanup.Action.DELETE_AUDIO
    val notes = "$count note${if (count == 1) "" else "s"}"
    fun mb(bytes: Long) = if (bytes >= 10_000_000) "${bytes / 1_000_000} MB" else "%.1f MB".format(bytes / 1_000_000.0)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clean up notes") },
        text = {
            Column {
                Text("Notes older than:", style = MaterialTheme.typography.bodyMedium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState()),
                ) {
                    listOf(0 to "Any age", 1 to "1 day", 7 to "7 days", 30 to "30 days").forEach { (d, label) ->
                        FilterChip(selected = days == d, onClick = { days = d }, label = { Text(label) })
                    }
                }
                listOf(
                    listOf(NoteCleanup.Action.ARCHIVE to Icons.Default.Archive, NoteCleanup.Action.COMPRESS to Icons.Default.Compress),
                    listOf(NoteCleanup.Action.DELETE_AUDIO to Icons.Default.MicOff, NoteCleanup.Action.DELETE_EMPTY to Icons.Default.DeleteSweep),
                    listOf(NoteCleanup.Action.DELETE to Icons.Default.Delete),
                ).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (a, icon) ->
                            FilterChip(
                                selected = action == a,
                                onClick = { action = a },
                                label = { Text(a.label) },
                                leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    when {
                        count == 0 -> "No notes match."
                        action == NoteCleanup.Action.ARCHIVE ->
                            "$notes will be archived: hidden from the list, audio compressed to about a tenth of its size."
                        action == NoteCleanup.Action.COMPRESS ->
                            "$notes will have their audio compressed and stay in the list."
                        action == NoteCleanup.Action.DELETE_EMPTY ->
                            "$notes with no speech (\u201cNo speech detected\u201d) and their audio will be permanently deleted."
                        action == NoteCleanup.Action.DELETE_AUDIO ->
                            "$notes will lose their recording permanently. The notes, their text and translations stay."
                        else -> "$notes and their audio will be permanently deleted."
                    },
                    color = if (destructive && count > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (sizes != null && count > 0 && sizes.first > sizes.second) {
                    Text(
                        "Audio: ${mb(sizes.first)} \u2192 about ${mb(sizes.second)}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Text(
                    when (action) {
                        NoteCleanup.Action.COMPRESS -> "Includes pinned notes. Each file is checked before the original is removed."
                        NoteCleanup.Action.DELETE_EMPTY -> "Pinned notes and recordings still waiting for transcription are kept."
                        NoteCleanup.Action.DELETE_AUDIO -> "Only notes that have their text; pinned notes keep their audio."
                        else -> "Pinned notes are never touched."
                    } + if (action == NoteCleanup.Action.COMPRESS || action == NoteCleanup.Action.DELETE_EMPTY ||
                        action == NoteCleanup.Action.DELETE_AUDIO
                    ) {
                        " To do this automatically, see Settings \u2192 Automatic clean-up."
                    } else {
                        ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = count > 0,
                onClick = {
                    controller.cleanUp(action, days)
                    onDismiss()
                },
            ) {
                Text(
                    when (action) {
                        NoteCleanup.Action.ARCHIVE -> "Archive $count"
                        NoteCleanup.Action.COMPRESS -> "Compress $count"
                        NoteCleanup.Action.DELETE_AUDIO -> "Delete audio of $count"
                        else -> "Delete $count"
                    },
                    color = if (destructive && count > 0) MaterialTheme.colorScheme.error else Color.Unspecified,
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ModelSwitcher(
    controller: RecordingController,
    state: RecordingController.UiState,
    color: Color,
    compact: Boolean,
    onMoreModels: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(start = 8.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { open = true }
                .padding(horizontal = 4.dp, vertical = 6.dp)
                .semantics { contentDescription = "Model: ${state.activeEngine.shortName}. Tap to switch." },
        ) {
            // Small windows show just the model's status; the name is in the menu.
            EngineStatusBadge(state, color = color, showName = !compact)
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                "Downloaded models",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            val installed = ModelFeature.entries.filter { it.engine in state.installedEngines }
            if (installed.isEmpty()) {
                Text(
                    "None yet — the first one is downloading.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            installed.forEach { feature ->
                val choice = feature.engine
                val active = choice == state.activeEngine
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(feature.title, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                            Text(feature.modelLine, style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    leadingIcon = {
                        if (active) Icon(Icons.Default.Check, contentDescription = "In use")
                        else Spacer(Modifier.size(24.dp))
                    },
                    onClick = {
                        open = false
                        controller.selectModel(choice)
                    },
                )
            }
            HorizontalDivider()

            DropdownMenuItem(
                text = { Text("More models…") },
                leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null) },
                onClick = {
                    open = false
                    onMoreModels()
                },
            )
        }
    }
}

/**
 * State glyph for menu rows that used to carry a Switch. NEVER put a Switch — or any
 * widget that queries intrinsics during measure, which material3 Switch's ThumbNode
 * does — inside a DropdownMenu: the menu content is measured under
 * width(IntrinsicSize.Max), and the nested intrinsic query livelocks the remeasure
 * loop (~30 s main-thread ANR on v419, 2026-12-13 20:02). The upstream fix
 * (compose-multiplatform-core #3735) is not in any stable release yet, and the pinned
 * compose-bom:2025.12.01 does not contain it. A fixed-size wrapper does NOT help:
 * SizeNode's intrinsic functions delegate to the child. Revisit when a compose-bom
 * ships the livelock fix. The row's onClick still toggles the state.
 */
@Composable
private fun MenuToggleState(on: Boolean) {
    Icon(if (on) Icons.Default.ToggleOn else Icons.Default.ToggleOff, contentDescription = null)
}

/** Top bar title while recording: pulsing dot, REC, elapsed time, part number. */
@Composable
private fun RecordingTitle(state: RecordingController.UiState, compact: Boolean) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.startedAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    val elapsed = state.startedAt?.let {
        DateUtils.formatElapsedTime(((now - it) / 1000).coerceAtLeast(0))
    } ?: ""
    Row(verticalAlignment = Alignment.CenterVertically) {
        PulsingDot(color = Color.White, size = 12.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            if (compact) elapsed else "REC  $elapsed",
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** Top bar title when the mic is off. */
@Composable
private fun IdleTitle(compact: Boolean) {
    if (compact) {
        Text("VoicePad", maxLines = 1, softWrap = false)
        return
    }
    Column {
        Text("VoicePad", maxLines = 1, softWrap = false)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.MicOff, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            Text("Not recording", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit, focusRequester: FocusRequester) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search") }
        },
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search all notes and revisions") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
            )
        },
        actions = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Default.Clear, contentDescription = "Clear") }
            }
        },
    )
}

@Composable
private fun SectionHeader(title: String, icon: ImageVector? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(6.dp))
        }
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

/** Shown above the list while any recording still needs text. */
@Composable
private fun RetryBanner(count: Int, engineStatus: EngineStatus, onRetryAll: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (count == 1) "1 recording is saved and waiting for text." else "$count recordings are saved and waiting for text.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetryAll, enabled = engineStatus == EngineStatus.Ready) { Text("Retry all") }
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            Icons.Default.Mic, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "Opening VoicePad starts recording.\nYour words appear here as you speak.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun EngineStatusBadge(
    state: RecordingController.UiState,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    showName: Boolean = true,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        when (val status = state.engineStatus) {
            EngineStatus.Idle -> {}
            is EngineStatus.Loading -> {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = color)
                Spacer(Modifier.width(4.dp))
                if (status.downloading) Text("${(status.progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = color)
            }
            EngineStatus.Ready -> Icon(
                Icons.Default.CheckCircle, contentDescription = "Model ready",
                tint = Color(0xFF2E7D32), modifier = Modifier.size(16.dp),
            )
            is EngineStatus.Failed -> Icon(
                Icons.Default.Warning, contentDescription = "Model failed",
                tint = Color(0xFFEF6C00), modifier = Modifier.size(16.dp),
            )
        }
        if (showName) {
            Spacer(Modifier.width(4.dp))
            Text(
                state.activeEngine.shortName,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                maxLines = 1,
            )
        }
    }
}

fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("VoicePad", text))
    Quiet.toast(context, "Copied")
}

/** Used to keep bubbles from spanning the full width. */
internal val BubbleStartInset = Modifier.fillMaxWidth().padding(start = 40.dp)

/** A chat-style time line between notes ("12 min later", "Yesterday 9:12 AM"). */
@Composable
private fun TimeDivider(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.outline,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}
