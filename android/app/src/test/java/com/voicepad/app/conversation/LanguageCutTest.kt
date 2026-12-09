package com.voicepad.app.conversation

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageCutTest {
    private val sr = 16_000

    private fun tone(seconds: Float, amplitude: Float = 0.3f): FloatArray =
        FloatArray((seconds * sr).toInt()) { sin(2 * PI * 220 * it / sr).toFloat() * amplitude }

    private fun silence(seconds: Float) = FloatArray((seconds * sr).toInt())

    @Test fun cutsInTheSilenceBetweenTwoPhrases() {
        val audio = tone(1f) + silence(0.4f) + tone(1f)
        val cut = LanguageCut.find(audio, 0.5f)
        assertTrue(cut != null && cut.quiet)
        val at = cut!!.index.toFloat() / sr
        assertTrue("cut at $at", at in 0.95f..1.45f)
    }

    @Test fun findsASilenceAwayFromTheGuess() {
        // The guess points too early; the real pause is at 1.5 s.
        val audio = tone(1.5f) + silence(0.3f) + tone(1f)
        val cut = LanguageCut.find(audio, 0.55f)
        val at = cut!!.index.toFloat() / sr
        assertTrue("cut at $at", at in 1.45f..1.85f)
    }

    @Test fun withoutAPauseItStillReturnsAPlausibleCut() {
        val audio = tone(2f)
        val cut = LanguageCut.find(audio, 0.5f)
        assertTrue(cut != null)
        val at = cut!!.index.toFloat() / sr
        assertTrue("cut at $at", at in 0.7f..1.3f)
    }

    @Test fun tooShortToCut() {
        assertEquals(null, LanguageCut.find(tone(0.02f), 0.5f))
    }

    @Test fun syllablesCountVowelGroupsAndIdeographs() {
        assertEquals(2, LanguageCut.syllables("hello"))
        assertEquals(2, LanguageCut.syllables("中文"))
        assertEquals(2, LanguageCut.syllables("Привет"))
        assertEquals(4, LanguageCut.syllables("konnichiwa"))
        assertEquals(1, LanguageCut.syllables(""))
    }
}
