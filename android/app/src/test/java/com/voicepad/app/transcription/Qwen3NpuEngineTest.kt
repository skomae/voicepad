package com.voicepad.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Qwen3NpuEngineTest {
    @Test
    fun splitsLanguageAndText() {
        val en = Qwen3NpuEngine.parse("language English<asr_text>Can you move the meeting?")
        assertEquals("Can you move the meeting?", en.text)
        assertEquals("en", en.language)
        val zh = Qwen3NpuEngine.parse("language Chinese<asr_text>我明天下午三点要去医院。")
        assertEquals("我明天下午三点要去医院。", zh.text)
        assertEquals("zh", zh.language)
        assertEquals("yue", Qwen3NpuEngine.parse("language Cantonese<asr_text>你好").language)
    }

    @Test
    fun silenceAndMixturesHaveNoLanguage() {
        val silence = Qwen3NpuEngine.parse("language None<asr_text>")
        assertEquals("", silence.text)
        assertNull(silence.language)
        assertEquals("", Qwen3NpuEngine.parse("language None").text)
        assertNull(Qwen3NpuEngine.parse("language Chinese,English<asr_text>我们用 Google Docs 吧").language)
    }

    @Test
    fun onlyTheTestedChipAndNpu() {
        assertTrue(NpuGate.allows("SM8850", 81))
        assertTrue(NpuGate.allows("SM8850-AC", 81))
        assertFalse(NpuGate.allows("SM8850", -1))
        assertFalse(NpuGate.allows("SM8850", 79))
        assertFalse(NpuGate.allows("SM8750", 81))
        assertFalse(NpuGate.allows("SM8250", 68))
        assertFalse(NpuGate.allows(null, 81))
    }

    @Test
    fun npuAllowsLongerNotes() {
        assertEquals("long note", FinalPassCheck.skip(35.0, 60))
        assertNull(FinalPassCheck.skip(35.0, 60, Qwen3NpuEngine.MAX_SECONDS))
        assertEquals("long note", FinalPassCheck.skip(51.0, 60, Qwen3NpuEngine.MAX_SECONDS))
    }
}
