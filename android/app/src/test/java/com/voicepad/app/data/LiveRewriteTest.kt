package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveRewriteTest {

    @Test
    fun `join puts one space between the parts`() {
        assertEquals("One. Two.", LiveRewrite.join("One.", "Two."))
    }

    @Test
    fun `join keeps an empty part out`() {
        assertEquals("Two.", LiveRewrite.join("", "Two."))
        assertEquals("One.", LiveRewrite.join("One.", ""))
        assertEquals("", LiveRewrite.join("", ""))
    }
}
