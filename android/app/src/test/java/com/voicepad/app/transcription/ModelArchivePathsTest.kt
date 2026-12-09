package com.voicepad.app.transcription

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How an archive name maps to its place in the user's model folder. */
class ModelArchivePathsTest {

    @Test
    fun `the unpacked model and the raw archive sit side by side`() {
        assertEquals(
            "models/vits-melo-tts-zh_en",
            ModelArchivePaths.directory(ModelArchivePaths.MODELS, "vits-melo-tts-zh_en"),
        )
        assertEquals(
            "models/vits-melo-tts-zh_en.tar.bz2",
            ModelArchivePaths.rawArchive(ModelArchivePaths.MODELS, "vits-melo-tts-zh_en"),
        )
        assertEquals(
            "voices/kitten-nano-en-v0_8-int8.tar.bz2",
            ModelArchivePaths.rawArchive(ModelArchivePaths.VOICES, "kitten-nano-en-v0_8-int8"),
        )
    }

    @Test
    fun `only a bare tar bz2 file name is a raw archive`() {
        assertTrue(ModelArchivePaths.isRawArchive("sherpa-onnx-whisper-turbo.tar.bz2"))
        assertFalse(ModelArchivePaths.isRawArchive("sherpa-onnx-whisper-turbo"))
        assertFalse(ModelArchivePaths.isRawArchive(".tar.bz2"))
        assertFalse(ModelArchivePaths.isRawArchive("models/sherpa-onnx-whisper-turbo.tar.bz2"))
        assertFalse(ModelArchivePaths.isRawArchive("sherpa-onnx-whisper-turbo.zip"))
    }

    @Test
    fun `an archive name round-trips through its raw file name`() {
        for (archive in listOf("sherpa-onnx-whisper-turbo", "vits-melo-tts-zh_en", "kitten-nano-en-v0_8-int8")) {
            val path = ModelArchivePaths.rawArchive(ModelArchivePaths.VOICES, archive)
            assertEquals(archive, ModelArchivePaths.archiveOf(path.substringAfterLast('/')))
        }
    }

    @Test
    fun `a name that is not a raw archive has no archive name`() {
        assertNull(ModelArchivePaths.archiveOf("tokens.txt"))
        assertNull(ModelArchivePaths.archiveOf("models/x.tar.bz2"))
    }
}
