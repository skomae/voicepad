package com.voicepad.app.tasks

import com.voicepad.app.data.ExtractionStatus
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteExtraction
import com.voicepad.app.data.Revision
import com.voicepad.app.data.RevisionSource
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class TaskBacklogTest {
    private val zone = TimeZone.getTimeZone("America/New_York")

    private fun at(day: Int, hour: Int): Long = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.DECEMBER, day, hour, 0, 0)
    }.timeInMillis

    private fun note(id: String, text: String, createdAt: Long, pinned: Boolean = false, read: Boolean = false): Note {
        val rev = Revision(id = "$id-r", text = text, source = RevisionSource.TRANSCRIPTION)
        return Note(
            id = id, createdAt = createdAt, pinned = pinned, revisions = listOf(rev),
            extraction = if (read) NoteExtraction(rev.id, ExtractionStatus.DONE) else null,
        )
    }

    @Test fun countsUnreadNotesByDayPinnedOrNot() {
        val now = at(13, 15)
        val notes = listOf(
            note("t1", "call the dentist tomorrow", at(13, 9)),
            note("t2", "buy oat milk and bread", at(13, 0), pinned = true),
            note("t3", "already read this one", at(13, 10), read = true),
            note("y1", "send the invoice to Sam", at(12, 23)),
            note("o1", "pay the electric bill", at(11, 23)),
            note("o2", "renew the passport soon", at(1, 8)),
            note("short", "Yeah.", at(13, 11)),
        )
        val c = TaskBacklog.counts(notes, maxAttempts = 3, now = now, zone = zone)
        assertEquals(TaskBacklog.Counts(today = 2, yesterday = 1, older = 2, tooShort = 1), c)
        assertEquals(5, c.total)
    }

    @Test fun queueKeepsTheReaderOrderAndExplainsIt() {
        val notes = listOf(
            note("plain", "lovely walk by the river today evening", at(13, 12)),
            note("remind", "remind me about the parcel", at(10, 12)),
            note("newest", "random thoughts about the garden layout", at(13, 14)),
        )
        val q = TaskSignals.queue(notes, emptySet(), 3, includeUnpinned = true).map { it.id }
        assertEquals(listOf("remind", "plain", "newest"), q)
        assertEquals("says “remind me”", TaskSignals.reason("Remind me about the parcel"))
        assertEquals("has “today” in it", TaskSignals.reason("lovely walk today"))
        assertEquals("newest first", TaskSignals.reason("random thoughts"))
        // Unpinned notes only join with includeUnpinned.
        assertEquals(emptyList<String>(), TaskSignals.queue(notes, emptySet(), 3, includeUnpinned = false).map { it.id })
    }

    @Test fun scanStateKeepsRecentReadsNewestFirst() {
        var s = TaskScanState(currentNoteId = "a", currentTitle = "A")
        repeat(10) { i -> s = s.withRead(TaskRead("n$i", "N$i", "newest first", millis = 1000L * (i + 1), found = 0, failed = false)) }
        assertEquals(false, s.running)
        assertEquals(10, s.readThisRun)
        assertEquals(8, s.recent.size)
        assertEquals("n9", s.recent.first().noteId)
        assertEquals(6500L, s.averageMillis)
    }
}
