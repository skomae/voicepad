package com.voicepad.app.transcription

import android.content.Context
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.edit
import com.voicepad.app.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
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
     * Notes longer than this keep their live text without trying: on a phone's
     * CPU Qwen3-ASR 0.6B needs roughly 0.4–0.7 s per second of audio, so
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

    /** Why a note of [seconds] with [liveWords] live words isn't worth a final pass, or null if it is. */
    fun skip(seconds: Double, liveWords: Int): String? = when {
        liveWords == 0 -> "nothing heard live"
        seconds < MIN_SECONDS -> "too short"
        seconds > MAX_SECONDS -> "long note"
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
 * Saver, and only for notes up to [FinalPassCheck.MAX_SECONDS].
 */
class FinalPass(
    context: Context,
    private val models: ModelManager,
    private val scope: CoroutineScope,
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
    @Volatile private var engine: Qwen3AsrEngine? = null
    private var loadJob: Job? = null

    /** Debug log of every final pass and of how the user corrected those notes (Settings shows totals). */
    val log = FinalPassLog(File(appContext.filesDir, "final-pass-log.jsonl"))

    val isInstalled: Boolean get() = models.isInstalled(Qwen3AsrEngine.ARCHIVE)

    fun setMode(mode: FinalPassMode) {
        prefs.edit { putString(MODE_KEY, mode.name) }
        _state.update { it.copy(mode = mode) }
        // Load the moment it's turned on, so the first note never waits.
        if (mode == FinalPassMode.OFF) unload() else prepare()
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
        loadJob = scope.launch {
            val downloading = !isInstalled
            _state.update { it.copy(status = Status.Loading(0.0, downloading)) }
            try {
                models.install(
                    Qwen3AsrEngine.ARCHIVE, Qwen3AsrEngine.DOWNLOAD_URL, Qwen3AsrEngine::keep,
                    required = Qwen3AsrEngine.REQUIRED,
                ) { p ->
                    _state.update { it.copy(status = Status.Loading(p, true)) }
                }
                _state.update { it.copy(status = Status.Loading(1.0, false)) }
                val started = System.nanoTime()
                val loaded = withContext(Dispatchers.Default) {
                    Qwen3AsrEngine(models.directory(Qwen3AsrEngine.ARCHIVE))
                }
                if (_state.value.mode == FinalPassMode.OFF) {
                    // Turned off while loading.
                    loaded.release()
                    _state.update { it.copy(status = Status.Idle) }
                    return@launch
                }
                engine = loaded
                _state.update { it.copy(status = Status.Ready) }
                DebugLog.i(TAG, "${Qwen3AsrEngine.DISPLAY_NAME} loaded in ${seconds(System.nanoTime() - started)}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A broken download should not stick around.
                models.discard(Qwen3AsrEngine.ARCHIVE)
                _state.update { it.copy(status = Status.Failed(e.message ?: e.toString())) }
                DebugLog.w(TAG, "${Qwen3AsrEngine.DISPLAY_NAME} failed to load", e)
            }
        }
    }

    fun retry() {
        if (_state.value.status is Status.Failed) _state.update { it.copy(status = Status.Idle) }
        prepare()
    }

    private fun unload() {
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

    /**
     * The final-pass transcript of a finished note [seconds] long, or why the
     * [live] text stays. [audio] reads the note's 16 kHz mono samples, only
     * once the note is known to be worth it. Returns within [TIMEOUT_MS]
     * (plus the read) whatever the model does, so the copy or keyboard send
     * is never held up for long.
     */
    suspend fun polish(
        noteId: String,
        seconds: Double,
        live: String,
        liveEngine: String?,
        audio: suspend () -> FloatArray,
    ): Outcome {
        if (!isActive) return Outcome.Kept(null)
        val liveWords = FinalPassCheck.wordCount(live)
        fun record(outcome: String, reason: String?, final: String? = null, elapsedMs: Long? = null) =
            log.pass(noteId, outcome, reason, seconds, liveWords, live, liveEngine, final, elapsedMs)
        FinalPassCheck.skip(seconds, liveWords)?.let { why ->
            DebugLog.i(TAG, "skipped (${"%.1f".format(seconds)} s, $liveWords live words): $why")
            record(FinalPassLog.SKIPPED, why)
            // Silence isn't worth a message; a long note is.
            if (why == "long note") report("Kept live text: long note")
            return Outcome.Kept(why)
        }
        // Never hold up the copy for a model that's still loading: this note
        // keeps its live text, and the model carries on loading for the next.
        val current = engine ?: run {
            prepare()
            DebugLog.i(TAG, "not ready yet — live text used")
            report("Kept live text: model not ready yet")
            record(FinalPassLog.NOT_READY, "model loading")
            return Outcome.NotReady
        }
        // The previous note's call is still running (it timed out): don't queue behind it.
        if (!engineMutex.tryLock()) {
            report("Kept live text: still busy with the last note")
            record(FinalPassLog.KEPT, "busy")
            return Outcome.Kept("busy")
        }
        _state.update { it.copy(polishing = it.polishing + noteId) }
        val samples = try {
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
        // The native decode can't be interrupted, so it runs on its own and
        // releases the lock when it returns, even after a timeout. ATOMIC: it
        // always starts, so the lock is always released.
        val work = scope.async(Dispatchers.Default, start = CoroutineStart.ATOMIC) {
            try {
                current.transcribe(samples)
            } finally {
                engineMutex.unlock()
            }
        }
        val outcome = try {
            withTimeoutOrNull(TIMEOUT_MS) { runCatching { work.await() } }
        } finally {
            _state.update { it.copy(polishing = it.polishing - noteId) }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        val elapsed = seconds(System.nanoTime() - started)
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
                val problem = FinalPassCheck.problem(liveWords, finalWords)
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

        /** Longest the copy waits for the final pass. */
        const val TIMEOUT_MS = 10_000L

        private fun seconds(nanos: Long) = "%.1f s".format(nanos / 1e9)
    }
}
