package com.voicepad.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenLanguageEffectTest {
    @Test
    fun `a language the model can't hear suggests one that can`() {
        val e = SpokenLanguageEffect.of(SpokenLanguage.MANDARIN, EngineChoice.PARAKEET_V3)
        assertFalse(e.fits)
        assertEquals(EngineChoice.AUTO_ASIAN, e.suggestion)
        assertTrue(e.text.contains("Mandarin"))
        assertEquals(EngineChoice.AUTO_ASIAN, SpokenLanguageEffect.of(SpokenLanguage.KOREAN, EngineChoice.WHISPER_TINY_EN).suggestion)
    }

    @Test
    fun `pinning with the Asian auto model says which half is used`() {
        val zh = SpokenLanguageEffect.of(SpokenLanguage.MANDARIN, EngineChoice.AUTO_ASIAN)
        assertTrue(zh.fits)
        assertTrue(zh.text.startsWith("Every sentence goes to SenseVoice"))
        assertTrue(SpokenLanguageEffect.of(SpokenLanguage.ENGLISH, EngineChoice.AUTO_ASIAN).text.contains("Parakeet"))
    }

    @Test
    fun `models without a language setting say nothing changes`() {
        val e = SpokenLanguageEffect.of(SpokenLanguage.ENGLISH, EngineChoice.PARAKEET_V2)
        assertTrue(e.fits)
        assertTrue(e.text.contains("nothing changes"))
    }

    @Test
    fun `auto explains how each model decides`() {
        assertTrue(SpokenLanguageEffect.of(SpokenLanguage.AUTO, EngineChoice.AUTO_ASIAN).text.contains("SenseVoice"))
        assertTrue(SpokenLanguageEffect.of(SpokenLanguage.AUTO, EngineChoice.WHISPER_TINY_EN).text.contains("only understands English"))
    }
}
