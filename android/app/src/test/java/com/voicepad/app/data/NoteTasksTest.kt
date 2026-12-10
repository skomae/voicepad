package com.voicepad.app.data

import com.voicepad.app.llm.TaskPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class NoteTasksTest {
    private val zone = TimeZone.getTimeZone("America/New_York")
    private val base = Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, 7, 16, 0, 0) }.timeInMillis

    private val note = "uh so tomorrow at 3 I have the vet appointment for Milo, and I need to renew my passport " +
        "at some point, and remind me to text Sam on Friday about the tickets"

    @Test fun keepsItemsTheNoteBacksUpAndResolvesTheirTimes() {
        val reply = "EVENT: Vet appointment for Milo | tomorrow at 3\n" +
            "TODO: Renew passport\n" +
            "REMINDER: Text Sam about the tickets | on Friday\n"
        val items = NoteTasks.fromReply(reply, note, base, zone)
        assertEquals(listOf(TaskKind.EVENT, TaskKind.TODO, TaskKind.REMINDER), items.map { it.kind })
        val vet = items[0]
        assertEquals("tomorrow at 3", vet.whenPhrase)
        assertTrue(vet.hasTime)
        assertEquals(base + 23 * 60 * 60_000L, vet.at)
        assertNull(items[1].at)
        assertFalse(items[2].hasTime)
    }

    @Test fun dropsTheWorkedExampleAndInventedItems() {
        val reply = TaskPrompt.EXAMPLE_OUT + "TODO: Book a flight to Paris\nTODO: Renew passport\n"
        val items = NoteTasks.fromReply(reply, note, base, zone)
        assertEquals(listOf("Renew passport"), items.map { it.text })
    }

    @Test fun dropsTimeWordsTheSpeakerDidNotSay() {
        val items = NoteTasks.fromReply("TODO: Renew passport | next Tuesday\n", note, base, zone)
        assertEquals(1, items.size)
        assertNull(items[0].whenPhrase)
        assertNull(items[0].at)
    }

    @Test fun aConversationTranscriptGivesOnlyRealItems() {
        // Gemma 3 1B on the phone, for a three-speaker note with no times in it.
        val transcript = "Speaker 1: That's also Let's also remove the\n\nSpeaker 2: Five minute Fifteen minute and thirty minute autos. " +
            "Auto slip. Autumn split.\n\nSpeaker 3: From See\n\nSpeaker 2: That's not necessary since we now have a custom field. hjggh"
        val reply = "TODO: Remove the autos\n" +
            "REMINDER: Five minute Fifteen minute and thirty minute autos. Auto slip. Autumn split.\n" +
            "EVENT: See | custom field hjggh  (Implies a change or adjustment)\n"
        val items = NoteTasks.fromReply(reply, transcript, base, zone)
        assertEquals(listOf("Remove the autos", "Five minute Fifteen minute and thirty minute autos. Auto slip. Autumn split"), items.map { it.text })
        // No time was said, so neither is a reminder.
        assertEquals(listOf(TaskKind.TODO, TaskKind.TODO), items.map { it.kind })
    }

    @Test fun noneMeansNothing() {
        assertTrue(NoteTasks.fromReply("NONE", "just thinking out loud about the weather", base, zone).isEmpty())
    }

    @Test fun repeatsAreKeptOnce() {
        val items = NoteTasks.fromReply("TODO: Renew passport\nTODO: renew passport.\n", note, base, zone)
        assertEquals(1, items.size)
    }

    @Test fun aRepeatSaidShorterIsKeptOnce() {
        // What Qwen3 4B gave for a Mandarin note: the example leaked in and lines repeated.
        val zh = "明天下午三点去看牙医，还要买牛奶"
        val reply = "TODO: 明天下午三点去看牙医\nTODO: 还要买牛奶\nREMINDER: 送发票 | 明天早上\n" +
            "EVENT: 团队午餐 | 周四中午\nTODO: 买牛奶\nTODO: 明天下午三点去看牙医\n"
        assertEquals(listOf("明天下午三点去看牙医", "还要买牛奶"), NoteTasks.fromReply(reply, zh, base, zone).map { it.text })
    }

    @Test fun scriptsWithoutSpacesCompareByCharacter() {
        val zh = "明天下午三点去看牙医，还要买牛奶"
        assertTrue(NoteTasks.grounded("买牛奶", zh))
        assertTrue(NoteTasks.grounded("去看牙医", zh))
        assertFalse(NoteTasks.grounded("预订机票去巴黎", zh))
    }

    @Test fun readingAgainKeepsWhatYouDid() {
        val old = listOf(
            NoteTask(id = "a", kind = TaskKind.TODO, text = "Renew passport", done = true),
            NoteTask(id = "b", kind = TaskKind.REMINDER, text = "Text Sam", dismissed = true, reminderAt = 5),
        )
        val fresh = listOf(
            NoteTask(kind = TaskKind.TODO, text = "Renew passport"),
            NoteTask(kind = TaskKind.TODO, text = "Buy stamps"),
        )
        val merged = NoteTasks.merge(old, fresh)
        assertEquals("a", merged[0].id)
        assertTrue(merged[0].done)
        assertFalse(merged[1].done)
    }

    @Test fun visibleHidesDismissedAndPutsDoneLast() {
        val items = listOf(
            NoteTask(kind = TaskKind.TODO, text = "done", done = true),
            NoteTask(kind = TaskKind.TODO, text = "hidden", dismissed = true),
            NoteTask(kind = TaskKind.EVENT, text = "later", at = 20),
            NoteTask(kind = TaskKind.EVENT, text = "sooner", at = 10),
            NoteTask(kind = TaskKind.TODO, text = "undated"),
        )
        assertEquals(listOf("sooner", "later", "undated", "done"), NoteTasks.visible(items).map { it.text })
    }

    @Test fun onlyPinnedNotesWithFinishedTextNeedReading() {
        val rev = Revision(id = "r1", text = "call mum", source = RevisionSource.TRANSCRIPTION)
        val pinned = Note(revisions = listOf(rev), pinned = true)
        assertTrue(pinned.needsExtraction(3))
        assertFalse(pinned.copy(pinned = false).needsExtraction(3))
        assertFalse(pinned.copy(status = TranscriptionStatus.PENDING).needsExtraction(3))
        val read = pinned.copy(extraction = NoteExtraction("r1", ExtractionStatus.DONE))
        assertFalse(read.needsExtraction(3))
        // An edit makes the reading stale.
        assertTrue(read.copy(revisions = listOf(rev, rev.copy(id = "r2"))).needsExtraction(3))
        assertFalse(pinned.copy(extraction = NoteExtraction("r1", ExtractionStatus.FAILED, attempts = 3)).needsExtraction(3))
        // With the scan-all setting on, unpinned notes are read too — but not
        // archived ones and not notes without finished text.
        val unpinned = pinned.copy(pinned = false)
        assertTrue(unpinned.needsExtraction(3, includeUnpinned = true))
        assertFalse(unpinned.copy(archived = true).needsExtraction(3, includeUnpinned = true))
        assertFalse(unpinned.copy(revisions = listOf(rev.copy(text = "   "))).needsExtraction(3, includeUnpinned = true))
    }
}
