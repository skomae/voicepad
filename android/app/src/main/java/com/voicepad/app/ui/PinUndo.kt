package com.voicepad.app.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteStore
import com.voicepad.app.data.PinBoard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Pins and unpins with an Undo on a snackbar. An unpinned note drops out of the
 * board and can be hard to find again, so the undo puts it back exactly where it
 * was: same pin time, same place in your order.
 */
class PinUndo(
    private val store: NoteStore,
    val host: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    fun unpin(notes: List<Note>, ids: Collection<String>) {
        val snapshot = PinBoard.snapshot(notes, ids)
        if (snapshot.isEmpty()) return
        store.setPinned(snapshot.map { it.id }, false)
        val what = if (snapshot.size == 1) {
            notes.firstOrNull { it.id == snapshot[0].id }?.let { "“${PinBoard.title(it, maxWords = 4)}”" } ?: "Note"
        } else {
            "${snapshot.size} notes"
        }
        show("Unpinned $what") { store.restorePins(snapshot) }
    }

    fun pin(notes: List<Note>, ids: Collection<String>) {
        val set = ids.toSet()
        val newly = notes.filter { it.id in set && !it.pinned }.map { it.id }
        if (newly.isEmpty()) return
        store.setPinned(newly, true)
        show(if (newly.size == 1) "Pinned" else "Pinned ${newly.size} notes") { store.setPinned(newly, false) }
    }

    fun toggle(notes: List<Note>, note: Note) =
        if (note.pinned) unpin(notes, listOf(note.id)) else pin(notes, listOf(note.id))

    private fun show(message: String, undo: () -> Unit) {
        scope.launch {
            // One undo at a time: a newer change replaces the older offer.
            host.currentSnackbarData?.dismiss()
            val result = host.showSnackbar(message, actionLabel = "Undo", withDismissAction = true, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }
}

@Composable
fun rememberPinUndo(store: NoteStore): PinUndo {
    val host = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    return remember(store, host, scope) { PinUndo(store, host, scope) }
}
