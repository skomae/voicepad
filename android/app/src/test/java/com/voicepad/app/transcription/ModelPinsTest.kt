package com.voicepad.app.transcription

import com.voicepad.app.conversation.SpeakerEmbedder
import com.voicepad.app.llm.LlmChoice
import com.voicepad.app.speech.LocalVoice
import com.voicepad.models.MobileData
import com.voicepad.models.ModelSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPinsTest {
    private val speech = EngineChoice.entries.filter { it.kind != EngineChoice.Kind.AUTO }

    private val all: List<ModelSource> = speech.map { it.source } + Qwen3AsrEngine.SOURCE +
        Qwen3NpuEngine.FILES.map { it.source } + LlmChoice.entries.map { it.source } +
        LocalVoice.entries.map { it.source } + LocalVoice.ENGLISH_LEXICON + SpeakerEmbedder.SOURCE

    @Test
    fun `every download has its exact size, and a hash wherever one is published`() {
        all.forEach { source ->
            assertTrue(source.url, (source.bytes ?: 0) > 1_000_000)
            source.sha256?.let { assertTrue(source.url, Regex("[0-9a-f]{64}").matches(it)) }
        }
        val unhashed = all.filter { it.sha256 == null }.map { it.url.substringAfterLast('/') }
        assertEquals(6, unhashed.size)
        assertTrue(unhashed.all { "whisper" in it || "melo" in it })
        assertEquals(all.size, all.map { it.url }.toSet().size)
    }

    @Test
    fun `Hugging Face links name the commit their hash belongs to`() {
        val links = all.filter { "huggingface.co" in it.url }
        assertEquals(LlmChoice.entries.size + Qwen3NpuEngine.FILES.size, links.size)
        links.forEach { assertTrue(it.url, Regex(".*/resolve/[0-9a-f]{40}/[^/]+").matches(it.url)) }
    }

    @Test
    fun `sizes shown are about the real ones`() {
        speech.forEach { assertEquals(it.name, it.source.bytes!! / 1e6, it.sizeMb.toDouble(), it.sizeMb * 0.02) }
        assertEquals(Qwen3NpuEngine.FILES.sumOf { it.source.bytes!! } / 1e6, Qwen3NpuEngine.SIZE_MB.toDouble(), 1.0)
    }

    @Test
    fun `finds the hash of a file by its place in the app's storage`() {
        assertEquals(LlmChoice.QWEN_0_5B.sha256, ModelDownloads.sha256("llm/${LlmChoice.QWEN_0_5B.fileName}"))
        Qwen3NpuEngine.FILES.forEach { assertEquals(it.source.sha256, ModelDownloads.sha256("models/${Qwen3NpuEngine.ARCHIVE}/${it.name}")) }
        // Where installs and the model folder's copies go: a damaged copy must be found there.
        assertEquals(ModelArchivePaths.directory(ModelArchivePaths.MODELS, Qwen3NpuEngine.ARCHIVE), Qwen3NpuEngine.MODEL.path)
        assertEquals(SpeakerEmbedder.SOURCE.sha256, ModelDownloads.sha256("models/speaker/campplus_zh_en.onnx"))
        assertNull(ModelDownloads.sha256("models/${EngineChoice.PARAKEET_V3.archive}/tokens.txt"))
    }

    @Test
    fun `the downloader's own files are never copied to the model folder`() {
        listOf("m.gguf.part", "m.gguf.part.from", "m.gguf.checked", "m.gguf.unchecked", "m.gguf.restore.part")
            .forEach { assertTrue(it, ModelDownloads.isNote(it)) }
        listOf("m.gguf", "tokens.txt", ".complete").forEach { assertFalse(it, ModelDownloads.isNote(it)) }
    }

    @Test
    fun `the saved mobile data setting still reads`() {
        assertEquals(
            listOf("ASK" to "Ask first", "ALWAYS" to "Always download", "WIFI_ONLY" to "Wait for Wi-Fi"),
            listOf("ASK", "ALWAYS", "WIFI_ONLY").map { it to MobileData.valueOf(it).label },
        )
    }
}
