package com.voicepad.app.tasks

import com.voicepad.app.data.Note
import java.util.Calendar
import java.util.TimeZone

/**
 * How many notes the model hasn't read for tasks yet, by the day they were
 * recorded, so the pinned screen can say "3 from today, 5 from yesterday, 34
 * older" and a manual scan has something to count down. Counts every finished
 * note, pinned or not: that is what "Scan all" would read. Kept free of
 * Android so it can be tested.
 */
object TaskBacklog {
    data class Counts(
        val today: Int = 0,
        val yesterday: Int = 0,
        val older: Int = 0,
        /** Not read and never will be: too short to hold a task ("Yeah."). */
        val tooShort: Int = 0,
    ) {
        val total get() = today + yesterday + older
    }

    fun counts(notes: List<Note>, maxAttempts: Int, now: Long, zone: TimeZone = TimeZone.getDefault()): Counts {
        val todayStart = startOfDay(now, zone)
        val yesterdayStart = Calendar.getInstance(zone).apply {
            timeInMillis = todayStart
            add(Calendar.DAY_OF_MONTH, -1)
        }.timeInMillis
        var today = 0
        var yesterday = 0
        var older = 0
        var tooShort = 0
        for (note in notes) {
            if (!note.needsExtraction(maxAttempts, includeUnpinned = true)) continue
            if (!TaskSignals.hasEnoughText(note.currentText)) { tooShort++; continue }
            when {
                note.createdAt >= todayStart -> today++
                note.createdAt >= yesterdayStart -> yesterday++
                else -> older++
            }
        }
        return Counts(today, yesterday, older, tooShort)
    }

    private fun startOfDay(at: Long, zone: TimeZone): Long = Calendar.getInstance(zone).apply {
        timeInMillis = at
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
