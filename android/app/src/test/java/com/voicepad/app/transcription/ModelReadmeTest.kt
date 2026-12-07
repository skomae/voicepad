package com.voicepad.app.transcription

import org.junit.Assert.assertTrue
import org.junit.Test

class ModelReadmeTest {
    @Test
    fun `names every archive the app installs, with where it goes and where to get it`() {
        EngineChoice.entries.filter { it.kind != EngineChoice.Kind.AUTO }.forEach { choice ->
            assertTrue(choice.name, "models/${choice.archive}.tar.bz2" in ModelReadme.TEXT)
            assertTrue(choice.name, choice.downloadUrl in ModelReadme.TEXT)
        }
    }

    @Test
    fun `says to copy the archives in without unzipping them`() {
        assertTrue("Do NOT unzip" in ModelReadme.TEXT)
    }
}
