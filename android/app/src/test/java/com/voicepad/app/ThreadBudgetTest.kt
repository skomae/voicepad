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
}
