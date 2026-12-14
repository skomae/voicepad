package com.voicepad.app.llm

import com.voicepad.app.llm.LlmNpu.Phone
import com.voicepad.app.llm.LlmNpu.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmNpuTest {

    /** The Find N6 as measured: tested chip, NPU free, nothing turned off. */
    private val measuredPhone = Phone(npuSupported = true)

    @Test fun `only the models measured on the HTP may run there`() {
        val onNpu = LlmChoice.entries.filter { it.runsOnNpu }.map { it.name }
        assertEquals(listOf("LFM2_5_1_2B"), onNpu)
    }

    @Test fun `the 2B is measured but stays on the CPU until the HTP hand-off is fixed`() {
        // Its own bench is clean (25,593 op checks, byte-identical), but in the app its ~3 GiB
        // load stalls behind the final pass's HTP session: the app must not hang on it.
        val plan = LlmNpu.plan(LlmChoice.QWEN3_5_2B, measuredPhone)
        assertFalse(plan.onNpu)
        assertEquals(Why.NOT_MEASURED, plan.why)
    }

    @Test fun `gemma stays on the CPU although its ops all ran`() {
        // Op-clean, but its answers drift from the CPU's around token 28 — a different note, not a slower one.
        assertFalse(LlmChoice.GEMMA_3_1B.runsOnNpu)
        assertEquals(Why.NOT_MEASURED, LlmNpu.plan(LlmChoice.GEMMA_3_1B, measuredPhone).why)
        assertFalse(LlmNpu.plan(LlmChoice.GEMMA_3_1B, measuredPhone).onNpu)
    }

    @Test fun `a measured model goes to the NPU on a phone the gate allows`() {
        for (choice in LlmChoice.entries.filter { it.runsOnNpu }) {
            val plan = LlmNpu.plan(choice, measuredPhone)
            assertTrue("$choice on the NPU", plan.onNpu)
            assertEquals(Why.NPU, plan.why)
        }
    }

    @Test fun `an untested phone keeps even a measured model on the CPU`() {
        val plan = LlmNpu.plan(LlmChoice.LFM2_5_1_2B, Phone(npuSupported = false))
        assertFalse(plan.onNpu)
        assertEquals(Why.UNTESTED_PHONE, plan.why)
    }

    @Test fun `a gate that could not answer is a no`() {
        // The arch probe failed: nothing about this phone is known, so nothing is assumed.
        val plan = LlmNpu.plan(LlmChoice.LFM2_5_1_2B, Phone(npuSupported = null))
        assertFalse(plan.onNpu)
        assertEquals(Why.UNTESTED_PHONE, plan.why)
    }

    @Test fun `the user's answer to a crash prompt wins`() {
        val plan = LlmNpu.plan(LlmChoice.LFM2_5_1_2B, measuredPhone.copy(allowed = false))
        assertFalse(plan.onNpu)
        assertEquals(Why.TURNED_OFF, plan.why)
    }

    @Test fun `a phone with no measurements is never asked for one that has none`() {
        // Both refusals at once: the model's is reported, because it is the one that never changes.
        val plan = LlmNpu.plan(LlmChoice.QWEN_0_5B, Phone(npuSupported = false, allowed = false))
        assertEquals(Why.NOT_MEASURED, plan.why)
    }

    @Test fun `a slot still in use sends the model to the CPU`() {
        val plan = LlmNpu.plan(LlmChoice.LFM2_5_1_2B, measuredPhone.copy(free = false))
        assertFalse(plan.onNpu)
        assertEquals(Why.BUSY, plan.why)
    }

    @Test fun `the log line says where the model went and why`() {
        val phone = Phone(npuSupported = true)
        assertEquals(
            "LFM2.5 1.2B on the NPU (NPU, chip gate passed, allowed true, free true)",
            LlmNpu.describe(LlmChoice.LFM2_5_1_2B, phone, LlmNpu.plan(LlmChoice.LFM2_5_1_2B, phone)),
        )
        val failed = Phone(npuSupported = false)
        assertEquals(
            "LFM2.5 1.2B on the CPU (UNTESTED_PHONE, chip gate failed, allowed true, free true)",
            LlmNpu.describe(LlmChoice.LFM2_5_1_2B, failed, LlmNpu.plan(LlmChoice.LFM2_5_1_2B, failed)),
        )
    }
}
