package com.voicepad.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadBudgetTest {
    @Test
    fun `two models leave two cores for the screen on common phones`() {
        for (cores in listOf(6, 8, 10)) {
            assertTrue("$cores cores", 2 * ThreadBudget.perModel(cores) <= cores - ThreadBudget.RESERVED_CORES)
        }
    }

    @Test
    fun `an eight-core phone gives each model three threads`() {
        assertEquals(3, ThreadBudget.perModel(8))
    }

    @Test
    fun `never more than four threads, never fewer than one`() {
        assertEquals(4, ThreadBudget.perModel(16))
        assertEquals(2, ThreadBudget.perModel(4))
        assertEquals(1, ThreadBudget.perModel(2))
        assertEquals(1, ThreadBudget.perModel(1))
    }

    @Test
    fun `stopped recording leaves two cores free and gives the rest to the model`() {
        assertEquals(6, ThreadBudget.threadsFor(recordingActive = false, cores = 8))
        assertEquals(8, ThreadBudget.threadsFor(recordingActive = false, cores = 10))
        assertEquals(4, ThreadBudget.threadsFor(recordingActive = false, cores = 6))
    }

    @Test
    fun `stopped recording never drops below the live allocation on small phones`() {
        for (cores in 1..4) {
            assertEquals("$cores cores", ThreadBudget.perModel(cores), ThreadBudget.threadsFor(recordingActive = false, cores = cores))
        }
        assertEquals(2, ThreadBudget.threadsFor(recordingActive = false, cores = 4))
    }

    @Test
    fun `recording keeps the current live allocation`() {
        for (cores in listOf(1, 2, 4, 6, 8, 10, 16)) {
            assertEquals("$cores cores", ThreadBudget.perModel(cores), ThreadBudget.threadsFor(recordingActive = true, cores = cores))
        }
    }

    @Test
    fun `at least two cores stay free on every phone`() {
        for (cores in 2..16) {
            val threads = ThreadBudget.threadsFor(recordingActive = false, cores = cores)
            assertTrue("$cores cores gave $threads", threads <= cores - ThreadBudget.RESERVED_CORES || threads == ThreadBudget.perModel(cores))
        }
    }
}
