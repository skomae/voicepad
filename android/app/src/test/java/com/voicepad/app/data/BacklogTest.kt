package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class BacklogTest {
    private val rate = 16_000
    private fun s(n: Int) = n * rate

    @Test
    fun `nothing waiting is not behind`() {
        assertEquals(0, Backlog.behindSeconds(s(60), oldestPendingStart = null, sampleRate = rate))
    }

    @Test
    fun `a whisper batch is not behind`() {
        // Whisper deliberately waits for fifteen seconds before it decodes.
        assertEquals(0, Backlog.behindSeconds(s(30), oldestPendingStart = s(15), sampleRate = rate))
    }

    @Test
    fun `a stalled recogniser reports how far behind it is`() {
        assertEquals(34, Backlog.behindSeconds(s(34), oldestPendingStart = 0, sampleRate = rate))
    }

    @Test
    fun `the notice starts at the threshold`() {
        assertEquals(Backlog.NOTICE_SECONDS, Backlog.behindSeconds(s(25), oldestPendingStart = s(25 - Backlog.NOTICE_SECONDS), sampleRate = rate))
    }

    @Test
    fun `an end before the utterance started is not behind`() {
        assertEquals(0, Backlog.behindSeconds(s(10), oldestPendingStart = s(20), sampleRate = rate))
    }

    @Test
    fun `no sample rate means nothing to report`() {
        assertEquals(0, Backlog.behindSeconds(s(60), oldestPendingStart = 0, sampleRate = 0))
    }
}
