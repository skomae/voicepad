package com.voicepad.app.data

import com.voicepad.app.data.NoteWindow.CHUNK_MS
import com.voicepad.app.data.NoteWindow.INITIAL_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteWindowTest {
    private val hour = 60 * 60_000L
    private val now = 1_000 * hour

    @Test
    fun `opens on the last 24 hours`() {
        val times = listOf(now - 2 * hour, now - 30 * hour)
        assertEquals(now - INITIAL_MS, NoteWindow.initialStart(times, now))
        assertTrue(NoteWindow.hasOlder(times, now - INITIAL_MS))
    }

    @Test
    fun `scrolling up adds six hours`() {
        val start = now - INITIAL_MS
        val times = listOf(now - 26 * hour)
        assertEquals(start - CHUNK_MS, NoteWindow.extend(times, start))
    }

    @Test
    fun `an empty stretch is skipped, so each step adds notes`() {
        val start = now - INITIAL_MS
        val old = now - 200 * hour
        val next = NoteWindow.extend(listOf(old), start)
        assertTrue(old >= next)
        assertEquals(old - CHUNK_MS + 1, next)
        assertFalse(NoteWindow.hasOlder(listOf(old), next))
    }

    @Test
    fun `a quiet day opens on the newest notes instead of an empty list`() {
        val newest = now - 50 * hour
        val start = NoteWindow.initialStart(listOf(newest, newest - 3 * hour, newest - 20 * hour), now)
        assertTrue(newest >= start && newest - 3 * hour >= start)
        assertTrue(newest - 20 * hour < start)
    }

    @Test
    fun `nothing older leaves the window where it is`() {
        val start = now - INITIAL_MS
        assertEquals(start, NoteWindow.extend(listOf(now - hour), start))
        assertEquals(start, NoteWindow.initialStart(emptyList(), now))
    }
}
