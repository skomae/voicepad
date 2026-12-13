package com.voicepad.app.transcription

import android.content.Context
import com.voicepad.app.DebugLog
import com.voicepad.models.ModelSource
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

/** Downloads and unpacks sherpa-onnx model archives into app storage. */
class ModelManager(private val context: Context) {
    private val downloads = ModelDownloads.get(context)
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }

    fun directory(choice: EngineChoice) = directory(choice.archive)

    /** Folder of the model unpacked from the release asset [archive]. */
    fun directory(archive: String) = File(modelsDir, archive)

    fun isInstalled(choice: EngineChoice) = choice.components.all { isInstalled(it.archive) }

    fun isInstalled(archive: String) = File(directory(archive), ".complete").exists()

    /** Deletes [choice]'s model folders (e.g. after they failed to load) so they download fresh. */
    fun discard(choice: EngineChoice) = choice.components.forEach { discard(it.archive) }

    fun discard(archive: String) {
        directory(archive).deleteRecursively()
        downloads.discard(downloads.staged("$archive.tar.bz2"))
    }

    /** Downloads every archive [choice] needs; [progress] reports 0..1 across all of them. */
    suspend fun install(
        choice: EngineChoice,
        beforeNetwork: suspend (EngineChoice) -> Unit = {},
        progress: (Double) -> Unit,
    ) {
        val parts = choice.components
        downloads.together(choice.displayName) { together ->
            parts.forEachIndexed { i, part ->
                installOne(part, { together.clear { beforeNetwork(it) } }) { p -> progress((i + p) / parts.size) }
            }
        }
        progress(1.0)
    }

    private suspend fun installOne(
        choice: EngineChoice,
        beforeNetwork: suspend (EngineChoice) -> Unit,
        progress: (Double) -> Unit,
    ) = install(choice.archive, choice.source, choice.displayName, ::wanted, { beforeNetwork(choice) }, progress = progress)

    /**
     * Unpacks the .tar.bz2 at [source] into the folder for [archive] while it
     * downloads, keeping only the files [keep] accepts (by name; folders inside
     * the archive are flattened). [progress] reports 0..1, [title] is for the
     * notification. What arrived of a broken-off download is kept and continued.
     */
    suspend fun install(
        archive: String,
        source: ModelSource,
        title: String,
        keep: (String) -> Boolean,
        beforeNetwork: suspend () -> Unit = {},
        /** Files the model can't load without; checked before it counts as installed. */
        required: List<String> = emptyList(),
        progress: (Double) -> Unit,
    ) = alone(archive) {
        if (isInstalled(archive)) return@alone
        val target = directory(archive)
        val folder = ModelFolder.get(context)
        val inFolder = ModelArchivePaths.directory(ModelArchivePaths.MODELS, archive)
        // A copy kept in the user's model folder (e.g. from before a reinstall) beats downloading.
        if (folder.restore(inFolder, target)) {
            val missing = missing(target, required)
            if (missing == null) {
                progress(1.0)
                return@alone
            }
            // A copy marked whole that isn't (say, only its marker): it would be restored, fail
            // to load and be restored again forever. Drop it and download a good one instead.
            DebugLog.w(TAG, "$archive in the model folder is incomplete ($missing); downloading instead")
            target.deleteRecursively()
            folder.drop(inFolder)
        }
        // A .tar.bz2 copied into that folder by hand: the way in when the
        // download site can't be reached. Unpacked exactly as a download is.
        if (installFromFolderArchive(archive, target, keep, required, folder, progress)) {
            progress(1.0)
            return@alone
        }
        // Only now does it need the network: the user may want to wait for Wi-Fi.
        beforeNetwork()
        downloads.fetchAndUnpack(source, target, title, progress) { TarBz2.unpack(it, target, keep, flatten = true) }
        finish(archive, target, required, folder)
        progress(1.0)
    }

    /** One install of a model at a time: a second caller waits, and finds it installed. */
    private suspend fun alone(archive: String, block: suspend () -> Unit) =
        downloads.alone(ModelArchivePaths.directory(ModelArchivePaths.MODELS, archive)) { withContext(Dispatchers.IO) { block() } }

    /** One plain file of a model that isn't published as an archive. */
    data class RemoteFile(val name: String, val source: ModelSource)

    /**
     * Downloads [files] into the folder for [archive]. They can be loaded at once, with
     * [ModelDownloads.load], which checks them behind that. Files already fetched by an
     * interrupted install are kept.
     */
    suspend fun installFiles(
        archive: String,
        files: List<RemoteFile>,
        title: String,
        beforeNetwork: suspend () -> Unit = {},
        progress: (Double) -> Unit,
    ) = alone(archive) {
        if (isInstalled(archive)) return@alone
        val target = directory(archive)
        val folder = ModelFolder.get(context)
        val inFolder = ModelArchivePaths.directory(ModelArchivePaths.MODELS, archive)
        fun whole() = files.all { File(target, it.name).length() == it.source.bytes }
        downloads.together(title) { together ->
            if (!whole()) {
                if (folder.restore(inFolder, target)) {
                    if (whole()) {
                        progress(1.0)
                        return@together
                    }
                    DebugLog.w(TAG, "$archive in the model folder is incomplete; downloading instead")
                    File(target, ".complete").delete()
                    folder.drop(inFolder)
                }
                target.mkdirs()
                together.clear(beforeNetwork)
            }
            val total = files.sumOf { it.source.bytes ?: 0 }
            var before = 0L
            val arrived = mutableListOf<Deferred<Boolean>>()
            for (file in files) {
                val bytes = file.source.bytes ?: 0
                val dest = File(target, file.name)
                if (dest.length() != bytes) {
                    val done = before
                    arrived += downloads.fetch(file.source, dest, title) { p -> progress(((done + p * bytes) / total).coerceAtMost(0.999)) }
                }
                before += bytes
            }
            markComplete(archive, target, files.map { it.name })
            downloads.whenWhole(arrived) { folder.saveLater(inFolder, target) }
            progress(1.0)
        }
    }

    /**
     * Unpacks `models/<archive>.tar.bz2` from the user's folder into [target],
     * then mirrors the result back as the unpacked directory, so the next
     * install takes the fast path above. False when the folder holds no such
     * file or it can't be unpacked: the caller downloads instead.
     */
    private suspend fun installFromFolderArchive(
        archive: String,
        target: File,
        keep: (String) -> Boolean,
        required: List<String>,
        folder: ModelFolder,
        progress: (Double) -> Unit,
    ): Boolean {
        val raw = File(context.cacheDir, "$archive.tar.bz2")
        raw.delete()
        if (!folder.restore(ModelArchivePaths.rawArchive(ModelArchivePaths.MODELS, archive), raw, writeMarker = false)) return false
        return try {
            target.deleteRecursively()
            target.mkdirs()
            val total = raw.length()
            val counting = CountingInputStream(raw.inputStream().buffered(1 shl 16)) { read ->
                if (total > 0) progress((read.toDouble() / total).coerceAtMost(0.999))
            }
            counting.use { TarBz2.unpack(it, target, keep, flatten = true) }
            finish(archive, target, required, folder)
            true
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Damaged, or not one of ours: leave nothing half-installed and download instead.
            target.deleteRecursively()
            false
        } finally {
            raw.delete()
        }
    }

    /**
     * Writes the marker last, then copies the model into the user's folder for next time.
     * A download cut short can end without an error, so the files are checked first: a
     * model without them must never be marked whole (or copied to the folder as whole).
     */
    private fun finish(archive: String, target: File, required: List<String>, folder: ModelFolder) {
        markComplete(archive, target, required)
        folder.saveLater(ModelArchivePaths.directory(ModelArchivePaths.MODELS, archive), target)
    }

    private fun markComplete(archive: String, target: File, required: List<String>) {
        missing(target, required)?.let { error("The download was incomplete: $it.") }
        File(target, ".complete").writeText(archive)
    }

    /** What [target] lacks to be a whole model, or null: some files, and every one in [required]. */
    private fun missing(target: File, required: List<String>): String? {
        val names = target.listFiles()?.filter { it.isFile && it.name != ".complete" && !ModelDownloads.isNote(it.name) && it.length() > 0 }?.map { it.name }.orEmpty()
        if (names.isEmpty()) return "no model files"
        return required.filterNot { it in names }.takeIf { it.isNotEmpty() }?.joinToString(prefix = "missing ")
    }

    private fun wanted(name: String): Boolean =
        name.endsWith("tokens.txt") || name.endsWith(".int8.onnx")

    private class CountingInputStream(
        input: InputStream,
        private val onRead: (Long) -> Unit,
    ) : FilterInputStream(input) {
        private var count = 0L
        private var lastReported = 0L

        override fun read(): Int = super.read().also { if (it >= 0) advance(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) advance(it.toLong()) }

        private fun advance(n: Long) {
            count += n
            if (count - lastReported > 512 * 1024) {
                lastReported = count
                onRead(count)
            }
        }
    }

    private companion object {
        const val TAG = "ModelManager"
    }
}
