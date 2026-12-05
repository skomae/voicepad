package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptGuardTest {
    private fun words(n: Int) = (1..n).joinToString(" ") { "w$it" }

    @Test
    fun `a runaway transcript keeps only what the audio could hold`() {
        val kept = TranscriptGuard.clean(words(200), seconds = 5.0)
        assertEquals(TranscriptGuard.maxWords(5.0), kept.split(" ").size)
        assertTrue("kept the plausible head", kept.startsWith("w1 w2 w3"))
    }

    @Test
    fun `a phrase repeated back to back is kept once`() {
        val phrase = "the cat sat on the mat"
        val text = List(4) { phrase }.joinToString(" ")
        assertEquals(phrase, TranscriptGuard.clean(text, seconds = 60.0))
    }

    @Test
    fun `a loop with real words after it keeps them`() {
        val text = "this is a test this is a test this is a test and then it stopped"
        assertEquals("this is a test and then it stopped", TranscriptGuard.clean(text, seconds = 60.0))
    }

    @Test
    fun `real repetition is left alone`() {
        val text = "no no no, I said no"
        assertEquals(text, TranscriptGuard.clean(text, seconds = 3.0))
    }

    @Test
    fun `a three-word phrase repeated is speech, not a loop`() {
        val text = "thank you very thank you very thank you very"
        assertEquals(text, TranscriptGuard.clean(text, seconds = 10.0))
    }

    @Test
    fun `a short fast utterance is not cut`() {
        val text = "one two three four five six seven eight"
        assertEquals(text, TranscriptGuard.clean(text, seconds = 1.0))
    }

    @Test
    fun `a normal transcript comes back byte for byte`() {
        val text = "First line.\nSecond line, with  double  spaces."
        assertEquals(text, TranscriptGuard.clean(text, seconds = 10.0))
    }

    @Test
    fun `text without spaces is never counted`() {
        val text = "今天天气很好我们去公园散步吧".repeat(4)
        assertEquals(text, TranscriptGuard.clean(text, seconds = 2.0))
    }

    @Test
    fun `blank stays blank`() {
        assertEquals("", TranscriptGuard.clean("", seconds = 3.0))
        assertEquals("  \n ", TranscriptGuard.clean("  \n ", seconds = 3.0))
    }
}
