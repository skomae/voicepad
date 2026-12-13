package com.voicepad.app.llm

import android.content.Context
import com.voicepad.app.transcription.ModelDownloads
import com.voicepad.app.transcription.ModelFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Downloads and caches one GGUF model per [LlmChoice] into app storage. */
class LlmModelManager(private val context: Context) {
    private val downloads = ModelDownloads.get(context)
    private val modelsDir = File(context.filesDir, "llm").apply { mkdirs() }

    fun file(choice: LlmChoice) = File(modelsDir, choice.fileName)

    fun isInstalled(choice: LlmChoice) =
        file(choice).exists() && File(modelsDir, choice.fileName + ".complete").exists()

    /**
     * Puts the GGUF in place, ready to be loaded with [ModelDownloads.load], which checks it
     * behind that; [progress] reports 0..1. What arrived of a broken-off download is kept and
     * continued the next time.
     */
    suspend fun install(
        choice: LlmChoice,
        beforeNetwork: suspend () -> Unit = {},
        progress: (Double) -> Unit,
    ) = downloads.alone(choice.model.path) {
        withContext(Dispatchers.IO) {
            if (isInstalled(choice)) return@withContext
            val target = file(choice)
            val marker = File(target.path + ".complete")
            val folder = ModelFolder.get(context)
            // A copy kept in the user's model folder (e.g. from before a reinstall) beats downloading.
            if (!target.exists() && folder.restore(choice.model.path, target)) {
                marker.writeText(choice.fileName)
                progress(1.0)
                return@withContext
            }
            // Only now does it need the network: the user may want to wait for Wi-Fi.
            if (target.length() != choice.bytes) beforeNetwork()
            val whole = downloads.fetch(choice.source, target, choice.displayName, progress)
            marker.writeText(choice.fileName)
            downloads.whenWhole(listOf(whole)) { folder.saveLater(choice.model.path, target) }
        }
    }
}
