package com.voicepad.app.tasks

import com.voicepad.app.data.Note
import com.voicepad.app.data.Revision
import com.voicepad.app.data.RevisionSource
import com.voicepad.app.data.TranscriptionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskSignalsTest {
    private fun note(
        id: String,
        text: String,
        createdAt: Long = 0L,
        pinned: Boolean = true,
        archived: Boolean = false,
        status: TranscriptionStatus = TranscriptionStatus.DONE,
    ) = Note(
        id = id,
        createdAt = createdAt,
        revisions = listOf(Revision(id = "$id-r", text = text, source = RevisionSource.TRANSCRIPTION)),
        pinned = pinned,
        archived = archived,
        status = status,
    )

    @Test fun englishCommandPhrasesAreDetected() {
        assertTrue(TaskSignals.hasCommandPhrase("Remind me to call the dentist"))
        assertTrue(TaskSignals.hasCommandPhrase("REMIND ME tomorrow"))
        assertTrue(TaskSignals.hasCommandPhrase("I have a calendar appointment on Tuesday"))
        assertTrue(TaskSignals.hasCommandPhrase("We need a new event for the launch"))
        assertFalse(TaskSignals.hasCommandPhrase("The weather was nice today"))
    }

    @Test fun mandarinCommandPhrasesAreDetected() {
        assertTrue(TaskSignals.hasCommandPhrase("提醒我给妈妈打电话"))
        assertTrue(TaskSignals.hasCommandPhrase("别忘了买牛奶"))
        assertFalse(TaskSignals.hasCommandPhrase("今天天气很好，我去公园走了走"))
    }

    @Test fun signalsInReturnsTheMatchedPhrases() {
        val signals = TaskSignals.signalsIn("Remind me to call Sam about the appointment")
        assertTrue(signals.isNotEmpty())
        assertTrue(signals.contains("remind me"))
        assertTrue(signals.contains("appointment"))
        assertTrue(TaskSignals.signalsIn("The weather was nice today").isEmpty())
    }

    @Test fun newestNotesAreScannedFirst() {
        // LIFO: both are untried, done, pinned; the older one has no signals.
        val older = note("old", "Just thinking out loud about the day", createdAt = 1_000L)
        val newer = note("new", "Picked up the kids at three", createdAt = 2_000L)
        assertEquals("new", TaskSignals.nextToScan(listOf(older, newer), emptySet(), 3, false)?.id)
    }

    @Test fun commandPhraseNotesJumpAheadOfNewerPlainOnes() {
        val plain = note("plain", "Just thinking out loud about the day", createdAt = 2_000L)
        val command = note("command", "Remind me to call the dentist", createdAt = 1_000L)
        assertEquals("command", TaskSignals.nextToScan(listOf(plain, command), emptySet(), 3, false)?.id)
    }

    @Test fun triedNotesAreSkipped() {
        val only = note("only", "Remind me to call the dentist", createdAt = 1_000L)
        assertNull(TaskSignals.nextToScan(listOf(only), setOf("only:only-r"), 3, false))
    }

    @Test fun unpinnedNotesCountOnlyWhenScanningAllNotes() {
        val unpinned = note("unpinned", "Remind me to call the dentist", createdAt = 1_000L, pinned = false)
        assertNull(TaskSignals.nextToScan(listOf(unpinned), emptySet(), 3, includeUnpinned = false))
        assertEquals("unpinned", TaskSignals.nextToScan(listOf(unpinned), emptySet(), 3, includeUnpinned = true)?.id)
    }

    @Test fun archivedNotesAreNeverReturned() {
        val archived = note("gone", "Remind me to call the dentist", createdAt = 1_000L, archived = true)
        assertNull(TaskSignals.nextToScan(listOf(archived), emptySet(), 3, includeUnpinned = true))
    }
}