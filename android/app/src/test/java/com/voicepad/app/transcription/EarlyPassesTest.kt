package com.voicepad.app.transcription

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarlyPassesTest {
    private val mutex = Mutex()
    private val passes = EarlyPasses(CoroutineScope(SupervisorJob() + Dispatchers.Default), mutex)

    private fun said(text: String): (AtomicBoolean) -> Transcript = { Transcript(text, "en") }

    /** Like the NPU: works until told to stop. */
    private val untilStopped: (AtomicBoolean) -> Transcript = { stop ->
        while (!stop.get()) Thread.sleep(1)
        throw CancellationException("stopped")
    }

    private suspend fun idle() = withTimeout(5_000) { mutex.withLock { } }

    @Test fun `a pass from the last pause is used when nothing was said since`() = runBlocking {
        assertTrue(passes.start("a", 100, said("hello")))
        val run = passes.take("a", 100)
        assertEquals("hello", run!!.result.await().text)
        assertNotNull(run.tookMs)
        idle()
        assertNull("taken once only", passes.take("a", 100))
    }

    @Test fun `a pass is never used once more was said`() = runBlocking {
        passes.start("a", 100, said("hello"))
        assertNull(passes.take("a", 200))
        assertNull("and it's forgotten", passes.take("a", 100))
    }

    @Test fun `a note with no known last speech gets no early text`() = runBlocking {
        passes.start("a", 100, said("hello"))
        assertNull(passes.take("a", null))
    }

    @Test fun `one pause starts one pass`() = runBlocking {
        val calls = AtomicInteger()
        repeat(3) { passes.start("a", 100) { calls.incrementAndGet(); Transcript("x", null) }; idle() }
        assertEquals(1, calls.get())
    }

    @Test fun `talking again stops the pass and frees the model`() = runBlocking {
        passes.start("a", 100, untilStopped)
        assertTrue(mutex.isLocked)
        passes.drop("a")
        idle()
        assertTrue(passes.start("a", 200, said("hello again")))
        assertEquals("hello again", passes.take("a", 200)!!.result.await().text)
    }

    @Test fun `a new pause waits its turn while the model is busy`() = runBlocking {
        val go = CountDownLatch(1)
        passes.start("a", 100) { go.await(); Transcript("old", null) }
        assertFalse(passes.start("a", 200, said("new")))
        assertNull(passes.take("a", 100))
        go.countDown()
        idle()
        assertTrue(passes.start("a", 200, said("new")))
    }

    @Test fun `a finished note takes the model from the next note's pass`() = runBlocking {
        passes.start("next", 100, untilStopped)
        passes.makeRoom(5_000)
        idle()
        assertFalse(passes.has("next", 100))
    }

    @Test fun `a note that ends while its own outdated pass is stopping waits for it`() = runBlocking {
        passes.start("a", 100) { stop ->
            while (!stop.get()) Thread.sleep(1)
            Thread.sleep(200)
            throw CancellationException("stopped")
        }
        assertNull("more was said since", passes.take("a", 200))
        assertTrue("still stopping", mutex.isLocked)
        passes.makeRoom(5_000)
        assertFalse(mutex.isLocked)
    }

    @Test fun `making room keeps a pass that's already done`() = runBlocking {
        passes.start("next", 100, said("ready"))
        idle()
        passes.makeRoom(5_000)
        assertEquals("ready", passes.take("next", 100)!!.result.await().text)
    }

    @Test fun `a failed pass gives the model back`() = runBlocking {
        passes.start("a", 100) { error("broken") }
        assertTrue(runCatching { passes.take("a", 100)!!.result.await() }.isFailure)
        idle()
    }
}
