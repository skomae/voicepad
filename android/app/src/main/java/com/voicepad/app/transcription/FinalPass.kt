package com.voicepad.app.transcription

import android.content.Context
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.edit
import com.voicepad.app.CrashGuard
import com.voicepad.app.DebugLog
import com.voicepad.app.ui.Quiet
import com.voicepad.models.DamagedModelException
import com.voicepad.models.MobileDataGate
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** When the final pass runs. */
enum class FinalPassMode(val label: String) {
    OFF("Off"),
    ALWAYS("Always"),
    CHARGING("Only while charging"),
}

/**
 * The rules for trusting a final-pass transcript over the live one, kept
 * free of Android so they can be unit-tested.
 */
object FinalPassCheck {
    /** Notes shorter than this keep their live text. */
    const val MIN_SECONDS = 2.0

    /**
     * Notes longer than this keep their live text without trying (the NPU
     * manages longer ones, see [Qwen3NpuEngine.MAX_SECONDS]): on a phone's CPU Qwen3-ASR 0.6B needs roughly 0.4–0.7 s per second of audio, so
     * past ~20 s it would miss [FinalPass.TIMEOUT_MS] and only spend battery.
     */
    const val MAX_SECONDS = 20.0

    /** Why the final transcript can't be trusted over the live one, or null if it can. */
    fun problem(liveWords: Int, finalWords: Int): String? = when {
        finalWords == 0 -> "the final pass heard nothing"
        finalWords * 2 < liveWords -> "the final pass has under half the live words"
        finalWords > liveWords * 2 + 2 -> "the final pass has over twice the live words (repeating?)"
        else -> null
    }

    /**
     * Why [final] can't replace [live] when someone changed language part-way, or null if
     * it can. Qwen3-ASR sometimes leaves out everything said in one of them, and
     * when that's the shorter part, the count in [problem] doesn't notice.
     */
    fun lostLanguage(live: String, final: String): String? {
        fun lost(words: (String) -> Int) = words(live) >= MIN_LANGUAGE_WORDS && words(final) * 4 < words(live)
        return if (lost(::cjkWords) || lost { wordCount(it) - cjkWords(it) }) "the final pass left out one of the languages" else null
    }

    /** A word or two in another script may be the live model mishearing. */
    private const val MIN_LANGUAGE_WORDS = 4

    private fun cjkWords(text: String) = text.codePoints().filter(::isCjk).count().toInt()

    /** Why a note of [seconds] with [liveWords] live words isn't worth a final pass, or null if it is. */
    fun skip(seconds: Double, liveWords: Int, maxSeconds: Double = MAX_SECONDS): String? = when {
        liveWords == 0 -> "nothing heard live"
        seconds < MIN_SECONDS -> "too short"
        seconds > maxSeconds -> "long note"
        else -> null
    }

    /**
     * Words in [text], counting each Chinese character, kana and Hangul
     * syllable as one, so Mandarin and English compare on the same footing
     * (Chinese has no spaces; an average word is ~1.5 characters, close
     * enough for the ratios in [problem]).
     */
    fun wordCount(text: String): Int {
        var count = 0
        var inWord = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when {
                isCjk(cp) -> {
                    count++
                    inWord = false
                }
                Character.isLetterOrDigit(cp) -> {
                    if (!inWord) count++
                    inWord = true
                }
                // "don't", "e-mail" and "3.5" stay one word.
                (cp == '\''.code || cp == '’'.code || cp == '-'.code || cp == '.'.code) && inWord -> Unit
                else -> inWord = false
            }
            i += Character.charCount(cp)
        }
        return count
    }

    /** [text] with a space either side of each Chinese character, kana and Hangul syllable. */
    fun spaceCjk(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isCjk(cp)) append(' ').appendCodePoint(cp).append(' ') else appendCodePoint(cp)
            i += Character.charCount(cp)
        }
    }

    private fun isCjk(cp: Int): Boolean {
        val script = Character.UnicodeScript.of(cp)
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA ||
            script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL
    }
}

/** A model the final pass can run. Not thread-safe; [FinalPass] serialises access. */
interface FinalPassEngine {
    /** Longest note it transcribes well within [FinalPass.TIMEOUT_MS]. */
    val maxSeconds: Double
    /** Whether [transcribe] can give up part-way, so it may run while the note is still being recorded. */
    val stoppable: Boolean
    /** Throws [CancellationException] if [stop] turned true before it was done. */
    fun transcribe(samples: FloatArray, stop: AtomicBoolean? = null): Transcript
    fun release()
}

/**
 * The "final pass" (ported from the Mac app): when a note finishes, its whole
 * recording is transcribed again by Qwen3-ASR — more accurate than the live
 * words, and it handles Mandarin and English mixed in one sentence — and
 * that text becomes the note's current revision before it's copied or typed.
 * The live text always stays in the note's history, and wins whenever the
 * final pass isn't ready, fails, is too slow, or looks wrong (see
 * [FinalPassCheck.problem]).
 *
 * Easy on the battery: only while charging by default, never in Battery
 * Saver, and only for notes up to [maxSeconds].
 *
 * Where [NpuGate] allows it the model can run on the phone's NPU instead of its
 * CPU: several times faster, so longer notes get a final pass too, and it
 * starts at each pause ([early]) so the text is mostly ready when the note ends.
 */
class FinalPass(
    context: Context,
    private val models: ModelManager,
    private val scope: CoroutineScope,
    /** Returns once a download of this name and size in MB may start (see [MobileDataGate]). */
    private val clearDownload: suspend (String, Int) -> Unit = { _, _ -> },
) {
    sealed interface Status {
        /** Not in memory (loads when the final pass is turned on). */
        data object Idle : Status
        data class Loading(val progress: Double, val downloading: Boolean) : Status
        data object Ready : Status
        data class Failed(val message: String) : Status
    }

    data class State(
        val mode: FinalPassMode = FinalPassMode.OFF,
        val status: Status = Status.Idle,
        /** Notes being polished right now (their bubbles say so). */
        val polishing: Set<String> = emptySet(),
        /** What the last note's final pass did, e.g. "Polished" or "Kept live text: too slow". */
        val lastResult: String? = null,
        /** Whether the model runs on the NPU; null on a phone whose NPU can't run it. */
        val useNpu: Boolean? = null,
    )

    /** What [polish] decided for one note. */
    sealed interface Outcome {
        /** Use this text instead of the live one. */
        data class Polished(val transcript: Transcript) : Outcome
        /** The model wasn't loaded yet; the live text goes through at once. */
        data object NotReady : Outcome
        /** Keep the live text (off, paused, too short or long, failed, too slow or looked wrong). */
        data class Kept(val reason: String?) : Outcome
    }

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        State(
            mode = prefs.getString(MODE_KEY, null)
                ?.let { runCatching { FinalPassMode.valueOf(it) }.getOrNull() } ?: FinalPassMode.OFF,
        ),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    /** One model call at a time; a call that timed out keeps it until the model returns. */
    private val engineMutex = Mutex()
    @Volatile private var engine: FinalPassEngine? = null
    private var loadJob: Job? = null
    private val earlyPasses = EarlyPasses(scope, engineMutex)

    /** Debug log of every final pass and of how the user corrected those notes (Settings shows totals). */
    val log = FinalPassLog(File(appContext.filesDir, "final-pass-log.jsonl"))

    private val onNpu: Boolean get() = _state.value.useNpu == true
    private val archive: String get() = if (onNpu) Qwen3NpuEngine.ARCHIVE else Qwen3AsrEngine.ARCHIVE

    val isInstalled: Boolean get() = models.isInstalled(archive)

    /** Longest note that gets a final pass. */
    val maxSeconds: Double get() = if (onNpu) Qwen3NpuEngine.MAX_SECONDS else FinalPassCheck.MAX_SECONDS

    init {
        scope.launch { findNpu() }
    }

    /** Asks once, off the main thread, whether the NPU can run the model. */
    private suspend fun findNpu() {
        if (_state.value.useNpu != null || heldBack()) return
        if (!withContext(Dispatchers.Default) { NpuGate.isSupported(appContext) }) return
        // The NPU needs its own copy of the model. Someone who already has the CPU's
        // keeps using it until they choose the NPU, rather than get a surprise 1 GB download.
        val use = if (prefs.contains(NPU_KEY)) prefs.getBoolean(NPU_KEY, true)
        else models.isInstalled(Qwen3NpuEngine.ARCHIVE) || !models.isInstalled(Qwen3AsrEngine.ARCHIVE)
        _state.update { if (it.useNpu == null) it.copy(useNpu = use) else it }
    }

    /** The app closed while using the NPU, and the user hasn't said yet whether to go on with it. */
    private fun heldBack() = CrashGuard.Risky.NPU_ASR in CrashGuard.crashedDuring

    /** Runs the model on the NPU or the CPU; each has its own download. */
    fun setUseNpu(on: Boolean) {
        prefs.edit { putBoolean(NPU_KEY, on) }
        // Not looked for yet (held back after a crash): [findNpu] reads the choice just saved.
        val now = _state.value.useNpu ?: return
        if (on == now) return
        unload()
        _state.update { it.copy(useNpu = on, status = Status.Idle) }
        prepare()
    }

    fun setMode(mode: FinalPassMode) {
        prefs.edit { putString(MODE_KEY, mode.name) }
        _state.update { it.copy(mode = mode) }
        // Load the moment it's turned on, so the first note never waits.
        if (mode == FinalPassMode.OFF) unload() else prepare()
    }

    /**
     * Whether the model has been made to step aside so the note model (the pinned page) can
     * have its memory. While so, [prepare] leaves it out of memory on purpose.
     */
    @Volatile private var steppingAside = false

    /**
     * Frees the model while the user is on the page the note model is hot on (see
     * [com.voicepad.app.llm.Residency]): the final pass runs when a recording ends, which never
     * happens there, and it holds about 2 GB on the NPU.
     *
     * Left alone while a note is being polished right now: [unload] releases after a call in
     * flight, but a polish already holding the engine would have nothing to read with. The
     * pinned page never waits for one: no recording can end while it is open.
     */
    fun stepAside() {
        if (_state.value.polishing.isNotEmpty()) return
        steppingAside = true
        unload()
    }

    /** The note model has stepped aside: the final pass may have its memory back. */
    fun resume() {
        if (!steppingAside) return
        steppingAside = false
        prepare()
    }

    /** Whether a note finishing now would get a final pass. */
    val isActive: Boolean get() = when (_state.value.mode) {
        FinalPassMode.OFF -> false
        FinalPassMode.ALWAYS -> !powerSave()
        FinalPassMode.CHARGING -> !powerSave() && charging()
    }

    /** Why the final pass isn't running right now, for Settings; null when it would run (or is off). */
    fun pausedReason(): String? {
        if (_state.value.mode == FinalPassMode.OFF || isActive) return null
        return if (powerSave()) "Paused: Battery Saver is on." else "Paused: the phone isn't charging."
    }

    private fun powerSave(): Boolean =
        appContext.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

    private fun charging(): Boolean =
        appContext.getSystemService(BatteryManager::class.java)?.isCharging == true

    /** Downloads (the first time) and loads the model, unless it's off, loaded or loading. */
    fun prepare() {
        if (_state.value.mode == FinalPassMode.OFF || engine != null || loadJob?.isActive == true) return
        // The pinned page has the memory: nothing loads this one until it closes (see [resume]).
        if (steppingAside) return
        if (heldBack()) return // MainActivity calls again once the user has answered
        loadJob = scope.launch {
            findNpu()
            val npu = onNpu
            val archive = archive
            val downloading = !isInstalled
            var unclaimed: FinalPassEngine? = null
            var installed = false
            _state.update { it.copy(status = Status.Loading(0.0, downloading)) }
            try {
                val progress = { p: Double -> _state.update { it.copy(status = Status.Loading(p, true)) } }
                if (npu) {
                    models.installFiles(
                        archive, Qwen3NpuEngine.FILES, Qwen3AsrEngine.DISPLAY_NAME,
                        beforeNetwork = { clearDownload(Qwen3AsrEngine.DISPLAY_NAME, Qwen3NpuEngine.SIZE_MB) },
                        progress = progress,
                    )
                } else {
                    models.install(
                        archive, Qwen3AsrEngine.SOURCE, Qwen3AsrEngine.DISPLAY_NAME, Qwen3AsrEngine::keep,
                        beforeNetwork = { clearDownload(Qwen3AsrEngine.DISPLAY_NAME, Qwen3AsrEngine.SIZE_MB) },
                        required = Qwen3AsrEngine.REQUIRED, progress = progress,
                    )
                }
                installed = true
                _state.update { it.copy(status = Status.Loading(1.0, false)) }
                val started = System.nanoTime()
                // Native loading can't be interrupted, so this may be cancelled (switched off, or
                // off and on) while it waits or loads. The model must then go before the mutex
                // does: on the NPU each copy holds about 2 GB, and loads waiting their turn would
                // pile up until Android closed the app. [unclaimed] covers a cancel after that.
                val job = currentCoroutineContext().job
                withContext(NonCancellable + Dispatchers.Default) {
                    engineMutex.withLock {
                        if (!job.isActive) return@withLock
                        val dir = models.directory(archive)
                        val loaded = if (npu) {
                            ModelDownloads.get(appContext).load(Qwen3NpuEngine.MODEL, ::npuModelDamaged) { Qwen3NpuEngine.create(appContext, dir) }
                        } else {
                            Qwen3AsrEngine(dir)
                        }
                        if (job.isActive) unclaimed = loaded else loaded.release()
                    }
                }
                job.ensureActive()
                if (_state.value.mode == FinalPassMode.OFF || onNpu != npu) {
                    // Turned off, or moved between the NPU and the CPU, while loading.
                    _state.update { it.copy(status = Status.Idle) }
                    return@launch
                }
                engine = unclaimed
                unclaimed = null
                _state.update { it.copy(status = Status.Ready) }
                DebugLog.i(TAG, "${Qwen3AsrEngine.DISPLAY_NAME} loaded on the ${if (npu) "NPU" else "CPU"} in ${seconds(System.nanoTime() - started)}")
            } catch (e: CancellationException) {
                throw e
            } catch (_: DamagedModelException) {
                npuModelDamaged()
            } catch (e: Throwable) {
                // A model that won't load should not stick around; a broken-off download continues
                // next time. The NPU's files are checked when loading fails, so here they're whole
                // and the failure is the NPU's.
                if (!npu && installed) models.discard(archive)
                _state.update { it.copy(status = Status.Failed(e.message ?: e.toString())) }
                DebugLog.w(TAG, "${Qwen3AsrEngine.DISPLAY_NAME} failed to load", e)
            } finally {
                unclaimed?.let { left ->
                    withContext(NonCancellable + Dispatchers.Default) { engineMutex.withLock { left.release() } }
                }
            }
        }
    }

    private var npuModelWasDamaged = false

    /** A file is damaged and already deleted: stop using the model and download that file again, once. */
    private fun npuModelDamaged() {
        scope.launch {
            loadJob?.join()
            if (!onNpu || _state.value.mode == FinalPassMode.OFF) return@launch
            unload()
            if (npuModelWasDamaged) {
                npuModelWasDamaged = false
                _state.update { it.copy(status = Status.Failed("The model's file was damaged again. Try again later.")) }
            } else {
                npuModelWasDamaged = true
                Quiet.toast(appContext, "The final pass model's file was damaged. Downloading it again.", long = true)
                prepare()
            }
        }
    }

    fun retry() {
        if (_state.value.status is Status.Failed) _state.update { it.copy(status = Status.Idle) }
        prepare()
    }

    // One release at a time: the pinned page and the setting can both ask at once, and a
    // model released twice is a native crash.
    @Synchronized
    private fun unload() {
        earlyPasses.dropAll()
        loadJob?.cancel()
        loadJob = null
        val old = engine
        engine = null
        if (_state.value.status !is Status.Failed) _state.update { it.copy(status = Status.Idle) }
        // After any call in flight returns: releasing under a running decode crashes natively.
        if (old != null) scope.launch(Dispatchers.Default) {
            engineMutex.lock()
            try { old.release() } finally { engineMutex.unlock() }
        }
    }

    /** Whether a note still being recorded, [seconds] long, may get an early pass: its whole audio is needed for that. */
    fun wantsAudio(seconds: Double): Boolean = engine?.stoppable == true && seconds <= maxSeconds && isActive

    /**
     * The note being recorded has gone quiet: starts its final pass now, in case it
     * ends here. [heardUpTo] is where speech was last heard; the same value given to
     * [polish] says nothing was said since. Does nothing when that pass already runs.
     */
    fun early(noteId: String, heardUpTo: Int, seconds: Double, live: String, audio: () -> FloatArray?) {
        if (earlyPasses.has(noteId, heardUpTo) || !wantsAudio(seconds)) return
        if (FinalPassCheck.skip(seconds, FinalPassCheck.wordCount(live), maxSeconds) != null) return
        val current = engine ?: return
        // Busy: the next call tries again. Looked at first, to not copy the audio for nothing.
        if (engineMutex.isLocked) return dropEarly(noteId)
        val samples = audio() ?: return
        if (earlyPasses.start(noteId, heardUpTo) { stop -> current.transcribe(samples, stop) }) {
            DebugLog.i(TAG, "started at a pause, ${"%.1f".format(seconds)} s in")
        }
    }

    /** More was said in the note, or it ended without [polish]: its early pass is no use. */
    fun dropEarly(noteId: String) = earlyPasses.drop(noteId)

    /**
     * The final-pass transcript of a finished note [seconds] long, or why the
     * [live] text stays. [audio] reads the note's 16 kHz mono samples, only
     * once the note is known to be worth it. Returns within [TIMEOUT_MS]
     * (plus the read) whatever the model does, so the copy or keyboard send
     * is never held up for long. [heardUpTo]: see [early].
     */
    suspend fun polish(
        noteId: String,
        seconds: Double,
        live: String,
        liveEngine: String?,
        heardUpTo: Int? = null,
        audio: suspend () -> FloatArray,
    ): Outcome {
        val early = earlyPasses.take(noteId, heardUpTo)
        if (!isActive) return Outcome.Kept(null)
        val liveWords = FinalPassCheck.wordCount(live)
        fun record(outcome: String, reason: String?, final: String? = null, elapsedMs: Long? = null) =
            log.pass(noteId, outcome, reason, seconds, liveWords, live, liveEngine, final, elapsedMs)
        // The silence before the split can take a note past the limit after its pass began.
        FinalPassCheck.skip(seconds, liveWords, if (early == null) maxSeconds else Double.MAX_VALUE)?.let { why ->
            early?.let(earlyPasses::stop)
            DebugLog.i(TAG, "skipped (${"%.1f".format(seconds)} s, $liveWords live words): $why")
            record(FinalPassLog.SKIPPED, why)
            // Silence isn't worth a message; a long note is.
            if (why == "long note") report("Kept live text: long note")
            return Outcome.Kept(why)
        }
        // Never hold up the copy for a model that's still loading: this note
        // keeps its live text, and the model carries on loading for the next.
        val current = engine ?: run {
            early?.let(earlyPasses::stop)
            prepare()
            DebugLog.i(TAG, "not ready yet — live text used")
            report("Kept live text: model not ready yet")
            record(FinalPassLog.NOT_READY, "model loading")
            return Outcome.NotReady
        }
        // This finished note comes before an early pass on the one being recorded now.
        if (early == null) earlyPasses.makeRoom(MAKE_ROOM_MS)
        // The previous note's call is still running (it timed out): don't queue behind it.
        if (early == null && !engineMutex.tryLock()) {
            report("Kept live text: still busy with the last note")
            record(FinalPassLog.KEPT, "busy")
            return Outcome.Kept("busy")
        }
        _state.update { it.copy(polishing = it.polishing + noteId) }
        val samples = if (early != null) null else try {
            audio()
        } catch (e: Throwable) {
            engineMutex.unlock()
            _state.update { it.copy(polishing = it.polishing - noteId) }
            if (e is CancellationException) throw e
            DebugLog.w(TAG, "couldn't read the note's audio", e)
            record(FinalPassLog.KEPT, "audio unreadable")
            return Outcome.Kept("audio unreadable")
        }
        val started = System.nanoTime()
        // The call runs on its own and releases the lock when it returns, even
        // after a timeout. ATOMIC: it always starts, so the lock is always released.
        val work = early?.result ?: scope.async(Dispatchers.Default, start = CoroutineStart.ATOMIC) {
            try {
                current.transcribe(samples!!)
            } finally {
                engineMutex.unlock()
            }
        }
        val outcome = try {
            withTimeoutOrNull(TIMEOUT_MS) { runCatching { work.await() } }
        } finally {
            _state.update { it.copy(polishing = it.polishing - noteId) }
        }
        val waited = System.nanoTime() - started
        // The log is about the model's speed, so an early pass counts its whole run.
        val elapsedMs = early?.tookMs ?: (waited / 1_000_000)
        val elapsed = if (early == null) seconds(waited) else "${seconds(elapsedMs * 1_000_000)} (started early, waited ${seconds(waited)})"
        val length = "%.1f s".format(seconds)
        return when {
            outcome == null -> {
                DebugLog.i(TAG, "live text kept — took over ${TIMEOUT_MS / 1000} s on $length of audio")
                report("Kept live text: too slow")
                // Log what the model would have said, and how long it really took, once it's done.
                work.invokeOnCompletion { error ->
                    val late = (System.nanoTime() - started) / 1_000_000
                    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                    val text = if (error == null) work.getCompleted().text else null
                    record(FinalPassLog.KEPT, "too slow", text, late)
                }
                Outcome.Kept("too slow")
            }
            outcome.isFailure -> {
                val e = outcome.exceptionOrNull()
                if (e is CancellationException) throw e
                DebugLog.w(TAG, "live text kept — failed after $elapsed", e)
                report("Kept live text: the final pass failed")
                record(FinalPassLog.KEPT, "failed", elapsedMs = elapsedMs)
                Outcome.Kept("failed")
            }
            else -> {
                val result = outcome.getOrThrow()
                val finalWords = FinalPassCheck.wordCount(result.text)
                val problem = FinalPassCheck.problem(liveWords, finalWords) ?: FinalPassCheck.lostLanguage(live, result.text)
                if (problem != null) {
                    DebugLog.i(TAG, "live text kept — $problem (live $liveWords words, final $finalWords) after $elapsed on $length")
                    report("Kept live text: $problem")
                    record(FinalPassLog.KEPT, problem, result.text, elapsedMs)
                    Outcome.Kept(problem)
                } else {
                    DebugLog.i(TAG, "final text used (live $liveWords words, final $finalWords) in $elapsed on $length")
                    report("Polished")
                    record(FinalPassLog.POLISHED, null, result.text, elapsedMs)
                    Outcome.Polished(result)
                }
            }
        }
    }

    private fun report(result: String) = _state.update { it.copy(lastResult = result) }

    companion object {
        private const val TAG = "FinalPass"
        private const val MODE_KEY = "finalPass"
        private const val NPU_KEY = "finalPassNpu"

        /** Longest the copy waits for the final pass. */
        const val TIMEOUT_MS = 10_000L
        /** How long a finished note waits for an early pass on the next one to stop. */
        private const val MAKE_ROOM_MS = 2_000L

        private fun seconds(nanos: Long) = "%.1f s".format(nanos / 1e9)
    }
}
