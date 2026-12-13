package com.voicepad.app

import android.os.Process

/**
 * Runs model work below the screen's priority, so a tap is handled even while
 * every model thread is busy.
 *
 * Native thread pools (onnxruntime's, llama.cpp's) take the priority of the
 * thread that creates them, so both loading a model and running it go through
 * [run]. The value stays just above Android's background level (10): from 10 on,
 * Android moves the thread to the slow cores, and the transcript would lag.
 */
object ModelPriority {
    /** Linux nice value: the screen runs at 0, so it gets about three times the CPU of a model thread on a shared core. */
    const val NICE = Process.THREAD_PRIORITY_DEFAULT + 5

    inline fun <T> run(block: () -> T): T {
        val before = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        if (before == null || before >= NICE) return block()
        runCatching { Process.setThreadPriority(NICE) }
        try {
            return block()
        } finally {
            runCatching { Process.setThreadPriority(before) }
        }
    }
}
