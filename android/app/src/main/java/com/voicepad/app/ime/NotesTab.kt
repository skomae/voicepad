package com.voicepad.app.ime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteSearch
import java.text.DateFormat
import java.util.Date

@Composable
fun NotesTab(notes: List<Note>, onCommit: (String) -> Unit, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }

    val results: List<Note> = if (query.isBlank()) {
        notes.filter { !it.archived }
            .sortedWith(compareByDescending<Note> { it.pinned }.thenByDescending { it.createdAt })
    } else {
        NoteSearch.search(notes.filter { !it.archived }, query).map { it.note }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("Search notes") },
            )
            Text(
                text = "\u2715",
                modifier = Modifier
                    .clickable { onClose() }
                    .padding(start = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        }

        if (results.isEmpty()) {
            Text(
                text = "No notes match",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = 24.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(results, key = { it.id }) { note ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onCommit(note.currentText) }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = note.currentText.take(80).ifBlank { "(empty)" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = (if (note.pinned) "\u2713 " else "") +
                                DateFormat.getDateTimeInstance().format(Date(note.createdAt)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
