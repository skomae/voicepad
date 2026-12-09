package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class NoteTimeTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val en = Locale.US
    private val min = 60_000L
    // Mon 7 Dec 2026, 15:40 UTC
    private val now = 1_796_658_000_000L

    private fun divider(previous: Long?, time: Long) = NoteTime.divider(previous, time, now, utc, en)

    @Test
    fun `no divider inside a burst`() {
        assertNull(divider(now - 10 * min, now - 7 * min))
    }

    @Test
    fun `minutes later after a short gap on the same day`() {
        assertEquals("12 min later", divider(now - 20 * min, now - 8 * min))
    }

    @Test
    fun `day and time after a long gap, and for the first note`() {
        val long = divider(now - 3 * 60 * min, now)!!
        assertEquals(true, long.startsWith("Today ") && long.contains("3:40"))
        assertEquals(true, divider(null, now)!!.startsWith("Today "))
        assertEquals(true, divider(null, now - 24 * 60 * min)!!.startsWith("Yesterday "))
        assertEquals(true, divider(null, now - 3 * 24 * 60 * min)!!.startsWith("Fri 4 Dec "))
        assertEquals(true, divider(null, now - 400L * 24 * 60 * min)!!.contains("2025"))
    }

    @Test
    fun `a short gap across midnight shows the day`() {
        val midnight = now - (15 * 60 + 40) * min
        assertEquals(true, divider(midnight - 10 * min, midnight + 10 * min)!!.startsWith("Today "))
    }
}
