package com.voicepad.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.voicepad.app.RecordingController

/**
 * Imports notes from another VoicePad export: the ZIP "Export all notes…"
 * writes, or its notes.json. Notes already in this app are skipped, new ones
 * are added with their text, revisions, tasks and — when the ZIP carries them
 * — their recordings.
 */
@Composable
fun ImportDialog(controller: RecordingController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Any file type: exports are ZIPs, and a strict picker filter greys out a
    // notes.json that another app gave a nonstandard MIME type. The importer
    // tells the user plainly when the picked file isn't a VoicePad export.
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            Toast.makeText(context, "Importing…", Toast.LENGTH_SHORT).show()
            controller.importNotes(uri) { message ->
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import notes") },
        text = {
            Column {
                Text(
                    "Reads a VoicePad notes export: a ZIP saved by “Export all notes…” on another phone, " +
                        "or its notes.json. Notes you already have are skipped, so importing the same file " +
                        "twice adds nothing. Recordings in the ZIP come along when it has them.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { open.launch(arrayOf("*/*")) }) { Text("Choose a file") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
