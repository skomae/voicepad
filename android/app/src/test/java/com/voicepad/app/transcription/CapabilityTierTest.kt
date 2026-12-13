package com.voicepad.app.transcription

import com.voicepad.capability.Engine
import com.voicepad.capability.SpeechEngines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app's side of the shared ladder: the mapping to and from `com.voicepad.capability.Engine`,
 * the static tier's numbers, and the speed verdict's wiring.
 *
 * These are the constants that used to be two copies of each other — the app's own ladder and
 * Universal's — so the point of most of them is that the app now asks the library and gets the
 * same answer, including the answers the app used to get wrong (Parakeet v3 → v2 dropping 24
 * European languages).
 */
class CapabilityTierTest {
    @Test
    fun `every model maps to a ladder rung and back`() {
        for (choice in EngineChoice.entries) {
            assertEquals(choice, EngineChoice.of(choice.capability))
        }
        assertEquals(EngineChoice.entries.size, Engine.entries.size)
        for (engine in Engine.entries) {
            assertEquals(engine, EngineChoice.of(engine).capability)
        }
    }

    @Test
    fun `the language tables are the library's`() {
        assertEquals(SpeechEngines.EUROPEAN_25, EngineChoice.PARAKEET_V3_LANGUAGES)
        for (choice in EngineChoice.entries) {
            for (language in listOf("en", "fr", "de", "zh", "yue", "ja", "ko", "sw")) {
                assertEquals(
                    "$choice / $language",
                    SpeechEngines.understands(choice.capability, language),
                    choice.understands(language),
                )
            }
        }
    }

    @Test
    fun `a step down keeps every language or does not happen`() {
        // French is one of the 24 languages Parakeet v2 does not read: v3 stays.
        assertNull(CapabilityDetector.lighterEngine(EngineChoice.PARAKEET_V3, setOf("fr")))
        assertNull(CapabilityDetector.lighterEngine(EngineChoice.PARAKEET_V3, setOf("en", "de")))
        // English alone is a step down v2 can carry.
        assertEquals(EngineChoice.PARAKEET_V2, CapabilityDetector.lighterEngine(EngineChoice.PARAKEET_V3, setOf("en")))
        // The auto model's Asian half survives in SenseVoice; its European half does not.
        assertEquals(
            EngineChoice.SENSE_VOICE,
            CapabilityDetector.lighterEngine(EngineChoice.AUTO_ASIAN, setOf("en", "zh")),
        )
        assertNull(CapabilityDetector.lighterEngine(EngineChoice.AUTO_ASIAN, setOf("en", "fr")))
        assertNull(CapabilityDetector.lighterEngine(EngineChoice.WHISPER_TURBO, setOf("de")))
        assertEquals(EngineChoice.WHISPER_BASE_EN, CapabilityDetector.lighterEngine(EngineChoice.WHISPER_SMALL_EN, setOf("en")))
    }

    @Test
    fun `the lightest rungs have nothing below them`() {
        for (choice in listOf(EngineChoice.PARAKEET_V2, EngineChoice.SENSE_VOICE, EngineChoice.WHISPER_BASE_EN, EngineChoice.WHISPER_TINY_EN)) {
            assertNull(choice.name, CapabilityDetector.lighterEngine(choice, setOf("en")))
        }
    }

    @Test
    fun `crash safety asks whether any rung exists, not whether one keeps the language`() {
        // The reason this is a separate question: a French speaker's v3 has no acceptable step
        // down, and the app must still hold it back after it crashed.
        for (choice in listOf(EngineChoice.PARAKEET_V3, EngineChoice.AUTO_ASIAN, EngineChoice.WHISPER_SMALL, EngineChoice.WHISPER_SMALL_EN, EngineChoice.WHISPER_TURBO)) {
            assertTrue(choice.name, CapabilityDetector.hasLighterRung(choice))
        }
        for (choice in listOf(EngineChoice.PARAKEET_V2, EngineChoice.SENSE_VOICE, EngineChoice.WHISPER_BASE_EN, EngineChoice.WHISPER_TINY_EN)) {
            assertFalse(choice.name, CapabilityDetector.hasLighterRung(choice))
        }
    }

    @Test
    fun `the tier is the shared gate with VoicePad's numbers`() {
        val abis = listOf("arm64-v8a")
        assertEquals(CapabilityTier.FULL, CapabilityDetector.detect(3_800_000_000L, 6, abis))
        assertEquals(CapabilityTier.LITE, CapabilityDetector.detect(3_799_999_999L, 6, abis))
        assertEquals(CapabilityTier.LITE, CapabilityDetector.detect(8_000_000_000L, 5, abis))
        assertEquals(CapabilityTier.LITE, CapabilityDetector.detect(8_000_000_000L, 8, listOf("armeabi-v7a")))
        // Unknown RAM does not decide on its own (the gate reads 0 as "not measured").
        assertEquals(CapabilityTier.FULL, CapabilityDetector.detect(0L, 8, abis))
        assertEquals(CapabilityTier.FULL, CapabilityDetector.detect(8_000_000_000L, 8, listOf("x86_64")))
    }

    @Test
    fun `the languages a step down must keep are the pinned one and what was heard`() {
        assertEquals(setOf("fr"), CapabilityDetector.spokenLanguages(pinned = "fr", heard = emptyList()))
        assertEquals(setOf("zh"), CapabilityDetector.spokenLanguages(pinned = null, heard = listOf("zh")))
        assertEquals(setOf("en", "zh"), CapabilityDetector.spokenLanguages(pinned = "en", heard = listOf("zh", "zh")))
        // Nothing known: the widest thing an unrefusable step down would have to keep.
        assertEquals(SpeechEngines.EUROPEAN_25, CapabilityDetector.spokenLanguages(pinned = null, heard = emptyList()))
        assertEquals(SpeechEngines.EUROPEAN_25, CapabilityDetector.spokenLanguages(pinned = " ", heard = emptyList()))
    }

    @Test
    fun `the switch message names both models`() {
        val notice = CapabilityDetector.switchNotice(EngineChoice.WHISPER_SMALL, EngineChoice.SENSE_VOICE)
        assertTrue(notice, notice.contains(EngineChoice.WHISPER_SMALL.shortName))
        assertTrue(notice, notice.contains(EngineChoice.SENSE_VOICE.shortName))
        assertTrue(notice, notice.contains("can't keep up"))
    }

    @Test
    fun `a step down is a question, and it says when the answer downloads`() {
        // Not on the phone yet: the question says so, with the size, before anything is fetched.
        val fetch = CapabilityDetector.stepDownOffer(EngineChoice.PARAKEET_V3, setOf("en"), isInstalled = { false })
        assertTrue(fetch != null)
        fetch ?: return
        assertEquals(EngineChoice.PARAKEET_V3, fetch.from)
        assertEquals(EngineChoice.PARAKEET_V2, fetch.to)
        assertTrue(fetch.downloads)
        assertTrue(fetch.prompt, fetch.prompt.startsWith("Can't keep up — switch to ${EngineChoice.PARAKEET_V2.shortName}?"))
        assertTrue(fetch.prompt, fetch.prompt.contains("downloads"))
        assertTrue(fetch.prompt, fetch.prompt.contains("${EngineChoice.PARAKEET_V2.sizeMb} MB"))
        assertTrue(fetch.prompt, fetch.prompt.contains("first"))

        // Already installed: the same question, and no download in it to worry about.
        val onPhone = CapabilityDetector.stepDownOffer(
            EngineChoice.PARAKEET_V3,
            setOf("en"),
            isInstalled = { it == EngineChoice.PARAKEET_V2 },
        )
        assertTrue(onPhone != null)
        onPhone ?: return
        assertFalse(onPhone.downloads)
        assertFalse(onPhone.prompt, onPhone.prompt.contains("download"))
        assertFalse(onPhone.prompt, onPhone.prompt.contains("MB"))
        assertTrue(onPhone.prompt, onPhone.prompt.contains("Already on this phone"))
    }

    @Test
    fun `no question when the step down would drop a language`() {
        // The same honesty as the ladder: nothing to ask about when nothing lighter keeps French.
        assertNull(CapabilityDetector.stepDownOffer(EngineChoice.PARAKEET_V3, setOf("fr"), { false }))
        // And nothing below the lightest rung.
        assertNull(CapabilityDetector.stepDownOffer(EngineChoice.SENSE_VOICE, setOf("en"), { false }))
    }

    @Test
    fun `the model does not change until the user says yes`() {
        val prompt = StepDownPrompt()
        val offer = CapabilityDetector.stepDownOffer(EngineChoice.PARAKEET_V3, setOf("en"), { false })!!
        assertTrue(prompt.ask(offer))
        // On screen, and nothing else: an un-answered offer is not a switch.
        assertEquals(offer, prompt.offer)
        // The same model is not asked about twice — not while the question is up...
        assertFalse(prompt.ask(offer))
        // ...and there is nothing to apply until it is answered.
        assertEquals(offer, prompt.accept())
        assertNull(prompt.offer)
        // A second yes has nothing left to switch: the answer is given once.
        assertNull(prompt.accept())
        assertFalse(prompt.ask(offer))
    }

    @Test
    fun `saying no keeps the model and does not ask again for it`() {
        val prompt = StepDownPrompt()
        val offer = CapabilityDetector.stepDownOffer(EngineChoice.PARAKEET_V3, setOf("en"), { false })!!
        prompt.ask(offer)
        prompt.decline()
        assertNull(prompt.offer)
        // Nothing to switch to: the model the phone has stays.
        assertNull(prompt.accept())
        // Not nagged: this model has had its answer.
        assertFalse(prompt.ask(offer))
        // A different model is a different question, asked afresh.
        prompt.reset()
        assertTrue(prompt.ask(offer))
    }

    @Test
    fun `three finished turns above one and a half times real time is too slow`() {
        val window = RtfWindow()
        // Two slow turns are not a slow phone.
        assertFalse(window.record(EngineChoice.PARAKEET_V3, 2.0))
        assertFalse(window.record(EngineChoice.PARAKEET_V3, 2.0))
        assertTrue(window.record(EngineChoice.PARAKEET_V3, 2.0))
        // At the threshold is not above it.
        val steady = RtfWindow()
        steady.record(EngineChoice.PARAKEET_V3, 1.5)
        steady.record(EngineChoice.PARAKEET_V3, 1.5)
        assertFalse(steady.record(EngineChoice.PARAKEET_V3, 1.5))
        // One slow turn among three fast ones drops the mean below the line.
        val mixed = RtfWindow()
        mixed.record(EngineChoice.PARAKEET_V3, 3.0)
        mixed.record(EngineChoice.PARAKEET_V3, 0.5)
        assertFalse(mixed.record(EngineChoice.PARAKEET_V3, 0.5))
    }

    @Test
    fun `a model is judged once, not every turn after`() {
        val window = RtfWindow()
        window.record(EngineChoice.SENSE_VOICE, 3.0)
        window.record(EngineChoice.SENSE_VOICE, 3.0)
        assertTrue(window.record(EngineChoice.SENSE_VOICE, 3.0))
        // Already the lightest rung: the caller can do nothing, so it must not be told
        // about it again on every sentence.
        assertFalse(window.record(EngineChoice.SENSE_VOICE, 3.0))
        assertFalse(window.record(EngineChoice.SENSE_VOICE, 3.0))
        // A fresh start after the user picks something: measured all over again.
        window.reset()
        window.record(EngineChoice.SENSE_VOICE, 3.0)
        window.record(EngineChoice.SENSE_VOICE, 3.0)
        assertTrue(window.record(EngineChoice.SENSE_VOICE, 3.0))
    }

    @Test
    fun `a different model starts with a clean window`() {
        val window = RtfWindow()
        window.record(EngineChoice.PARAKEET_V3, 3.0)
        window.record(EngineChoice.PARAKEET_V3, 3.0)
        // The step down: the next model's samples must not inherit the old one's slowness.
        assertFalse(window.record(EngineChoice.PARAKEET_V2, 0.2))
        assertFalse(window.record(EngineChoice.PARAKEET_V2, 0.2))
        assertFalse(window.record(EngineChoice.PARAKEET_V2, 0.2))
        // And the reset is the way out of a step down for a re-enabled model.
        window.reset()
        assertFalse(window.record(EngineChoice.PARAKEET_V3, 3.0))
    }
}
