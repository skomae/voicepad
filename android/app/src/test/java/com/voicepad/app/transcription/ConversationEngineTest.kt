package com.voicepad.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Conversation mode picks its own speech model: Whisper turbo reads Mandarin and
 * Cantonese badly, so those pairs go to SenseVoice however the notes model is set.
 */
class ConversationEngineTest {

    private val all = EngineChoice.entries.toSet()

    @Test
    fun `a Mandarin conversation never runs on Whisper turbo`() {
        assertEquals(
            EngineChoice.AUTO_ASIAN,
            EngineChoice.conversationFor("zh", "en", EngineChoice.WHISPER_TURBO, all),
        )
    }

    @Test
    fun `Cantonese and Japanese take the same path`() {
        assertEquals(EngineChoice.AUTO_ASIAN, EngineChoice.conversationFor("yue", "en", EngineChoice.WHISPER_TURBO, all))
        assertEquals(EngineChoice.AUTO_ASIAN, EngineChoice.conversationFor("ja", "en", EngineChoice.WHISPER_TURBO, all))
        assertEquals(EngineChoice.AUTO_ASIAN, EngineChoice.conversationFor("ko", "en", EngineChoice.WHISPER_TURBO, all))
    }

    @Test
    fun `SenseVoice alone is enough when Auto Asian is not installed`() {
        val installed = setOf(EngineChoice.SENSE_VOICE, EngineChoice.WHISPER_TURBO)
        assertEquals(
            EngineChoice.SENSE_VOICE,
            EngineChoice.conversationFor("zh", "en", EngineChoice.WHISPER_TURBO, installed),
        )
    }

    @Test
    fun `with nothing better installed the chosen model stays`() {
        val installed = setOf(EngineChoice.WHISPER_TURBO)
        assertEquals(
            EngineChoice.WHISPER_TURBO,
            EngineChoice.conversationFor("zh", "en", EngineChoice.WHISPER_TURBO, installed),
        )
    }

    @Test
    fun `a European pair leaves the chosen model alone`() {
        assertEquals(
            EngineChoice.WHISPER_TURBO,
            EngineChoice.conversationFor("fr", "en", EngineChoice.WHISPER_TURBO, all),
        )
        assertEquals(
            EngineChoice.PARAKEET_V3,
            EngineChoice.conversationFor("de", "en", EngineChoice.PARAKEET_V3, all),
        )
    }

    @Test
    fun `an English-only model moved to Chinese gets SenseVoice`() {
        assertEquals(
            EngineChoice.AUTO_ASIAN,
            EngineChoice.conversationFor("zh", "en", EngineChoice.PARAKEET_V2, all),
        )
    }

    @Test
    fun `a model already fitted for East Asian speech is kept`() {
        assertEquals(EngineChoice.SENSE_VOICE, EngineChoice.conversationFor("zh", "en", EngineChoice.SENSE_VOICE, all))
        assertEquals(EngineChoice.AUTO_ASIAN, EngineChoice.conversationFor("zh", "en", EngineChoice.AUTO_ASIAN, all))
    }

    @Test
    fun `Chinese to Japanese needs no English pipeline`() {
        assertEquals(
            EngineChoice.AUTO_ASIAN,
            EngineChoice.conversationFor("zh", "ja", EngineChoice.WHISPER_TURBO, all),
        )
    }
}
