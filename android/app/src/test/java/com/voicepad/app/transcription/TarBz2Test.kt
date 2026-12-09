package com.voicepad.app.transcription

import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The one unpacker behind a download, a bundled asset and a side-loaded
 * `.tar.bz2`: it must name files the way the app looks for them, keep only
 * what the caller wants, and never write outside its target.
 */
class TarBz2Test {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("tarbz2").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun archive(vararg entries: Pair<String, String>): File {
        val file = File(dir, "test.tar.bz2")
        TarArchiveOutputStream(BZip2CompressorOutputStream(file.outputStream())).use { tar ->
            for ((name, text) in entries) {
                val bytes = text.toByteArray()
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = bytes.size.toLong() })
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
        return file
    }

    @Test
    fun `keeps the files the caller wants, named below the archive's top folder`() = runBlocking {
        val target = File(dir, "model").apply { mkdirs() }
        val file = archive(
            "sherpa-onnx-voice/tokens.txt" to "tokens",
            "sherpa-onnx-voice/model.int8.onnx" to "onnx",
            "sherpa-onnx-voice/README.md" to "not wanted",
        )
        file.inputStream().use { TarBz2.unpack(it, target, { path -> path.endsWith(".txt") || path.endsWith(".int8.onnx") }) }

        assertEquals("tokens", File(target, "tokens.txt").readText())
        assertEquals("onnx", File(target, "model.int8.onnx").readText())
        assertFalse(File(target, "README.md").exists())
    }

    @Test
    fun `keeps the folders inside an archive that need them`() = runBlocking {
        val target = File(dir, "voice").apply { mkdirs() }
        val file = archive(
            "vits-melo-tts-zh_en/tokens.txt" to "tokens",
            "vits-melo-tts-zh_en/dict/zh.phone" to "phones",
        )
        file.inputStream().use { TarBz2.unpack(it, target, { path -> path.startsWith("dict/") || path == "tokens.txt" }) }

        assertEquals("phones", File(target, "dict/zh.phone").readText())
        assertTrue(File(target, "tokens.txt").exists())
    }

    @Test
    fun `never writes outside the target folder`() = runBlocking {
        val target = File(dir, "safe").apply { mkdirs() }
        val file = archive(
            "../escaped.txt" to "no",
            "top/tokens.txt" to "yes",
        )
        file.inputStream().use { TarBz2.unpack(it, target, { true }) }

        assertFalse(File(dir, "escaped.txt").exists())
        assertEquals("yes", File(target, "tokens.txt").readText())
    }
}
