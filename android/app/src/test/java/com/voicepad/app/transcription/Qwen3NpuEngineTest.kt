package com.voicepad.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Qwen3NpuEngineTest {
    @Test
    fun npuAllowsLongerNotes() {
        assertEquals("long note", FinalPassCheck.skip(35.0, 60))
        assertNull(FinalPassCheck.skip(35.0, 60, Qwen3NpuEngine.MAX_SECONDS))
        assertEquals("long note", FinalPassCheck.skip(51.0, 60, Qwen3NpuEngine.MAX_SECONDS))
    }
}
