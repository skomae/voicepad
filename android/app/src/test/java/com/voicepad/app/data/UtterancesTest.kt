package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules a classifier's input depends on. The fragmentation numbers come from the
 * user's own notes (29% of naive sentences are <=3 words; merging removes 41% of them).
 */
class UtterancesTest {

    @Test
    fun `pause-heavy periods become one utterance`() {
        val text = "Like. This. But. We don't. Want it to. Affect the way we classify."
        val units = Utterances.segment(text)
        assertEquals(1, units.size)
        assertTrue(units[0].text.contains("Affect the way we classify"))
    }

    @Test
    fun `a real sentence boundary survives`() {
        val text = "Remind me to get toothpaste. The meeting is on Tuesday at four and we need " +
            "to bring the quarterly report to the room upstairs."
        val units = Utterances.segment(text)
        assertEquals(2, units.size)
        assertTrue(units[0].text.startsWith("Remind me to get toothpaste"))
    }

    @Test
    fun `a trailing conjunction joins the next sentence`() {
        val units = Utterances.segment("I need to buy milk and. Bread on the way home tomorrow morning.")
        assertEquals(1, units.size)
    }

    @Test
    fun `speaker turns never merge into each other`() {
        val text = "Speaker 1: Yes, baby. Oh, I should be buying some more. Remind me tomorrow to buy\n\n" +
            "Speaker 2: String cheese."
        val units = Utterances.segment(text)
        // nothing a classifier reads may mix two speakers
        assertFalse(units.any { it.text.contains("Speaker 1") && it.text.contains("Speaker 2") })
        assertTrue(units.any { it.text.contains("Speaker 2") })
        assertTrue(units.first().text.startsWith("Speaker 1:"))
    }

    @Test
    fun `fillers do not make a fragment long enough`() {
        val units = Utterances.segment("Um. Uh. Like. So. Yeah. Okay. Then call the dentist about the filling.")
        assertEquals(1, units.size)
        assertTrue(units[0].text.endsWith("call the dentist about the filling."))
    }

    @Test
    fun `nothing grows past the cap`() {
        val long = (1..40).joinToString(". ") { "word$it" } + "."
        assertTrue(Utterances.segment(long).all { it.words <= Utterances.MAX_WORDS })
    }

    @Test
    fun `classifier text has no punctuation left`() {
        val folded = Utterances.forClassifier("Like. This. But. We don't — want it to!")
        assertEquals("like this but we don t want it to", folded)
        assertFalse(folded.any { it == '.' || it == '!' })
    }

    @Test
    fun `chinese punctuation splits and merges the same way`() {
        val units = Utterances.segment("先把电脑换一个密码。然后。再提醒我买牛奶。")
        assertTrue(units.isNotEmpty())
        assertTrue(units.joinToString(" ") { it.text }.contains("先把电脑换一个密码"))
    }

    @Test
    fun `spans point back into the original text`() {
        val text = "Remind me to get toothpaste. Then call the dentist about the filling tomorrow."
        for (u in Utterances.segment(text)) {
            assertEquals(u.text, text.substring(u.start, u.end).trim())
        }
    }

    @Test
    fun `a note made only of stops yields nothing`() {
        assertTrue(Utterances.segment("... !!! 。。。").isEmpty())
    }
}
