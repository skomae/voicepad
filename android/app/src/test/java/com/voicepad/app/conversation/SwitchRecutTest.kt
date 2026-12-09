package com.voicepad.app.conversation

import kotlinx.coroutines.runBlocking
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfusableLanguagesTest {
    @Test fun spanishAndPortugueseAreSiblings() {
        assertTrue(ConfusableLanguages.siblings("es", "pt"))
        assertTrue(ConfusableLanguages.siblings("pt", "es"))
    }

    @Test fun serbianCroatianAndBosnianAreSiblings() {
        assertTrue(ConfusableLanguages.siblings("sr", "hr"))
        assertTrue(ConfusableLanguages.siblings("hr", "bs"))
        assertTrue(ConfusableLanguages.siblings("sr", "bs"))
    }

    @Test fun germanAndFrenchAreNot() {
        assertFalse(ConfusableLanguages.siblings("de", "fr"))
        assertFalse(ConfusableLanguages.siblings("en", "es"))
    }

    @Test fun aLanguageIsNotItsOwnSibling() {
        assertFalse(ConfusableLanguages.siblings("es", "es"))
    }
}

class SwitchRecutTest {
    private val sr = 16_000

    private fun tone(seconds: Float) =
        FloatArray((seconds * sr).toInt()) { sin(2 * PI * 220 * it / sr).toFloat() * 0.3f }

    private fun silence(seconds: Float) = FloatArray((seconds * sr).toInt())

    private fun union() = tone(1f) + silence(0.35f) + tone(1f)

    private fun recut(hearings: MutableList<SwitchRecut.Hearing>, pair: Pair<String, String> = "es" to "pt") =
        SwitchRecut(pair) { hearings.firstOrNull()?.also { hearings.removeAt(0) } }

    private val join = (1.15f * 16_000).toInt()

    @Test fun aConfusableNeighbourKeepsTheLanguageItHeard() = runBlocking {
        val split = recut(
            mutableListOf(
                SwitchRecut.Hearing("hoje eu me chamo", "pt"),
                SwitchRecut.Hearing("你好", "zh"),
            ),
            pair = "es" to "pt",
        ).split(union(), join = join, previousLanguage = "es", newLanguage = "zh", syllables = 2, newDurationSeconds = 1f)
        assertNotNull(split)
        assertEquals("pt", split!!.leftLanguage)
        assertEquals("zh", split.rightLanguage)
    }

    @Test fun aDistantLanguageDoesNotOverrideWhatWasAsked() = runBlocking {
        val split = recut(
            mutableListOf(
                SwitchRecut.Hearing("bonjour", "fr"),
                SwitchRecut.Hearing("hello", "en"),
            ),
            pair = "de" to "en",
        ).split(union(), join = 1_150 * 16, previousLanguage = "de", newLanguage = "en", syllables = 2, newDurationSeconds = 1f)
        assertNotNull(split)
        assertEquals("de", split!!.leftLanguage)
    }

    @Test fun aHalfInTheWrongScriptIsRefused() = runBlocking {
        val split = recut(
            mutableListOf(SwitchRecut.Hearing("hello there", "en"), SwitchRecut.Hearing("still english", "en")),
            pair = "en" to "zh",
        ).split(union(), join = join, previousLanguage = "en", newLanguage = "zh", syllables = 2, newDurationSeconds = 1f)
        assertEquals(null, split)
    }

    @Test fun twoHalvesInTheirOwnScriptsSplit() = runBlocking {
        val split = recut(
            mutableListOf(SwitchRecut.Hearing("see you tomorrow", "en"), SwitchRecut.Hearing("明天见", "zh")),
            pair = "en" to "zh",
        ).split(union(), join = join, previousLanguage = "en", newLanguage = "zh", syllables = 8, newDurationSeconds = 1f)
        assertNotNull(split)
        assertTrue(split!!.cut.toFloat() / sr in 0.9f..1.5f)
        assertEquals("明天见", split.rightText)
    }

    @Test fun emptyHalvesAreRefused() = runBlocking {
        val split = recut(
            mutableListOf(SwitchRecut.Hearing("", "es"), SwitchRecut.Hearing("hola", "es")),
        ).split(union(), join = join, previousLanguage = "es", newLanguage = "es", syllables = 2, newDurationSeconds = 1f)
        assertEquals(null, split)
    }
}
