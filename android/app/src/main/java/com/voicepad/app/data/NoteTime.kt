package com.voicepad.app.data

import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Chat-style dividers between notes: "12 min later" after a short gap, the day
 * and time after a long one, and nothing inside a burst of notes made close
 * together. Pure, so the rule is tested without Android.
 */
object NoteTime {
    /** Notes closer than this read as one burst: no divider between them. */
    const val BURST_MS = 5 * 60_000L
    /** Up to this gap on the same day, the divider is relative ("40 min later"). */
    const val RELATIVE_MS = 60 * 60_000L

    /**
     * The divider to show above the note made at [time], after the one made at
     * [previous] (null for the first note), or null for none.
     */
    fun divider(
        previous: Long?,
        time: Long,
        now: Long,
        zone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (previous != null) {
            val gap = time - previous
            if (gap < BURST_MS) return null
            if (gap < RELATIVE_MS && sameDay(previous, time, zone)) return "${gap / 60_000} min later"
        }
        return dayAndTime(time, now, zone, locale)
    }

    /** "Today 3:40 PM", "Yesterday 9:12 AM", "Mon 7 Dec 3:40 PM", with the year when it isn't this one. */
    fun dayAndTime(time: Long, now: Long, zone: TimeZone, locale: Locale): String {
        val clock = DateFormat.getTimeInstance(DateFormat.SHORT, locale).apply { timeZone = zone }.format(Date(time))
        val days = dayNumber(now, zone) - dayNumber(time, zone)
        val day = when {
            days == 0L -> "Today"
            days == 1L -> "Yesterday"
            else -> {
                val sameYear = calendar(time, zone).get(Calendar.YEAR) == calendar(now, zone).get(Calendar.YEAR)
                val pattern = if (sameYear) "EEE d MMM" else "EEE d MMM yyyy"
                java.text.SimpleDateFormat(pattern, locale).apply { timeZone = zone }.format(Date(time))
            }
        }
        return "$day $clock"
    }

    private fun sameDay(a: Long, b: Long, zone: TimeZone) = dayNumber(a, zone) == dayNumber(b, zone)

    /** Days since the epoch in [zone], so "yesterday" follows the local calendar. */
    private fun dayNumber(time: Long, zone: TimeZone): Long =
        Math.floorDiv(time + zone.getOffset(time), 86_400_000L)

    private fun calendar(time: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = time }
}
