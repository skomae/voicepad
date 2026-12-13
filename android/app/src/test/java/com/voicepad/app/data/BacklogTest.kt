package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class BacklogTest {
    private val rate = 16_000
    private fun s(n: Int) = n * rate

    @Test
    fun `nothing waiting is not behind`() {
        assertEquals(0, Backlog.behindSeconds(s(60), oldestPendingEnd = null, sampleRate = rate))
    }

    @Test
    fun `a whisper batch is not behind`() {
        // Whisper deliberately waits for fifteen seconds before it decodes.
        assertEquals(0, Backlog.behindSeconds(s(30), oldestPendingEnd = s(15), sampleRate = rate))
    }

    @Test
    fun `a stalled recogniser reports how far behind it is`() {
        assertEquals(34, Backlog.behindSeconds(s(34), oldestPendingEnd = 0, sampleRate = rate))
    }

    @Test
    fun `the notice starts at the threshold`() {
        assertEquals(Backlog.NOTICE_SECONDS, Backlog.behindSeconds(s(25), oldestPendingEnd = s(25 - Backlog.NOTICE_SECONDS), sampleRate = rate))
    }

    @Test
    fun `an end before the utterance ended is not behind`() {
        assertEquals(0, Backlog.behindSeconds(s(10), oldestPendingEnd = s(20), sampleRate = rate))
    }

    @Test
    fun `no sample rate means nothing to report`() {
        assertEquals(0, Backlog.behindSeconds(s(60), oldestPendingEnd = 0, sampleRate = 0))
    }

    @Test
    fun `a long sentence transcribed as it ends is not behind`() {
        // 21 s without a pause, ended 3 s ago.
        assertEquals(0, Backlog.behindSeconds(s(24), oldestPendingEnd = s(21), sampleRate = rate))
    }

    @Test
    fun `a long silence leaves nothing to catch up on`() {
        assertEquals(s(598), Backlog.settledUpTo(committedUpTo = 0, detectedUpTo = s(600), idle = true, sampleRate = rate))
    }

    @Test
    fun `speech still to transcribe is never counted as done`() {
        assertEquals(s(5), Backlog.settledUpTo(committedUpTo = s(5), detectedUpTo = s(600), idle = false, sampleRate = rate))
    }

    @Test
    fun `the first moments after a commit don't move it back`() {
        assertEquals(s(5), Backlog.settledUpTo(committedUpTo = s(5), detectedUpTo = s(6), idle = true, sampleRate = rate))
    }
}
