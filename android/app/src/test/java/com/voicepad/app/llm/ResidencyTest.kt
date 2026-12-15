package com.voicepad.app.llm

import com.voicepad.app.llm.Residency.Loaded
import com.voicepad.app.llm.Residency.Move
import com.voicepad.app.llm.Residency.Where
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResidencyTest {

    /** A fresh app on the main page: the speech models are up, the note model is not. */
    private val speechOnly = Loaded(speech = true, finalPass = true)

    private val onPinned = Where(pinnedPage = true, llmEnabled = true)
    private val onMainPage = Where(pinnedPage = false, llmEnabled = true)

    @Test fun `the pinned page with the model on is the only place it may be hot`() {
        assertTrue(Residency.wantsLlm(onPinned))
        assertFalse(Residency.wantsLlm(onMainPage))
        assertFalse(Residency.wantsLlm(Where(pinnedPage = true, llmEnabled = false)))
        assertFalse(Residency.wantsLlm(Where()))
    }

    @Test fun `opening the pinned page loads the model and frees the speech models`() {
        assertEquals(
            Move(loadLlm = true, unloadSpeech = true, unloadFinalPass = true),
            Residency.move(onPinned, speechOnly),
        )
    }

    @Test fun `nothing is freed when the model may not be hot`() {
        // The model is turned off: the page has nothing to do with the models in memory.
        assertEquals(Move(), Residency.move(Where(pinnedPage = true), speechOnly))
        assertEquals(Move(), Residency.move(onMainPage, speechOnly))
    }

    @Test fun `the speech models stay while the microphone is in use`() {
        val move = Residency.move(onPinned.copy(micBusy = true), speechOnly)
        assertTrue("the model still goes hot", move.loadLlm)
        assertFalse("a recording keeps its model", move.unloadSpeech)
        assertEquals(Move(loadLlm = true), move)
    }

    @Test fun `leaving the page releases the model and loads the speech models back`() {
        assertEquals(
            Move(releaseLlm = true, loadSpeech = true, loadFinalPass = true),
            Residency.move(onMainPage, Loaded(llm = true)),
        )
    }

    @Test fun `leaving the page with nothing loaded still puts the speech models back`() {
        assertEquals(Move(loadSpeech = true, loadFinalPass = true), Residency.move(onMainPage, Loaded()))
    }

    @Test fun `turning the model off on the page frees it and restores the speech models`() {
        val move = Residency.move(Where(pinnedPage = true, llmEnabled = false), Loaded(llm = true))
        assertEquals(Move(releaseLlm = true, loadSpeech = true, loadFinalPass = true), move)
    }

    @Test fun `already hot on the page means no work`() {
        assertEquals(Move(), Residency.move(onPinned, Loaded(llm = true)))
    }

    @Test fun `the speech models are let go as soon as the model is hot beside them`() {
        assertEquals(
            Move(unloadSpeech = true, unloadFinalPass = true),
            Residency.move(onPinned, Loaded(llm = true, speech = true, finalPass = true)),
        )
    }

    @Test fun `a model still loading is not loaded twice, but leaving cancels it`() {
        assertEquals(Move(), Residency.move(onPinned, Loaded(llmLoading = true, speech = false)))
        assertEquals(
            Move(releaseLlm = true, loadSpeech = true, loadFinalPass = true),
            Residency.move(onMainPage, Loaded(llmLoading = true)),
        )
    }

    @Test fun `a model still loading is not loaded twice over the speech models`() {
        assertEquals(
            Move(unloadSpeech = true, unloadFinalPass = true),
            Residency.move(onPinned, Loaded(llmLoading = true, speech = true, finalPass = true)),
        )
    }

    @Test fun `the final pass is left alone while it reads a note`() {
        val move = Residency.move(onPinned, Loaded(speech = true, finalPass = true, finalPassBusy = true))
        assertTrue(move.unloadSpeech)
        assertFalse("never released under a running decode", move.unloadFinalPass)
    }

    @Test fun `the final pass is not loaded twice, nor loaded behind a running pass`() {
        val speechUp = Loaded(speech = true)
        assertEquals(Move(), Residency.move(onMainPage, speechUp.copy(finalPass = true)))
        assertFalse(Residency.move(onMainPage, speechUp.copy(finalPassBusy = true)).loadFinalPass)
    }

    @Test fun `a speech model already loading is not loaded twice`() {
        assertEquals(Move(), Residency.move(onMainPage, Loaded(speechLoading = true, finalPass = true)))
    }

    @Test fun `automatic work runs only where the model may be hot`() {
        assertTrue(Residency.allowsAutomaticWork(onPinned))
        assertFalse(Residency.allowsAutomaticWork(onMainPage))
        assertFalse(Residency.allowsAutomaticWork(Where(pinnedPage = true)))
    }

    @Test fun `behind another app nothing stays hot, and nothing loads`() {
        val behindOnPinnedPage = Where(pinnedPage = true, appInFront = false, llmEnabled = true)
        // The page is still "open" but the user is not looking at it: the model goes.
        assertEquals(Move(releaseLlm = true), Residency.move(behindOnPinnedPage, Loaded(llm = true)))
        // And the speech models are not loaded behind another app just to be idle there.
        assertEquals(Move(), Residency.move(behindOnPinnedPage, Loaded()))
        assertFalse(Residency.wantsLlm(behindOnPinnedPage))
    }

    @Test fun `a recording in the background still gets its models`() {
        val behind = Where(appInFront = false, micBusy = true)
        assertEquals(Move(loadSpeech = true, loadFinalPass = true), Residency.move(behind, Loaded()))
    }

    @Test fun `closing the page releases only the note model`() {
        // The speech models are already up, so leaving the page has nothing to load.
        val leave = Residency.move(onMainPage, Loaded(llm = true, speech = true, finalPass = true))
        assertEquals(Move(releaseLlm = true), leave)
    }

    @Test fun `no combination unloads the speech models while the microphone is busy`() {
        for (pinned in listOf(false, true)) {
            for (enabled in listOf(false, true)) {
                for (llm in listOf(false, true)) {
                    for (speech in listOf(false, true)) {
                        for (final in listOf(false, true)) {
                            val where = Where(pinnedPage = pinned, llmEnabled = enabled, micBusy = true)
                            val move = Residency.move(where, Loaded(llm = llm, speech = speech, finalPass = final))
                            assertFalse("$where released the speech model", move.unloadSpeech)
                            assertFalse("$where released the final pass", move.unloadFinalPass)
                        }
                    }
                }
            }
        }
    }

    @Test fun `no combination leaves the model hot off the pinned page`() {
        for (pinned in listOf(false, true)) {
            for (enabled in listOf(false, true)) {
                for (busy in listOf(false, true)) {
                    for (llm in listOf(false, true)) {
                        val where = Where(pinnedPage = pinned, llmEnabled = enabled, micBusy = busy)
                        val move = Residency.move(where, Loaded(llm = llm))
                        if (llm && !Residency.wantsLlm(where)) {
                            assertTrue("$where kept the model", move.releaseLlm)
                            assertFalse("$where loaded the model", move.loadLlm)
                        }
                    }
                }
            }
        }
    }
}
