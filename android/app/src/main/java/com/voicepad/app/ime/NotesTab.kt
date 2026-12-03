package com.voicepad.app.ime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteSearch
import java.text.DateFormat
import java.util.Date

@Composable
fun NotesTab(notes: List<Note>, onCommit: (String) -> Unit) {
    var query by remember { mutableStateOf("") }

    // No query: everything, newest first. With a query: fuzzy subsequence
    // match, best (tightest) match first, newest among equals.
    val results: List<Note> = if (query.isBlank()) {
        notes.filter { !it.archived && it.currentText.isNotBlank() }
            .sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.createdAt })
    } else {
        NoteSearch.fuzzySearch(notes.filter { !it.archived && it.currentText.isNotBlank() }, query).map { it.first }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = query.ifBlank { "Type to find notes" },
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (query.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (query.isNotEmpty()) {
                Text(
                    text = "\u2715",
                    modifier = Modifier
                        .clickable { query = "" }
                        .padding(start = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        if (results.isEmpty()) {
            Text(
                text = if (query.isBlank()) "No notes yet" else "No notes match",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 24.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(results, key = { it.id }) { note ->
                    NoteRow(note, onCommit)
                    HorizontalDivider()
                }
            }
        }

        // One scrollable row: a-z, 0-9, space, delete.
        Row(
            Modifier
                .fillMaxWidth()
                .height(44.dp)
                .horizontalScroll(rememberScrollState()),
        ) {
            ("abcdefghijklmnopqrstuvwxyz0123456789").forEach { c ->
                Key(label = c.toString(), modifier = Modifier.width(30.dp), onClick = { query += c })
            }
            Key(label = " ", modifier = Modifier.width(48.dp), onClick = { query += " " })
            Key(label = "\u232B", modifier = Modifier.width(36.dp), onClick = { query = query.dropLast(1) })
        }
    }
}

@Composable
private fun NoteRow(note: Note, onCommit: (String) -> Unit) {
    var showAbsolute by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable { onCommit(note.currentText) }
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = note.currentText.take(200),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = (if (note.pinned) "\u2713 " else "") +
                if (showAbsolute) DateFormat.getDateTimeInstance().format(Date(note.createdAt))
                else relativeTime(note.createdAt, System.currentTimeMillis()),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.clickable { showAbsolute = !showAbsolute },
        )
    }
}

private fun relativeTime(createdAt: Long, now: Long): String {
    val s = (now - createdAt) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60}m ago"
        s < 86400 -> "${s / 3600}h ago"
        s < 604800 -> "${s / 86400}d ago"
        s < 2592000 -> "${s / 604800}w ago"
        else -> "${s / 2592000}mo ago"
    }
}
