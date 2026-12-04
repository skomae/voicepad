package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSplitTest {
    private val r = 100 // samples per second, to keep numbers readable
    private fun s(seconds: Double) = (seconds * r).toInt()

    @Test
    fun `off never splits`() {
        assertFalse(AutoSplit.OFF.shouldSplit(0, s(3600.0), false, s(1.0), r))
    }

    @Test
    fun `silence mode splits once the pause is long enough`() {
        val m = AutoSplit.SILENCE_10S
        assertFalse(m.shouldSplit(0, s(19.0), false, s(10.0), r))   // 9 s quiet
        assertTrue(m.shouldSplit(0, s(20.0), false, s(10.0), r))    // 10 s quiet
        assertFalse(m.shouldSplit(0, s(20.0), true, s(10.0), r))    // talking again
    }

    @Test
    fun `nothing said yet means no split, so silence alone never creates empty notes`() {
        assertFalse(AutoSplit.SILENCE_10S.shouldSplit(0, s(300.0), false, null, r))
    }

    @Test
    fun `short silence options split quickly`() {
        assertFalse(AutoSplit.SILENCE_2S.shouldSplit(0, s(11.9), false, s(10.0), r))
        assertTrue(AutoSplit.SILENCE_2S.shouldSplit(0, s(12.0), false, s(10.0), r))
        assertTrue(AutoSplit.SILENCE_5S.shouldSplit(0, s(15.0), false, s(10.0), r))
    }

    @Test fun defaultsToThreeSecondsOfSilence() {
        org.junit.Assert.assertEquals(AutoSplit.SILENCE_3S, AutoSplit.DEFAULT)
    }

    // The marker beside the record button shows this draining.

    @Test
    fun `wait left drains through the pause and refills on the next word`() {
        val m = AutoSplit.SILENCE_10S
        assertEquals(1f, m.waitLeft(0, s(10.0), s(10.0), r)!!, 0.001f)   // word just heard
        assertEquals(0.5f, m.waitLeft(0, s(15.0), s(10.0), r)!!, 0.001f) // 5 s of 10 quiet
        assertEquals(0f, m.waitLeft(0, s(20.0), s(10.0), r)!!, 0.001f)   // split is due
        assertEquals(1f, m.waitLeft(0, s(30.0), s(30.0), r)!!, 0.001f)   // spoke again: full
    }

    @Test
    fun `wait left is full again right after a split`() {
        val m = AutoSplit.SILENCE_3S
        val noteStart = s(100.0) // the new note begins where the last word was heard
        // A sample lands a hair after the word, so "full" is just under 1.
        assertTrue(m.waitLeft(noteStart, noteStart + 1, noteStart, r)!! > 0.99f)
    }

    @Test
    fun `no wait to show when there is no timer`() {
        assertNull(AutoSplit.OFF.waitLeft(0, s(60.0), s(1.0), r))
        // Nothing said yet: no split can happen, so no clock to show.
        assertNull(AutoSplit.SILENCE_3S.waitLeft(0, s(60.0), null, r))
    }

    @Test
    fun `1 second and 4 second silence split at the right samples`() {
        val one = AutoSplit.SILENCE_1S
        assertFalse(one.shouldSplit(0, s(10.9), false, s(10.0), r))  // 0.9 s quiet
        assertTrue(one.shouldSplit(0, s(11.0), false, s(10.0), r))   // 1.0 s quiet
        assertFalse(one.shouldSplit(0, s(11.0), true, s(10.0), r))   // talking again

        val four = AutoSplit.SILENCE_4S
        assertFalse(four.shouldSplit(0, s(13.9), false, s(10.0), r)) // 3.9 s quiet
        assertTrue(four.shouldSplit(0, s(14.0), false, s(10.0), r))  // 4.0 s quiet
        assertFalse(four.shouldSplit(0, s(14.0), true, s(10.0), r))  // talking again
    }

    @Test
    fun `custom splits after the chosen number of seconds`() {
        val m = AutoSplit.CUSTOM
        assertFalse(m.shouldSplit(0, s(26.9), false, s(10.0), r, customSeconds = 17))
        assertTrue(m.shouldSplit(0, s(27.0), false, s(10.0), r, customSeconds = 17))
        assertFalse(m.shouldSplit(0, s(27.0), true, s(10.0), r, customSeconds = 17))
        // Nothing said yet: never split, even with a custom length.
        assertFalse(m.shouldSplit(0, s(300.0), false, null, r, customSeconds = 17))
    }

    @Test
    fun `custom without a value or with a non-positive value never splits`() {
        val m = AutoSplit.CUSTOM
        assertFalse(m.shouldSplit(0, s(300.0), false, s(10.0), r))           // customSeconds null
        assertFalse(m.shouldSplit(0, s(300.0), false, s(10.0), r, customSeconds = 0))
        assertFalse(m.shouldSplit(0, s(300.0), false, s(10.0), r, customSeconds = -5))
    }
}
