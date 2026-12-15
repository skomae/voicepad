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
}
