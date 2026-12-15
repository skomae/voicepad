package com.voicepad.app

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/**
 * The phone's Hexagon NPU runs one model at a time.
 *
 * The HTP has room for a single session (about 3.1 GiB of device memory) and no lock of its
 * own, so every model that uses it — the note model ([com.voicepad.app.llm.LlamaEngine]) and
 * the final pass's speech model ([com.voicepad.app.transcription.Qwen3NpuEngine]) — takes this
 * slot before it loads and keeps it until it is freed. Whichever comes second waits, and when
 * the wait runs out it uses the CPU instead of stacking a second session on the DSP.
 *
 * A slot is held for a model's whole life, not per call: the memory is what is exclusive, and
 * a loaded model holds it while it sits idle.
 */
object NpuSession {
    private val slot = Semaphore(1, true)

    /** Nothing is on the NPU right now. Advisory: a caller still has to acquire. */
    val isFree: Boolean get() = slot.availablePermits() > 0

    /**
     * Takes the slot, waiting up to [waitMs] (0 = look once). True when the caller now holds it.
     * Safe to call from a blocking thread; [acquire] is the suspending form.
     */
    fun tryAcquire(waitMs: Long = 0): Boolean = try {
        slot.tryAcquire(waitMs, TimeUnit.MILLISECONDS)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    /** The same, without holding a thread while it waits. */
    suspend fun acquire(waitMs: Long): Boolean {
        if (tryAcquire()) return true
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            delay(POLL_MS)
            if (tryAcquire()) return true
        }
        return false
    }

    /** Frees the slot. A second free without a take would hand out two sessions, so it's ignored. */
    fun release() {
        if (slot.availablePermits() == 0) slot.release()
    }

    private const val POLL_MS = 20L
}
