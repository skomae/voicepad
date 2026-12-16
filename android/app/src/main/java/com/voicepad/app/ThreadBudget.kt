package com.voicepad.app

/**
 * How many CPU threads a model may use, so the screen always has cores left.
 *
 * Up to two models run at once (live transcription with the final pass, or a
 * rewrite with task finding), each with its own thread pool. Before this, each
 * took up to four threads whatever the phone, so on an eight-core phone the
 * models alone asked for twelve and Android reported the app as not responding
 * while it was only busy. Pure Kotlin so it can be unit-tested.
 */
object ThreadBudget {
    /** Cores left for the screen, the microphone and Android while models run. */
    const val RESERVED_CORES = 2

    /** No model reads noticeably faster past this on a phone (memory, not cores, is the limit). */
    const val MAX_THREADS = 4

    /** The phone's cores, as Android reports them. */
    val cores: Int get() = Runtime.getRuntime().availableProcessors()

    /**
     * Threads for one model on a phone with [cores] cores: two models side by
     * side leave [RESERVED_CORES] free, but never below two threads (one on a
     * one- or two-core phone), as a model on one thread is too slow to keep up.
     */
    fun perModel(cores: Int = this.cores): Int {
        val share = (cores - RESERVED_CORES) / 2
        return share.coerceIn(minOf(2, maxOf(1, cores - 1)), MAX_THREADS)
    }

    /**
     * Threads for the note model while [recordingActive] says whether the
     * microphone is capturing (a paused-while-editing microphone counts as
     * stopped: it records and transcribes nothing).
     *
     * Recording keeps the current live allocation ([perModel], shared with the
     * speech model). With recording stopped nothing else needs the model's
     * cores, so it may use every core but [RESERVED_CORES] — always two cores
     * left free so the screen never drags — but never fewer than it gets while
     * recording, so a small phone never loses threads by being idle.
     *
     * llama.cpp fixes its thread count when the engine loads, so the choice
     * applies on the next engine load; nothing reloads a live engine.
     *
     * On NPU-whitelisted chips (e.g. the Find N6) the note model and the final
     * pass run on the Hexagon HTP, so this core cap chiefly governs the
     * CPU-fallback paths and sherpa's CPU threads; the two-core reserve still
     * keeps the screen responsive everywhere.
     */
    fun threadsFor(recordingActive: Boolean, cores: Int = this.cores): Int {
        val live = perModel(cores)
        if (recordingActive) return live
        return maxOf(live, cores - RESERVED_CORES)
    }
}
