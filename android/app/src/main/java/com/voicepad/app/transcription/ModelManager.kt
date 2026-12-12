package com.voicepad.app.transcription

import android.content.Context
import com.voicepad.app.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads and unpacks sherpa-onnx model archives into app storage. */
class ModelManager(private val context: Context) {
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }

    fun directory(choice: EngineChoice) = directory(choice.archive)

    /** Folder of the model unpacked from the release asset [archive]. */
    fun directory(archive: String) = File(modelsDir, archive)

    fun isInstalled(choice: EngineChoice) = choice.components.all { isInstalled(it.archive) }

    fun isInstalled(archive: String) = File(directory(archive), ".complete").exists()

    /** Deletes [choice]'s model folders (e.g. after they failed to load) so they download fresh. */
    fun discard(choice: EngineChoice) = choice.components.forEach { discard(it.archive) }

    fun discard(archive: String) = directory(archive).deleteRecursively()

    /** Downloads every archive [choice] needs; [progress] reports 0..1 across all of them. */
    suspend fun install(
        choice: EngineChoice,
        beforeNetwork: suspend (EngineChoice) -> Unit = {},
        progress: (Double) -> Unit,
    ) {
        val parts = choice.components
        parts.forEachIndexed { i, part ->
            installOne(part, beforeNetwork) { p -> progress((i + p) / parts.size) }
        }
        progress(1.0)
    }

    private suspend fun installOne(
        choice: EngineChoice,
        beforeNetwork: suspend (EngineChoice) -> Unit,
        progress: (Double) -> Unit,
    ) = install(choice.archive, choice.downloadUrl, ::wanted, { beforeNetwork(choice) }, progress = progress)

    /**
     * Streams the .tar.bz2 at [url] straight into the folder for [archive],
     * keeping only the files [keep] accepts (by name; folders inside the
     * archive are flattened). [progress] reports 0..1.
     */
    suspend fun install(
        archive: String,
        url: String,
        keep: (String) -> Boolean,
        beforeNetwork: suspend () -> Unit = {},
        /** Files the model can't load without; checked before it counts as installed. */
        required: List<String> = emptyList(),
        progress: (Double) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (isInstalled(archive)) return@withContext
        val target = directory(archive)
        val folder = ModelFolder.get(context)
        val inFolder = ModelArchivePaths.directory(ModelArchivePaths.MODELS, archive)
        // A copy kept in the user's model folder (e.g. from before a reinstall) beats downloading.
        if (folder.restore(inFolder, target)) {
            val missing = missing(target, required)
            if (missing == null) {
                progress(1.0)
                return@withContext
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
            return@withContext
        }
        // Only now does it need the network: the user may want to wait for Wi-Fi.
        beforeNetwork()
        target.deleteRecursively()
        target.mkdirs()

        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        try {
            check(connection.responseCode == 200) { "Model download failed (HTTP ${connection.responseCode})." }
            val total = connection.contentLengthLong
            val counting = CountingInputStream(connection.inputStream.buffered(1 shl 16)) { read ->
                if (total > 0) progress((read.toDouble() / total).coerceAtMost(0.999))
            }
            TarBz2.unpack(counting, target, keep, flatten = true)
        } finally {
            connection.disconnect()
        }
        finish(archive, target, required, folder)
        progress(1.0)
    }

    private val filesMutex = Mutex()

    /** One plain file of a model that isn't published as an archive. */
    data class RemoteFile(val name: String, val url: String, val bytes: Long, val sha256: String)

    /**
     * Downloads [files] into the folder for [archive], each checked against its
     * size and SHA-256. Files already fetched by an interrupted install are kept.
     */
    suspend fun installFiles(
        archive: String,
        files: List<RemoteFile>,
        beforeNetwork: suspend () -> Unit = {},
        progress: (Double) -> Unit,
    ) =
        // One at a time: a cancelled install tidies up before the next one writes the same files.
        filesMutex.withLock { withContext(Dispatchers.IO) { fetchAll(archive, files, beforeNetwork, progress) } }

    private suspend fun fetchAll(
        archive: String,
        files: List<RemoteFile>,
        beforeNetwork: suspend () -> Unit,
        progress: (Double) -> Unit,
    ) {
        if (isInstalled(archive)) return
        val target = directory(archive)
        val folder = ModelFolder.get(context)
        val inFolder = ModelArchivePaths.directory(ModelArchivePaths.MODELS, archive)
        fun whole() = files.all { File(target, it.name).length() == it.bytes }
        if (!whole()) {
            if (folder.restore(inFolder, target)) {
                if (whole()) {
                    progress(1.0)
                    return
                }
                DebugLog.w(TAG, "$archive in the model folder is incomplete; downloading instead")
                File(target, ".complete").delete()
                folder.drop(inFolder)
            }
            target.mkdirs()
            beforeNetwork()
        }
        val total = files.sumOf { it.bytes }
        var before = 0L
        for (file in files) {
            val dest = File(target, file.name)
            if (dest.length() != file.bytes) {
                val done = before
                fetch(file, dest) { read -> progress(((done + read).toDouble() / total).coerceAtMost(0.999)) }
            }
            before += file.bytes
        }
        finish(archive, target, files.map { it.name }, folder)
        progress(1.0)
    }

    private suspend fun fetch(file: RemoteFile, dest: File, onRead: (Long) -> Unit) {
        val part = File(dest.path + ".part")
        val connection = URL(file.url).openConnection() as HttpURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        try {
            check(connection.responseCode == 200) { "Model download failed (HTTP ${connection.responseCode})." }
            val digest = MessageDigest.getInstance("SHA-256")
            CountingInputStream(connection.inputStream, onRead).use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            check(sha256 == file.sha256) { "The download of ${file.name} was incomplete or damaged." }
            check(part.renameTo(dest)) { "Couldn't save ${file.name}." }
        } finally {
            part.delete()
            connection.disconnect()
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
        missing(target, required)?.let { error("The download was incomplete: $it.") }
        File(target, ".complete").writeText(archive)
        folder.saveLater(ModelArchivePaths.directory(ModelArchivePaths.MODELS, archive), target)
    }

    /** What [target] lacks to be a whole model, or null: some files, and every one in [required]. */
    private fun missing(target: File, required: List<String>): String? {
        val names = target.listFiles()?.filter { it.isFile && it.name != ".complete" && it.length() > 0 }?.map { it.name }.orEmpty()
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
