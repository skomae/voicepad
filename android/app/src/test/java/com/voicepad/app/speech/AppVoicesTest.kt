package com.voicepad.app.speech

import com.voicepad.speechoutput.defaultSystemLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** VoicePad's adapter onto the shared speech-output library (`com.voicepad.speechoutput`). */
class AppVoicesTest {

    @Test
    fun `local voices satisfy the shared spec and keep their cache ids`() {
        for (voice in LocalVoice.entries) {
            assertEquals(voice.name, voice.id)
            assertTrue(voice.displayName.isNotBlank())
            assertTrue(voice.languages.isNotEmpty())
        }
        // The shared cache key uses LocalVoiceSpec.id; keeping the enum name preserves cached WAVs.
        assertEquals("KITTEN_EN", LocalVoice.KITTEN_EN.id)
        assertEquals("MELO_ZH", LocalVoice.MELO_ZH.id)
    }

    /**
     * VoicePad is voice-centered: forLanguage returns the voice for a covered language even when
     * it isn't installed yet, so the library auto-downloads it. Uncovered languages stay null and
     * go to the phone voice — except Cantonese, which the phone's zh-HK voice speaks.
     */
    @Test
    fun `forLanguage maps local coverage and leaves the rest to the phone`() {
        assertEquals(LocalVoice.KITTEN_EN, LocalVoice.forLanguage("en"))
        assertEquals(LocalVoice.MELO_ZH, LocalVoice.forLanguage("zh"))
        assertNull(LocalVoice.forLanguage("yue"))
        assertNull(LocalVoice.forLanguage("ja"))
    }

    /** The shared per-language phone-voice check maps Cantonese to zh-HK and leaves others alone. */
    @Test
    fun `shared phone locale mapping is the one VoicePad uses`() {
        assertEquals("zh-HK", defaultSystemLocale("yue"))
        assertEquals("en", defaultSystemLocale("en"))
        assertEquals("zh", defaultSystemLocale("zh"))
        assertEquals("ja", defaultSystemLocale("ja"))
    }
}
