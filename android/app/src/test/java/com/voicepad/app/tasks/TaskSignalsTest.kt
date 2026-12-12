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

    @Test fun aBreathIsNotATask() {
        // the shapes that filled the first five hours of swiping: real text, nothing to do
        assertFalse(TaskSignals.hasEnoughText("This is a test."))
        assertFalse(TaskSignals.hasEnoughText("Yeah."))
        assertFalse(TaskSignals.hasEnoughText("Mm-hmm."))
        assertFalse(TaskSignals.hasEnoughText("read me"))
        assertFalse(TaskSignals.hasEnoughText("..."))
        assertFalse(TaskSignals.hasEnoughText(""))
        assertNull(TaskSignals.nextToScan(listOf(note("breath", "Yeah.", createdAt = 2_000L)), emptySet(), 3, true))
    }

    @Test fun shortButRealNotesStillCount() {
        assertTrue(TaskSignals.hasEnoughText("Buy milk"))
        assertTrue(TaskSignals.hasEnoughText("买牛奶"))
        assertTrue(TaskSignals.hasEnoughText("Call mom"))
        assertEquals("buy", TaskSignals.nextToScan(
            listOf(note("yeah", "Yeah.", createdAt = 1_000L), note("buy", "Buy milk", createdAt = 500L)),
            emptySet(), 3, true)?.id)
    }

    @Test fun chineseCountsCharactersNotSpaces() {
        assertEquals(3, TaskSignals.contentUnits("买牛奶"))
        assertEquals(2, TaskSignals.contentUnits("好的"))
        assertTrue(TaskSignals.hasEnoughText("提醒我买牛奶"))
        assertFalse(TaskSignals.hasEnoughText("好"))
    }
    @Test fun aCommandPhraseSurvivesTheFloor() {
        // one content unit, but exactly the note this feature exists for
        assertTrue(TaskSignals.hasEnoughText("Appointment."))
        assertTrue(TaskSignals.hasEnoughText("Calendar"))
        assertTrue(TaskSignals.hasEnoughText("预约"))
        assertFalse(TaskSignals.hasEnoughText("Yeah."))
    }
    @Test fun aWordInsideAWordIsNotACue() {
        // this note made the 1.2B list Anger, Frustration and Disappointment as to-dos
        val note = "I go through phases of anger, Disappointment, frustration; they are all valid."
        assertFalse(TaskSignals.hasCommandPhrase(note))
        assertFalse(TaskSignals.hasStrongCue(note))
        // and the real thing still matches
        assertTrue(TaskSignals.hasStrongCue("Appointment with doctor Salil Gupta"))
    }

    @Test fun strongCuesOutrankContextWords() {
        val meeting = note("meeting", "the kickoff meeting was in March", createdAt = 3_000L)
        val reminder = note("remind", "Remind me to send the invoice", createdAt = 1_000L)
        assertEquals("remind", TaskSignals.nextToScan(listOf(meeting, reminder), emptySet(), 3, true)?.id)
        assertTrue(TaskSignals.hasStrongCue("提醒我买牛奶"))
        assertFalse(TaskSignals.hasStrongCue("the kickoff meeting was in March"))
    }
    @Test fun looseCuesWidenTheQueueWithoutClaimingTrust() {
        // a real instruction with no "remind me" and no "appointment" anywhere in it
        val errand = note("errand", "buy milk and pick up the parcel on Friday", createdAt = 1_000L)
        val chatter = note("chatter", "the kickoff meeting was interesting", createdAt = 3_000L)
        val nothing = note("nothing", "so anyway I was thinking about the garden", createdAt = 4_000L)
        assertTrue(TaskSignals.hasLooseCue(errand.currentText))
        assertFalse(TaskSignals.hasStrongCue(errand.currentText))
        // ordered ahead of a note with no signal at all, and behind one with context words
        assertEquals("errand", TaskSignals.nextToScan(listOf(nothing, errand), emptySet(), 3, true)?.id)
        assertEquals("chatter", TaskSignals.nextToScan(listOf(errand, chatter), emptySet(), 3, true)?.id)
    }

    @Test fun aLooseCueAlsoSurvivesTheFloor() {
        assertTrue(TaskSignals.hasEnoughText("Call."))
        assertFalse(TaskSignals.hasEnoughText("Hmm."))
    }
}
