package com.voicepad.app.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When a listening session ends its note: at a long pause once it has run a
 * while, or when its audio is filling memory whatever is happening.
 */
class SessionCutTest {

    @Test
    fun `a long pause after a long session ends the note`() {
        assertTrue(SessionCut.shouldCut(quietSeconds = 50.0, sessionSeconds = 600.0, bufferedSeconds = 20.0, busy = false, hasSpeech = true))
    }

    @Test
    fun `a short pause does not`() {
        assertFalse(SessionCut.shouldCut(quietSeconds = 30.0, sessionSeconds = 600.0, bufferedSeconds = 20.0, busy = false, hasSpeech = true))
    }

    @Test
    fun `a long pause early in the session keeps one note`() {
        assertFalse(SessionCut.shouldCut(quietSeconds = 120.0, sessionSeconds = 60.0, bufferedSeconds = 10.0, busy = false, hasSpeech = true))
    }

    @Test
    fun `speech waiting for the recogniser is not a break`() {
        assertFalse(SessionCut.shouldCut(quietSeconds = 120.0, sessionSeconds = 900.0, bufferedSeconds = 30.0, busy = true, hasSpeech = true))
    }

    @Test
    fun `audio filling memory cuts even mid-sentence`() {
        assertTrue(SessionCut.shouldCut(quietSeconds = 0.0, sessionSeconds = 900.0, bufferedSeconds = 601.0, busy = true, hasSpeech = true))
    }

    @Test
    fun `a session that has just started never cuts`() {
        assertFalse(SessionCut.shouldCut(quietSeconds = 0.0, sessionSeconds = 1.0, bufferedSeconds = 1.0, busy = false, hasSpeech = false))
    }

    @Test
    fun `silence in a room that never spoke writes no note`() {
        assertFalse(SessionCut.shouldCut(quietSeconds = 2000.0, sessionSeconds = 2000.0, bufferedSeconds = 30.0, busy = false, hasSpeech = false))
    }

    @Test
    fun `ten minutes of audio is the ceiling, not thirty`() {
        // 32 minutes of one channel was 123 MB and the next doubling was 245 MB: the crash.
        assertTrue(SessionCut.MAX_BUFFERED_SECONDS <= 600)
        assertTrue(SessionCut.shouldCut(0.0, 4000.0, SessionCut.MAX_BUFFERED_SECONDS.toDouble(), busy = false, hasSpeech = true))
        assertFalse(SessionCut.shouldCut(0.0, 4000.0, SessionCut.MAX_BUFFERED_SECONDS - 1.0, busy = false, hasSpeech = true))
    }
}
