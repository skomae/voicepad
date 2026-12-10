package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class WhenPhraseTest {
    private val zone = TimeZone.getTimeZone("America/New_York")

    /** Monday 7 Dec 2026, 4:00 PM, when the note was recorded. */
    private val base = at(2026, Calendar.DECEMBER, 7, 16, 0)

    private fun at(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
        Calendar.getInstance(zone).apply { clear(); set(y, m, d, h, min, 0) }.timeInMillis

    private fun resolve(phrase: String) = WhenPhrase.resolve(phrase, base, zone)

    @Test fun tomorrowAtThreeIsTheAfternoonAfterTheRecording() {
        val r = resolve("tomorrow at 3")!!
        assertEquals(at(2026, Calendar.DECEMBER, 8, 15, 0), r.at)
        assertTrue(r.hasTime)
    }

    @Test fun aDayAloneHasNoTime() {
        val r = resolve("Friday")!!
        assertEquals(at(2026, Calendar.DECEMBER, 11), r.at)
        assertFalse(r.hasTime)
    }

    @Test fun theSameWeekdayIsAWeekOn() {
        assertEquals(at(2026, Calendar.DECEMBER, 14), resolve("next Monday")!!.at)
    }

    @Test fun clockTimes() {
        assertEquals(at(2026, Calendar.DECEMBER, 10, 16, 30), resolve("Thursday at 4:30pm")!!.at)
        assertEquals(at(2026, Calendar.DECEMBER, 10, 9, 15), resolve("thursday 9:15 a.m.")!!.at)
        assertEquals(at(2026, Calendar.DECEMBER, 10, 12, 0), resolve("Thursday at noon")!!.at)
        assertEquals(at(2026, Calendar.DECEMBER, 8, 9, 0), resolve("tomorrow morning")!!.at)
    }

    @Test fun aTimeAlreadyPastIsTomorrows() {
        // Recorded at 4 PM: "at 3" can only be tomorrow's.
        assertEquals(at(2026, Calendar.DECEMBER, 8, 15, 0), resolve("at 3")!!.at)
        assertEquals(at(2026, Calendar.DECEMBER, 7, 20, 0), resolve("tonight")!!.at)
    }

    @Test fun relativeTimesCountFromTheRecording() {
        assertEquals(base + 20 * 60_000L, resolve("in 20 minutes")!!.at)
        assertEquals(base + 60 * 60_000L, resolve("in an hour")!!.at)
        val days = resolve("in two days")!!
        assertEquals(at(2026, Calendar.DECEMBER, 9), days.at)
        assertFalse(days.hasTime)
    }

    @Test fun calendarDates() {
        assertEquals(at(2026, Calendar.DECEMBER, 12, 14, 0), resolve("December 12th at 2pm")!!.at)
        assertEquals(at(2026, Calendar.DECEMBER, 24), resolve("24th of Dec")!!.at)
        // January said in December is next year's.
        assertEquals(at(2027, Calendar.JANUARY, 3), resolve("Jan 3")!!.at)
    }

    @Test fun wordsThatAreNotATimeGiveNothing() {
        assertNull(resolve("on the way home"))
        assertNull(resolve("soon"))
        assertNull(resolve("when I sat down"))
    }
}
