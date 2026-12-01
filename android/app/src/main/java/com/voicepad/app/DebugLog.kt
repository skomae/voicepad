package com.voicepad.app

import android.content.Context
import android.util.Log as L
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mirrors everything the app logs and toasts to an on-device file
 * (`filesDir/debug.log`), gated by [enabled] (off until the user turns it on
 * in Settings). When off, [record] is a no-op and no file is written.
 *
 * The android.util.Log calls are aliased as `L` so the shims still forward to
 * the platform logger while keeping the app-wide migration (every other
 * `Log.<level>` call → `DebugLog.<level>`) greppably complete.
 */
object DebugLog {
    /** Whether the log is being written; off means [record] does nothing. */
    @Volatile
    var enabled: Boolean = false
        private set

    private const val MAX_BYTES = 1024L * 1024L // 1 MB
    private const val KEEP_BYTES = 512L * 1024L // ~512 KB of the tail

    /** Where the log lives; set once by [init]. */
    lateinit var file: File
        private set

    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    /** Reads [enabled] from the app's "settings" prefs and remembers the log file. */
    fun init(context: Context) {
        val app = context.applicationContext
        file = File(app.filesDir, "debug.log")
        enabled = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean("debugLogEnabled", false)
    }

    /** Turns writing on or off; does not persist (see `RecordingController.setDebugLog`). */
    fun setEnabled(value: Boolean) {
        enabled = value
    }

    fun v(tag: String, msg: String, throwable: Throwable? = null) {
        L.v(tag, msg, throwable)
        record(tag, "V", msg, throwable)
    }

    fun d(tag: String, msg: String, throwable: Throwable? = null) {
        L.d(tag, msg, throwable)
        record(tag, "D", msg, throwable)
    }

    fun i(tag: String, msg: String, throwable: Throwable? = null) {
        L.i(tag, msg, throwable)
        record(tag, "I", msg, throwable)
    }

    fun w(tag: String, msg: String, throwable: Throwable? = null) {
        L.w(tag, msg, throwable)
        record(tag, "W", msg, throwable)
    }

    fun e(tag: String, msg: String, throwable: Throwable? = null) {
        L.e(tag, msg, throwable)
        record(tag, "E", msg, throwable)
    }

    /** Appends one `yyyy-MM-dd HH:mm:ss.SSS [level] tag: message` line, trimming the head past ~1 MB. */
    @Synchronized
    fun record(tag: String, level: String, message: String, throwable: Throwable? = null) {
        if (!enabled || !::file.isInitialized) return
        runCatching {
            val text = if (throwable == null) message else "$message\n${L.getStackTraceString(throwable)}"
            val line = "${stamp.format(Date())} [$level] $tag: $text\n"
            if (file.length() > MAX_BYTES) keepTail()
            file.appendText(line)
        }
    }

    /** The whole log, or "" if nothing has been written yet. */
    @Synchronized
    fun read(): String =
        if (!::file.isInitialized || !file.exists()) "" else runCatching { file.readText() }.getOrDefault("")

    /** Rewrites the file to keep only its last ~512 KB, on a line boundary. */
    private fun keepTail() {
        val bytes = file.readBytes()
        if (bytes.size <= KEEP_BYTES) return
        var start = (bytes.size - KEEP_BYTES).toInt()
        val newline = '\n'.code.toByte()
        while (start < bytes.size && bytes[start] != newline) start++
        if (start < bytes.size) start++ // drop the partial first line, keep the newline after it
        file.writeBytes(bytes.copyOfRange(start, bytes.size))
    }
}
