package com.voicepad.app.ui

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.SnackbarHost
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteStore
import com.voicepad.app.data.PinBoard

/**
 * A whole screen for pinned notes: titled cards, grouped into collections,
 * in your own order, with several selected at once to file, copy or unpin.
 * Opening a card shows the full note with every action the main list has
 * ([noteContent] draws it, so the two never drift apart).
 *
 * Your pins come first. Below them, apart, are the model's suggestions:
 * unpinned notes it found open tasks in (with the scan-all setting on). A pin
 * marks every pinned card and is the one tap to unpin it, with an undo.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PinnedScreen(
    notes: List<Note>,
    store: NoteStore,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Draws a note in full; the lambda pins or unpins it with this screen's undo. */
    noteContent: @Composable (Note, () -> Unit) -> Unit,
    /** To-dos, reminders and events found by the on-device model; null hides them. */
    tasks: TaskActions? = null,
    /** With the scan-all-notes setting on — or a manual scan cued ([scan]) —
     *  unpinned notes the model found open tasks in join the board too. */
    scanAllNotes: Boolean = false,
    /** The task reader's state and controls; null hides the activity strip. */
    scan: TaskScanUi? = null,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        var sort by rememberSaveable { mutableStateOf(PinBoard.Sort.MINE) }
        var grid by rememberSaveable { mutableStateOf(true) }
        var collection by rememberSaveable { mutableStateOf<String?>(null) }
        var searchOpen by rememberSaveable { mutableStateOf(false) }
        var query by rememberSaveable { mutableStateOf("") }
        var selected by remember { mutableStateOf(setOf<String>()) }
        var openId by remember { mutableStateOf<String?>(null) }
        var renameId by remember { mutableStateOf<String?>(null) }
        var fileIds by remember { mutableStateOf<Set<String>?>(null) }
        var editCollection by remember { mutableStateOf<String?>(null) }
        var sortMenu by remember { mutableStateOf(false) }
        var activityOpen by remember { mutableStateOf(false) }

        val collections = remember(notes) { PinBoard.collections(notes) }
        // A collection whose last note left it is gone: fall back to All.
        LaunchedEffect(collections, collection) {
            if (collection != null && collections.none { it.first == collection }) collection = null
        }
        val pinUndo = rememberPinUndo(store)
        // Suggestions come from unpinned notes the model found open tasks in.
        // The scan-all setting makes the reader walk every note; a manual scan
        // does the same, so cueing one shows its suggestions too.
        val manualScan = scan?.state?.manual == true
        val showSuggestions = PinBoard.suggestionsShown(scanAllNotes, manualScan)
        val board = remember(notes, sort, collection, query, showSuggestions) { PinBoard.board(notes, sort, collection, query, showSuggestions) }
        val shown = board.pinned
        val suggested = board.suggested
        // Every pinned note in your own order. The "All" chip counts it, and
        // moving reorders against it, so the indices never mismatch.
        // Suggestions are never part of the order: they aren't pinned.
        val everyone = remember(notes) { PinBoard.pinned(notes, PinBoard.Sort.MINE) }
        val boardCount = everyone.size
        val anySuggestions = remember(notes, showSuggestions) {
            showSuggestions && PinBoard.board(notes, PinBoard.Sort.MINE, scanAllNotes = true).suggested.isNotEmpty()
        }
        val selecting = selected.isNotEmpty()
        // Moving only makes sense in your own order, and on the whole list or one collection.
        val canMove = sort == PinBoard.Sort.MINE && query.isBlank()

        fun move(id: String, delta: Int) {
            val visible = shown.map { it.id }
            store.setPinOrder(PinBoard.mergeOrder(everyone.map { it.id }, visible, PinBoard.move(shown, id, delta)))
        }

        BackHandler(enabled = selecting || searchOpen) {
            if (selecting) selected = emptySet() else { searchOpen = false; query = "" }
        }

        Scaffold(
            topBar = {
                if (selecting) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        navigationIcon = {
                            IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Default.Close, "Clear selection") }
                        },
                        title = { Text("${selected.size} selected") },
                        actions = {
                            IconButton(onClick = { selected = (shown + suggested).map { it.id }.toSet() }) {
                                Icon(Icons.Default.SelectAll, "Select all")
                            }
                        },
                    )
                } else if (searchOpen) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = { searchOpen = false; query = "" }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search")
                            }
                        },
                        title = {
                            TextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = { Text("Search pinned notes") },
                                singleLine = true,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                                ),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            )
                        },
                    )
                } else {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                        },
                        title = { Text("Pinned") },
                        actions = {
                            IconButton(onClick = { searchOpen = true }) { Icon(Icons.Default.Search, "Search") }
                            Box {
                                IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                    PinBoard.Sort.entries.forEach { s ->
                                        DropdownMenuItem(
                                            text = { Text(s.label) },
                                            leadingIcon = { RadioButton(selected = sort == s, onClick = null) },
                                            onClick = { sort = s; sortMenu = false },
                                        )
                                    }
                                }
                            }
                            IconButton(onClick = { grid = !grid }) {
                                if (grid) Icon(Icons.AutoMirrored.Filled.ViewList, "Show as list")
                                else Icon(Icons.Default.GridView, "Show as grid")
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (selecting) {
                    BottomAppBar {
                        TextButton(onClick = { fileIds = selected }) {
                            Icon(Icons.Default.Folder, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Collections")
                        }
                        TextButton(onClick = {
                            onCopy((shown + suggested).filter { it.id in selected }.joinToString("\n\n") { it.currentText })
                            selected = emptySet()
                        }) {
                            Icon(Icons.Default.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Copy")
                        }
                        Spacer(Modifier.weight(1f))
                        if (suggested.any { it.id in selected }) {
                            TextButton(onClick = { pinUndo.pin(notes, selected); selected = emptySet() }) {
                                Icon(Icons.Default.PushPin, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Pin")
                            }
                        }
                        if (shown.any { it.id in selected }) {
                            TextButton(onClick = { pinUndo.unpin(notes, selected); selected = emptySet() }) {
                                Icon(Icons.Outlined.PushPin, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Unpin")
                            }
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(pinUndo.host) },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (scan != null && !selecting) {
                    TaskScanStrip(
                        notes = notes,
                        scan = scan,
                        onOpen = { activityOpen = true },
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    )
                }
                if (collections.isNotEmpty()) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            FilterChip(
                                selected = collection == null,
                                onClick = { collection = null },
                                label = { Text("All $boardCount") },
                            )
                        }
                        items(collections, key = { it.first }) { (name, count) ->
                            Box {
                                FilterChip(
                                    selected = collection == name,
                                    onClick = { collection = if (collection == name) null else name },
                                    label = { Text("$name $count") },
                                    trailingIcon = if (collection == name) {
                                        {
                                            Icon(
                                                Icons.Default.MoreVert, "Collection options",
                                                Modifier.size(18.dp).clickable { editCollection = name },
                                            )
                                        }
                                    } else null,
                                )
                            }
                        }
                    }
                }
                when {
                    boardCount == 0 && !anySuggestions -> EmptyPinned(
                        "Nothing pinned yet",
                        "Pin a note from its menu, or tap its pin, and it lands here. Pinned notes are never cleaned up or archived.",
                    )
                    board.isEmpty -> EmptyPinned("No matches", if (query.isNotBlank()) "No pinned note matches “${query.trim()}”." else "This collection is empty.")
                    else -> {
                        val card: @Composable (Note) -> Unit = { note ->
                            PinCard(
                                note = note,
                                selected = note.id in selected,
                                selecting = selecting,
                                showCollections = collection == null,
                                canMoveUp = canMove && note.pinned && note.id != shown.firstOrNull()?.id,
                                canMoveDown = canMove && note.pinned && note.id != shown.lastOrNull()?.id,
                                onClick = {
                                    if (selecting) selected = selected.toggled(note.id) else openId = note.id
                                },
                                onLongClick = { selected = selected.toggled(note.id) },
                                onRename = { renameId = note.id },
                                onFile = { fileIds = setOf(note.id) },
                                onMove = { move(note.id, it) },
                                onCopy = { onCopy(note.currentText) },
                                onTogglePin = { pinUndo.toggle(notes, note) },
                                tasks = tasks,
                            )
                        }
                        // Headers only earn their space when there is something to tell apart.
                        val split = suggested.isNotEmpty()
                        val pinnedHeader: @Composable () -> Unit = {
                            SectionHeader(
                                icon = Icons.Default.PushPin,
                                title = "Pinned",
                                count = shown.size,
                                hint = if (shown.isEmpty()) "Nothing pinned here yet. Pin a suggestion below to keep it." else null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        val suggestedHeader: @Composable () -> Unit = {
                            SectionHeader(
                                icon = Icons.Default.AutoAwesome,
                                title = "Suggested from your notes",
                                count = suggested.size,
                                hint = "Open tasks found on your phone in notes you haven't pinned. Tap the pin to keep one.",
                                tint = MaterialTheme.colorScheme.tertiary,
                                topPadding = if (shown.isEmpty()) 0.dp else 14.dp,
                            )
                        }
                        if (grid) {
                            LazyVerticalStaggeredGrid(
                                columns = StaggeredGridCells.Adaptive(170.dp),
                                contentPadding = PaddingValues(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalItemSpacing = 10.dp,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                if (split) item(key = "h-pinned", span = StaggeredGridItemSpan.FullLine) { pinnedHeader() }
                                items(shown, key = { it.id }) { Box(Modifier.animateItem()) { card(it) } }
                                if (split) {
                                    item(key = "h-suggested", span = StaggeredGridItemSpan.FullLine) { Box(Modifier.animateItem()) { suggestedHeader() } }
                                    items(suggested, key = { it.id }) { Box(Modifier.animateItem()) { card(it) } }
                                }
                            }
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                if (split) item(key = "h-pinned") { pinnedHeader() }
                                items(shown, key = { it.id }) { Box(Modifier.animateItem()) { card(it) } }
                                if (split) {
                                    item(key = "h-suggested") { Box(Modifier.animateItem()) { suggestedHeader() } }
                                    items(suggested, key = { it.id }) { Box(Modifier.animateItem()) { card(it) } }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (activityOpen && scan != null) TaskActivitySheet(notes, scan) { activityOpen = false }
        openId?.let { id ->
            val note = notes.firstOrNull { it.id == id }
            if (note == null) {
                openId = null
            } else {
                ModalBottomSheet(
                    onDismissRequest = { openId = null },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                ) {
                    Text(
                        PinBoard.title(note),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                    Box(Modifier.padding(16.dp)) { noteContent(note) { pinUndo.toggle(notes, note) } }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
        renameId?.let { id ->
            notes.firstOrNull { it.id == id }?.let { note ->
                TextPromptDialog(
                    title = "Title",
                    initial = note.title ?: "",
                    placeholder = PinBoard.title(note.copy(title = null)),
                    hint = "Leave it empty to use the note's first words.",
                    confirm = "Save",
                    onDismiss = { renameId = null },
                    onConfirm = { store.setTitle(id, it); renameId = null },
                )
            }
        }
        fileIds?.let { ids ->
            CollectionsDialog(
                notes = notes.filter { it.id in ids },
                existing = collections.map { it.first },
                onToggle = { name, member -> store.setInCollection(ids, name, member) },
                onDismiss = { fileIds = null; selected = emptySet() },
            )
        }
        editCollection?.let { name ->
            CollectionOptionsDialog(
                name = name,
                onRename = { store.renameCollection(name, it); if (collection == name) collection = it.trim(); editCollection = null },
                onDelete = { store.deleteCollection(name); collection = null; editCollection = null },
                onDismiss = { editCollection = null },
            )
        }
    }
}

private fun Set<String>.toggled(id: String) = if (id in this) this - id else this + id

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinCard(
    note: Note,
    selected: Boolean,
    selecting: Boolean,
    showCollections: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRename: () -> Unit,
    onFile: () -> Unit,
    onMove: (Int) -> Unit,
    onCopy: () -> Unit,
    onTogglePin: () -> Unit,
    tasks: TaskActions? = null,
) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // Pinned cards are solid; a suggestion is a lighter, outlined card, so the
    // two read apart at a glance even without the section headers.
    Card(
        colors = CardDefaults.cardColors(
            containerColor = when {
                selected -> colors.secondaryContainer
                note.pinned -> colors.surfaceContainerHigh
                else -> colors.surface
            },
        ),
        border = when {
            selected -> BorderStroke(2.dp, colors.primary)
            note.pinned -> null
            else -> BorderStroke(1.dp, colors.outlineVariant)
        },
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Column(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 12.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selecting) {
                    Icon(
                        if (selected) Icons.Default.CheckCircle else Icons.Outlined.Circle, null,
                        tint = if (selected) colors.primary else colors.outline,
                        modifier = Modifier.padding(end = 8.dp).size(20.dp),
                    )
                }
                Text(
                    PinBoard.title(note),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(top = 6.dp),
                )
                if (!selecting) {
                    IconButton(
                        onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onTogglePin() },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            if (note.pinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                            if (note.pinned) "Unpin" else "Pin",
                            tint = if (note.pinned) colors.primary else colors.outline,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (!selecting) Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.MoreVert, "Note options", tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) }, onClick = { menu = false; onRename() })
                        DropdownMenuItem(text = { Text("Collections…") }, leadingIcon = { Icon(Icons.Default.Folder, null) }, onClick = { menu = false; onFile() })
                        if (canMoveUp) DropdownMenuItem(text = { Text("Move up") }, leadingIcon = { Icon(Icons.Default.ArrowUpward, null) }, onClick = { menu = false; onMove(-1) })
                        if (canMoveDown) DropdownMenuItem(text = { Text("Move down") }, leadingIcon = { Icon(Icons.Default.ArrowDownward, null) }, onClick = { menu = false; onMove(1) })
                        DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = { menu = false; onCopy() })
                        if (tasks != null) DropdownMenuItem(
                            text = { Text(if (note.extraction == null) "Find tasks" else "Find tasks again") },
                            leadingIcon = { Icon(Icons.Default.Checklist, null) },
                            onClick = { menu = false; tasks.find(note.id) },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(if (note.pinned) "Unpin" else "Pin") },
                            leadingIcon = { Icon(if (note.pinned) Icons.Outlined.PushPin else Icons.Default.PushPin, null) },
                            onClick = { menu = false; onTogglePin() },
                        )
                    }
                }
            }
            val body = note.currentText.ifBlank { note.partialText.orEmpty() }
            // The body repeats the title when the title is just its first words: skip those.
            if (body.isNotBlank() && (note.title != null || body.split(Regex("\\s+")).size > 6 || body.length > 16)) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp, end = 10.dp),
                )
            }
            if (tasks != null && !selecting) PinnedTaskList(note, tasks)
            Row(Modifier.padding(top = 8.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    DateUtils.getRelativeTimeSpanString(note.createdAt).toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.outline,
                )
                if (showCollections && note.collections.isNotEmpty()) {
                    Text(
                        "  ·  " + note.collections.joinToString(", "),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    icon: ImageVector,
    title: String,
    count: Int,
    hint: String?,
    tint: Color,
    topPadding: Dp = 0.dp,
) {
    Column(Modifier.fillMaxWidth().padding(top = topPadding, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                modifier = Modifier.padding(start = 6.dp),
            )
            if (count > 0) {
                Text("  $count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            }
        }
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun EmptyPinned(title: String, body: String) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.PushPin, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(40.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Ticks the collections the chosen notes are in; a ticked box applies to all of them. */
@Composable
private fun CollectionsDialog(
    notes: List<Note>,
    existing: List<String>,
    onToggle: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    // Names added here before any note carried them still show as rows.
    var added by remember { mutableStateOf(listOf<String>()) }
    val names = (existing + added).distinct()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (notes.size == 1) "Collections" else "Collections for ${notes.size} notes") },
        text = {
            Column {
                names.forEach { name ->
                    val inAll = notes.isNotEmpty() && notes.all { name in it.collections }
                    val inSome = !inAll && notes.any { name in it.collections }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { onToggle(name, !inAll) },
                    ) {
                        Checkbox(checked = inAll, onCheckedChange = { onToggle(name, it) })
                        Text(name + if (inSome) "  (some)" else "", modifier = Modifier.weight(1f))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        singleLine = true,
                        placeholder = { Text("New collection") },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = newName.isNotBlank(),
                        onClick = {
                            val name = newName.trim()
                            added = added + name
                            onToggle(name, true)
                            newName = ""
                        },
                    ) { Text("Add") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun CollectionOptionsDialog(name: String, onRename: (String) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Collection") },
        text = {
            Column {
                OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Name") })
                Text(
                    "Deleting the collection keeps its notes pinned.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onRename(text) }) { Text("Save") } },
        dismissButton = {
            TextButton(onClick = onDelete) { Text("Delete collection", color = MaterialTheme.colorScheme.error) }
        },
    )
}

@Composable
private fun TextPromptDialog(
    title: String,
    initial: String,
    placeholder: String,
    hint: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
