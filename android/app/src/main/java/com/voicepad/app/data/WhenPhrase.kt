package com.voicepad.app.data

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Turns the time words a speaker used ("tomorrow at 3", "next Friday", "in 20
 * minutes", "Dec 12 at 4:30pm") into a moment, counted from when the note was
 * recorded, not from now: "tomorrow" in a note made on Monday is Tuesday whenever
 * it is read. English only; anything it can't read stays as words, with no date.
 * Pure, so the rules are tested without Android.
 */
object WhenPhrase {
    /** A resolved time. [hasTime] is false for a day with no time of day ("Friday"): [at] is its midnight. */
    data class Resolved(val at: Long, val hasTime: Boolean)

    fun resolve(phrase: String, base: Long, zone: TimeZone = TimeZone.getDefault()): Resolved? {
        val text = " " + phrase.lowercase(Locale.ROOT)
            .replace("a.m.", "am").replace("p.m.", "pm")
            .replace(Regex("[,.!?;]"), " ")
            .replace(Regex("\\s+"), " ").trim() + " "

        val cal = Calendar.getInstance(zone).apply { timeInMillis = base }

        // "in 20 minutes", "in an hour", "in two days": counted from the recording itself.
        AFTER.find(text)?.let { m ->
            val n = number(m.groupValues[1]) ?: return@let
            val unit = m.groupValues[2]
            when {
                unit.startsWith("min") -> cal.add(Calendar.MINUTE, n)
                unit.startsWith("hour") -> cal.add(Calendar.HOUR_OF_DAY, n)
                unit.startsWith("day") -> cal.add(Calendar.DAY_OF_YEAR, n)
                unit.startsWith("week") -> cal.add(Calendar.WEEK_OF_YEAR, n)
                unit.startsWith("month") -> cal.add(Calendar.MONTH, n)
            }
            val exact = unit.startsWith("min") || unit.startsWith("hour")
            if (exact) return Resolved(cal.timeInMillis, true)
            return finish(cal, timeOfDay(text))
        }
        if (" half an hour " in text || " in half an hour " in text) {
            return Resolved(base + 30 * 60_000L, true)
        }

        val time = timeOfDay(text)
        val day = day(text, cal)
        if (!day && time == null) return null
        if (!day && time != null) {
            // A time alone is the next time it comes round after the recording.
            setTime(cal, time)
            if (cal.timeInMillis <= base) cal.add(Calendar.DAY_OF_YEAR, 1)
            return Resolved(cal.timeInMillis, true)
        }
        return finish(cal, time)
    }

    private fun finish(cal: Calendar, time: Pair<Int, Int>?): Resolved {
        if (time == null) {
            setTime(cal, 0 to 0)
            return Resolved(cal.timeInMillis, false)
        }
        setTime(cal, time)
        return Resolved(cal.timeInMillis, true)
    }

    private fun setTime(cal: Calendar, time: Pair<Int, Int>) {
        cal.set(Calendar.HOUR_OF_DAY, time.first)
        cal.set(Calendar.MINUTE, time.second)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
    }

    /** Moves [cal] to the day [text] names; false when it names none (cal untouched). */
    private fun day(text: String, cal: Calendar): Boolean {
        when {
            " day after tomorrow " in text -> { cal.add(Calendar.DAY_OF_YEAR, 2); return true }
            " tomorrow " in text || " tmrw " in text -> { cal.add(Calendar.DAY_OF_YEAR, 1); return true }
            " today " in text || " tonight " in text || " this morning " in text ||
                " this afternoon " in text || " this evening " in text -> return true
            " next week " in text -> { cal.add(Calendar.DAY_OF_YEAR, 7); return true }
            " next month " in text -> { cal.add(Calendar.MONTH, 1); cal.set(Calendar.DAY_OF_MONTH, 1); return true }
        }
        WEEKDAY.find(text)?.let { m ->
            val target = WEEKDAYS.indexOf(m.groupValues[2].take(3)) + Calendar.SUNDAY
            // "Sat", "sun", "mon" and "wed" are left out above: they are words too.
            // The next one after the recording's day: "Friday" said on a Friday is a week on.
            var ahead = (target - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
            if (ahead == 0) ahead = 7
            cal.add(Calendar.DAY_OF_YEAR, ahead)
            return true
        }
        if (" weekend " in text) {
            var ahead = (Calendar.SATURDAY - cal.get(Calendar.DAY_OF_WEEK) + 7) % 7
            if (ahead == 0 && cal.get(Calendar.DAY_OF_WEEK) != Calendar.SATURDAY) ahead = 7
            cal.add(Calendar.DAY_OF_YEAR, ahead)
            return true
        }
        val monthFirst = MONTH_DAY.find(text)
        val dayFirst = DAY_MONTH.find(text)
        val (month, date) = when {
            monthFirst != null -> month(monthFirst.groupValues[1]) to monthFirst.groupValues[2].toInt()
            dayFirst != null -> month(dayFirst.groupValues[2]) to dayFirst.groupValues[1].toInt()
            else -> return false
        }
        if (month == null || date !in 1..31) return false
        val recorded = cal.timeInMillis
        cal.set(Calendar.MONTH, month)
        cal.set(Calendar.DAY_OF_MONTH, date.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH)))
        // A date already well past means next year's ("Jan 3" said in December).
        if (cal.timeInMillis < recorded - 2 * DAY_MS) cal.add(Calendar.YEAR, 1)
        return true
    }

    /** Hour and minute [text] names, or null. "At 3" with no am/pm is read as a waking hour. */
    private fun timeOfDay(text: String): Pair<Int, Int>? {
        CLOCK_12.find(text)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 1..12 || min !in 0..59) return@let
            val pm = m.groupValues[3] == "pm"
            return (h % 12 + if (pm) 12 else 0) to min
        }
        CLOCK_24.find(text)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h in 0..23 && min in 0..59) return wakingHour(h, text) to min
        }
        AT_HOUR.find(text)?.let { m ->
            val h = number(m.groupValues[1]) ?: return@let
            if (h in 1..12) return wakingHour(h, text) to 0
            if (h in 13..23) return h to 0
        }
        return when {
            " noon " in text || " midday " in text || " lunch " in text || " lunchtime " in text -> 12 to 0
            " midnight " in text -> 23 to 59
            " tonight " in text -> 20 to 0
            " morning " in text -> 9 to 0
            " afternoon " in text -> 15 to 0
            " evening " in text -> 18 to 0
            " end of the day " in text || " end of day " in text -> 17 to 0
            else -> null
        }
    }

    /** 1–6 with no am/pm is afternoon ("at 3"), unless the phrase says morning. */
    private fun wakingHour(h: Int, text: String): Int =
        if (h in 1..6 && " morning " !in text) h + 12 else h

    private fun number(word: String): Int? = word.toIntOrNull() ?: NUMBERS[word]

    private fun month(word: String): Int? = MONTHS.indexOfFirst { word.startsWith(it) }.takeIf { it >= 0 }

    private const val DAY_MS = 24 * 60 * 60_000L

    private val NUMBERS = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40, "forty-five" to 45,
    )
    private val WEEKDAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    private const val NUM = "(\\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fifteen|twenty|thirty|forty-five|forty)"
    private val AFTER = Regex(" in $NUM (minutes?|mins?|hours?|days?|weeks?|months?) ")
    private val WEEKDAY = Regex(" (next |this |on |coming )?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|tue|tues|thu|thur|thurs|fri) ")
    private const val MONTH_WORD = "(january|february|march|april|may|june|july|august|september|october|november|december|jan|feb|mar|apr|jun|jul|aug|sept|sep|oct|nov|dec)"
    private val MONTH_DAY = Regex(" $MONTH_WORD (\\d{1,2})(?:st|nd|rd|th)? ")
    private val DAY_MONTH = Regex(" (\\d{1,2})(?:st|nd|rd|th)? (?:of )?$MONTH_WORD ")
    private val CLOCK_12 = Regex(" (\\d{1,2})(?::(\\d{2}))? ?(am|pm) ")
    private val CLOCK_24 = Regex(" (\\d{1,2}):(\\d{2}) ")
    private val AT_HOUR = Regex(" at (\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)(?: o'clock| oclock)? ")
}
