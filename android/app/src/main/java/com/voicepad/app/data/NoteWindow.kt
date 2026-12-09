package com.voicepad.app.data

/**
 * How much of the note history the main list shows: the last day, then six
 * more hours at a time as you scroll up. Rendering years of notes at once is
 * what made a long history slow; the notes themselves all stay loaded (search
 * still finds them). Pure, so the rule is tested without Android.
 */
object NoteWindow {
    const val INITIAL_MS = 24 * 60 * 60_000L
    const val CHUNK_MS = 6 * 60 * 60_000L

    /**
     * Where the window starts on opening: the last 24 hours, or, when nothing
     * was said in them, the six hours before the newest note.
     */
    fun initialStart(times: List<Long>, now: Long): Long {
        val start = now - INITIAL_MS
        if (times.isEmpty() || times.any { it >= start }) return start
        return extend(times, start)
    }

    /**
     * Six hours further back from [start]. A gap with nothing in it is skipped,
     * so every step up adds at least one note: then the six hours before the
     * newest note older than [start].
     */
    fun extend(times: List<Long>, start: Long): Long {
        val next = start - CHUNK_MS
        val newestOlder = times.filter { it < start }.maxOrNull() ?: return start
        return if (newestOlder >= next) next else newestOlder - CHUNK_MS + 1
    }

    /** True when notes older than [start] are waiting to be shown. */
    fun hasOlder(times: List<Long>, start: Long): Boolean = times.any { it < start }
}
