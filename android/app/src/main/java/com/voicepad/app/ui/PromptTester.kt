package com.voicepad.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.voicepad.app.RecordingController
import com.voicepad.app.RecordingController.LlmStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Try a prompt here, in Settings: run [prompt] on some text and watch the
 * model's reply come in, with how long it took. [prompt] is whatever is in
 * the prompt field, so a draft can be tried before it's put to use.
 */
@Composable
fun PromptTester(
    controller: RecordingController,
    state: RecordingController.UiState,
    prompt: String,
) {
    val scope = rememberCoroutineScope()
    var sample by remember { mutableStateOf(controller.latestNote()?.currentText ?: SAMPLE) }
    var reply by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var firstAt by remember { mutableLongStateOf(0L) }
    var endedAt by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(0L) }
    val running = job?.isActive == true

    // A clock for the running time while the reply is still coming.
    LaunchedEffect(running) {
        while (running && isActive) {
            now = System.currentTimeMillis()
            delay(100)
        }
    }

    fun run() {
        job?.cancel()
        reply = ""
        error = null
        firstAt = 0L
        endedAt = 0L
        startedAt = System.currentTimeMillis()
        job = scope.launch {
            try {
                controller.tryPrompt(
                    sample, prompt,
                    onChunk = { piece ->
                        if (firstAt == 0L) firstAt = System.currentTimeMillis()
                        reply += piece
                    },
                    onReset = { reply = "" },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e.toString()
            } finally {
                endedAt = System.currentTimeMillis()
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 12.dp)) {
        SettingTitle(
            "Try it",
            info = "Runs the prompt above on this text with the on-device model, right here, so you can " +
                "compare prompts and models without recording. It uses the prompt as it is in the field, " +
                "even before “Use this prompt”, and your dictionary words, like a real rewrite.",
            style = MaterialTheme.typography.titleSmall,
        )
        OutlinedTextField(
            value = sample,
            onValueChange = { sample = it },
            label = { Text("Text to rewrite") },
            minLines = 2,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running) {
                OutlinedButton(onClick = { job?.cancel() }) { Text("Stop") }
            } else {
                Button(onClick = ::run, enabled = sample.isNotBlank() && prompt.isNotBlank()) { Text("Run prompt") }
            }
            TextButton(onClick = { controller.latestNote()?.let { sample = it.currentText } }) { Text("Latest note") }
            TextButton(onClick = { sample = SAMPLE }) { Text("Example") }
        }

        val end = if (running) now else endedAt
        val status = when {
            running && state.llmStatus is LlmStatus.Loading -> (state.llmStatus as LlmStatus.Loading).let {
                if (it.downloading) "Downloading ${state.llmChoice.shortName}… ${(it.progress * 100).toInt()}%"
                else "Loading ${state.llmChoice.shortName}…"
            }
            running && firstAt == 0L -> "${state.llmChoice.shortName} is reading… ${seconds(end - startedAt)}"
            startedAt == 0L -> null
            else -> buildList {
                add(state.llmChoice.shortName)
                if (firstAt > 0) add("first words ${seconds(firstAt - startedAt)}")
                add("${seconds(end - startedAt)} ${if (running) "so far" else "in all"}")
                val writing = (end - firstAt).coerceAtLeast(1)
                if (firstAt > 0 && reply.isNotEmpty()) add("${(reply.length * 1000L / writing)} characters/s")
                if (!running && job?.isCancelled == true && error == null) add("stopped")
            }.joinToString(" · ")
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (reply.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(reply, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
                }
            }
            if (!running && reply.trim() == sample.trim()) {
                Text(
                    "The reply is the same as the text: the prompt changed nothing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun seconds(millis: Long) = String.format(Locale.US, "%.1f s", millis.coerceAtLeast(0) / 1000.0)

/** Something to try before there are notes: dictation with the usual slips. */
private const val SAMPLE =
    "um so I was thinking we could uh meet on tuesday at like three and go over the the budget numbers " +
        "before the review because honestly they still look kind of off to me"
