package com.voicepad.app.transcription

import android.annotation.SuppressLint
import android.content.Context
import com.voicepad.app.CrashGuard
import com.voicepad.app.DebugLog
import com.voicepad.app.R
import com.voicepad.app.conversation.SpeakerEmbedder
import com.voicepad.app.llm.LlmChoice
import com.voicepad.models.BlindLoad
import com.voicepad.models.DamagedModelException
import com.voicepad.models.DownloadRefusedException
import com.voicepad.models.KeepAlive
import com.voicepad.models.ModelFetcher
import com.voicepad.models.ModelFile
import com.voicepad.models.ModelSource
import com.voicepad.models.NotificationKeepAlive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A model whose files have published SHA-256 hashes, so they can be checked at any time.
 * [path] is its file or folder, the same in the app's storage and in the user's model folder;
 * [hashes] are by file, with paths written the same way.
 */
class HashedModel(val path: String, val hashes: Map<String, String>) {
    fun files(root: File) = hashes.map { (file, sha256) -> ModelFile(File(root, file), sha256) }
}

/**
 * The app's one model downloader (voicepad-core's [ModelFetcher]), and its [BlindLoad]: a model
 * is used the moment it's there and checked behind that. Lives as long as the process, so the
 * checks and what has arrived so far outlive any screen.
 */
class ModelDownloads internal constructor(
    private val root: File,
    private val scope: CoroutineScope,
    private val keepAlive: KeepAlive,
    /** Removes the copy of a damaged model from the user's model folder. */
    private val dropCopy: suspend (String) -> Unit,
) {
    private val fetcher = ModelFetcher(scope, keepAlive)
    private val blind = BlindLoad(scope)
    private val locks = ConcurrentHashMap<String, Mutex>()
    /** Files downloaded since the app started, and whether they arrived whole. */
    private val arrived = ConcurrentHashMap<File, Deferred<Boolean>>()

    /** Runs [block] with nobody else installing the model at [path]. */
    suspend fun <T> alone(path: String, block: suspend () -> T): T = locks.getOrPut(path) { Mutex() }.withLock { block() }

    /** Where a file waits that isn't kept as it is, such as an archive. Not the cache, which Android may empty. */
    fun staged(name: String) = File(root, "downloads/$name")

    /** Downloads [source] to [dest], usable at once. The result says moments later whether it's whole; if not, it's gone. */
    suspend fun fetch(source: ModelSource, dest: File, title: String, progress: (Double) -> Unit): Deferred<Boolean> {
        arrived.remove(dest)
        return plainly { fetcher.fetch(source, dest, title, progress) }.whole.also { arrived[dest] = it }
    }

    /** Downloads an archive and unpacks it into [target], which is emptied first, and gone again if this fails. */
    suspend fun fetchAndUnpack(
        source: ModelSource, target: File, title: String, progress: (Double) -> Unit, unpack: suspend (InputStream) -> Unit,
    ) {
        val archive = staged(source.url.substringAfterLast('/'))
        var unreadable: Throwable? = null
        try {
            plainly {
                fetcher.fetchAndUnpack(source, archive, title, progress) { input ->
                    unreadable = null
                    target.deleteRecursively()
                    target.mkdirs()
                    try {
                        unpack(input)
                    } catch (e: Throwable) {
                        unreadable = e
                        throw e
                    }
                }
            }
        } catch (e: Throwable) {
            // Before deleting, which makes room again.
            val full = root.usableSpace < LITTLE_SPACE || generateSequence(e) { it.cause }.any { "ENOSPC" in it.message.orEmpty() }
            target.deleteRecursively()
            // A lost connection is continued next time. An archive that can't be unpacked would
            // only fail again, unless it was the phone that had no room.
            val why = unreadable
            if (!full && e !is CancellationException && why != null && generateSequence(e) { it.cause }.any { it === why }) discard(archive)
            throw e
        }
    }

    /** Runs [then] once every file in [files] is known to have arrived whole. */
    fun whenWhole(files: List<Deferred<Boolean>>, then: () -> Unit) {
        scope.launch { if (files.all { it.await() }) then() }
    }

    /** Deletes [file] with everything the library keeps beside it, including the start of a download. */
    fun discard(file: File) {
        file.delete()
        NOTES.forEach { File(file.path + it).delete() }
    }

    /**
     * Runs [load] at once and checks [model]'s files behind it. [onDamaged] runs later, on a
     * background thread, if one is damaged: stop using the model and install it again. Throws
     * [DamagedModelException] when that's known sooner. Either way the model no longer counts as
     * installed, and its copy in the model folder is gone so it can't come back from there.
     */
    suspend fun <T> load(model: HashedModel, onDamaged: () -> Unit, load: suspend () -> T): T {
        val files = model.files(root)
        // A download that turns out damaged deletes itself, which BlindLoad takes for a model
        // somebody deleted. So those are asked about here.
        val arrivals = files.mapNotNull { f -> arrived[f.file]?.let { f.file to it } }
        val told = AtomicBoolean()
        suspend fun damaged() {
            if (!told.compareAndSet(false, true)) return
            drop(model)
            onDamaged()
        }
        val loaded = try {
            blind.load(files, { damaged() }, load)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DamagedModelException) {
            drop(model)
            throw e
        } catch (e: Throwable) {
            val lost = damagedOnArrival(arrivals)
            if (lost.isEmpty()) throw e
            drop(model)
            throw DamagedModelException(lost).apply { addSuppressed(e) }
        }
        if (arrivals.isNotEmpty()) scope.launch { if (damagedOnArrival(arrivals).isNotEmpty()) damaged() }
        return loaded
    }

    private suspend fun damagedOnArrival(arrivals: List<Pair<File, Deferred<Boolean>>>): List<File> =
        arrivals.filterNot { (_, whole) -> runCatching { whole.await() }.getOrDefault(true) }
            .onEach { (file, whole) -> arrived.remove(file, whole) }.map { it.first }

    private suspend fun drop(model: HashedModel) {
        File(root, "${model.path}/.complete").delete()
        File(root, model.path + ".complete").delete()
        dropCopy(model.path)
    }

    /**
     * Whether the app closed while using [model] before its files had been checked. A damaged file
     * may have caused that, and the next load checks before loading, so blame nothing else yet.
     */
    fun closedUnchecked(model: HashedModel) = blind.closedUnchecked(model.files(root))

    /**
     * For several downloads in a row: without this, Android would not let the second one keep
     * going on a locked phone, since an app in the background may not start a foreground service.
     */
    suspend fun <T> together(title: String, block: suspend (Together) -> T): T {
        val together = Together(title)
        try {
            return block(together)
        } finally {
            together.letGo()
        }
    }

    inner class Together internal constructor(private val title: String) {
        private var holding: Job? = null

        /** [ask]s whether a download may start, and holds on from then. Lets go if that takes long, as when waiting for Wi-Fi. */
        suspend fun clear(ask: suspend () -> Unit = {}) = coroutineScope {
            val long = launch {
                delay(5_000)
                letGo()
            }
            ask()
            long.cancelAndJoin()
            if (holding == null) {
                holding = scope.launch(start = CoroutineStart.UNDISPATCHED) { keepAlive.during(title) { awaitCancellation() } }
            }
        }

        internal fun letGo() {
            holding?.cancel()
            holding = null
        }
    }

    /** The library's errors in the app's words. */
    private suspend fun <T> plainly(block: suspend () -> T): T = try {
        block()
    } catch (e: DownloadRefusedException) {
        val why = if (e.status >= 400) "Model download failed (HTTP ${e.status})." else "The model on the server isn't the expected one."
        throw IllegalStateException(why, e)
    } catch (e: DamagedModelException) {
        throw IllegalStateException("The download was damaged. Try again.", e)
    }

    companion object {
        private const val TAG = "ModelDownloads"
        /** 1 is the recording's and 2 the conversation's. */
        private const val NOTIFICATION_ID = 3
        private const val LITTLE_SPACE = 50_000_000L
        /** What the library puts beside a model file. */
        private val NOTES = listOf(".part", ".part.from", ".checked", ".unchecked")

        /** Whether a file called [name] only belongs to this phone's copy of a model, and is never copied anywhere. */
        fun isNote(name: String) = NOTES.any(name::endsWith)

        private val hashes: Map<String, String> by lazy {
            (LlmChoice.entries.map { it.model } + Qwen3NpuEngine.MODEL + SpeakerEmbedder.MODEL)
                .fold(emptyMap()) { all, model -> all + model.hashes }
        }

        /** The published SHA-256 of the model file at [path] in the app's storage, if it has one. */
        fun sha256(path: String): String? = hashes[path]

        // Holds only a files directory and the application context.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: ModelDownloads? = null

        fun get(context: Context): ModelDownloads = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(app: Context) = ModelDownloads(
            app.filesDir,
            CoroutineScope(
                SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> DebugLog.w(TAG, "a check failed", e) },
            ),
            NotificationKeepAlive(app, R.drawable.ic_download, "Model downloads", "Downloading", NOTIFICATION_ID),
            dropCopy = { path ->
                DebugLog.w(TAG, "$path is damaged")
                runCatching { ModelFolder.get(app).drop(path) }.onFailure { DebugLog.w(TAG, "couldn't drop the copy of $path", it) }
            },
        )

        /**
         * Takes back the blame for a crash that a damaged model file may have caused (see
         * [closedUnchecked]). If it happens again with the file checked, the user is asked.
         * Call before anything reads [CrashGuard.crashedDuring].
         */
        fun excuseCrashes(context: Context, llm: LlmChoice) {
            val suspects = mapOf(
                CrashGuard.Risky.LOCAL_LLM to llm.model,
                CrashGuard.Risky.NPU_ASR to Qwen3NpuEngine.MODEL,
                CrashGuard.Risky.VOICE_ID to SpeakerEmbedder.MODEL,
            )
            for (risky in CrashGuard.crashedDuring) {
                val model = suspects[risky] ?: continue
                if (!get(context).closedUnchecked(model)) continue
                DebugLog.w(TAG, "closed while ${risky.doing}, with ${model.path} unchecked: checking that first")
                CrashGuard.resolved(risky)
            }
        }
    }
}
