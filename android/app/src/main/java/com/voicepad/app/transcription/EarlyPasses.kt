package com.voicepad.app.transcription

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Final passes begun while a note is still being recorded, at a pause, so the
 * text is ready (or nearly) when the note ends there.
 *
 * A pass belongs to the last moment speech had been heard when it began. More
 * speech makes it stale: it's stopped and never used, and the next pause starts
 * over with the whole note. The pieces aren't joined instead because that loses
 * words: a note going from English to Mandarin lost a whole sentence.
 *
 * Call everything from one thread. [mutex] is the model's: one call at a time.
 */
class EarlyPasses(private val scope: CoroutineScope, private val mutex: Mutex) {
    class Run internal constructor(internal val heardUpTo: Int) {
        internal val stop = AtomicBoolean(false)
        internal lateinit var work: Deferred<Transcript>

        /** How long the model took; null until it's done. */
        @Volatile var tookMs: Long? = null
            internal set
        val result: Deferred<Transcript> get() = work
    }

    private val runs = mutableMapOf<String, Run>()

    /** Told to stop, but perhaps still holding the model for a moment. */
    private val stopping = mutableSetOf<Deferred<Transcript>>()

    /** Whether a pass on [noteId] up to [heardUpTo] is running or done. */
    fun has(noteId: String, heardUpTo: Int): Boolean = runs[noteId]?.heardUpTo == heardUpTo

    /**
     * Starts a pass, unless the model is busy (then the next call may manage it).
     * [transcribe] should give up soon after its flag turns true.
     */
    fun start(noteId: String, heardUpTo: Int, transcribe: (stop: AtomicBoolean) -> Transcript): Boolean {
        if (has(noteId, heardUpTo)) return false
        drop(noteId)
        if (!mutex.tryLock()) return false
        val run = Run(heardUpTo)
        val started = System.nanoTime()
        // ATOMIC: it always starts, so the model is always given back.
        run.work = scope.async(Dispatchers.Default, start = CoroutineStart.ATOMIC) {
            try {
                transcribe(run.stop).also { run.tookMs = (System.nanoTime() - started) / 1_000_000 }
            } finally {
                mutex.unlock()
            }
        }
        runs[noteId] = run
        return true
    }

    /** More was said in [noteId], or it's over: stops its pass and forgets the result. */
    fun drop(noteId: String) {
        runs.remove(noteId)?.let(::stop)
    }

    /** Stops a [taken][take] pass that turned out not to be wanted. */
    fun stop(run: Run) {
        run.stop.set(true)
        stopping.removeAll { it.isCompleted }
        if (!run.work.isCompleted) stopping += run.work
    }

    fun dropAll() = runs.keys.toList().forEach(::drop)

    /** The pass on [noteId], if it covers everything said; the caller now owns it. */
    fun take(noteId: String, heardUpTo: Int?): Run? {
        if (heardUpTo == null || !has(noteId, heardUpTo)) {
            drop(noteId)
            return null
        }
        return runs.remove(noteId)
    }

    /**
     * Stops whatever is still running, for a finished note that needs the model now, and
     * waits briefly for it and for passes stopped just before, such as this note's own.
     */
    suspend fun makeRoom(timeoutMs: Long) {
        runs.filterValues { it.work.isActive }.keys.forEach(::drop)
        withTimeoutOrNull(timeoutMs) { stopping.toList().joinAll() }
        stopping.removeAll { it.isCompleted }
    }
}
