package com.voicepad.app.conversation

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The read-aloud retry predicate: a genuine failure retries (up to MAX_SPEAK_ATTEMPTS), but a
 * line the shared player cancelled because stop()/say() dropped it must not come back.
 */
class SpeechRetryTest {

    @Test
    fun `a played line is not retried`() {
        assertFalse(ConversationController.shouldRetrySpeech(null))
    }

    @Test
    fun `a genuine failure is retried`() {
        assertTrue(ConversationController.shouldRetrySpeech(IllegalStateException("The phone's voice couldn't say that.")))
        assertTrue(ConversationController.shouldRetrySpeech(IOException("network dropped")))
    }

    @Test
    fun `a cancelled line is not retried`() {
        assertFalse(ConversationController.shouldRetrySpeech(CancellationException("speech stopped")))
    }

    @Test
    fun `the shared player's deferred outcomes map to the predicate`() {
        val cancelled = CompletableDeferred<Unit>().apply { cancel(CancellationException("speech stopped")) }
        val failed = CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException("couldn't say it")) }
        val played = CompletableDeferred<Unit>().apply { complete(Unit) }

        var cancelledCause: Throwable? = null
        cancelled.invokeOnCompletion { cancelledCause = it }
        assertFalse(ConversationController.shouldRetrySpeech(cancelledCause))

        var failedCause: Throwable? = null
        failed.invokeOnCompletion { failedCause = it }
        assertTrue(ConversationController.shouldRetrySpeech(failedCause))

        var playedCause: Throwable? = null
        played.invokeOnCompletion { playedCause = it }
        assertFalse(ConversationController.shouldRetrySpeech(playedCause))
    }
}
