package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TranslationFocusTest {
    private val filler = (1..20).joinToString(" ") { "word$it" }
    private val tail = (21..40).joinToString(" ") { "word$it" }

    @Test
    fun `one foreign word in a long transcript gives one short spot`() {
        val original = "$filler we went to the 市场 to buy some fruit. $tail"
        val english = "$filler We went to the market to buy some fruit $tail"
        val spots = TranslationFocus.spots(original, english)!!
        assertEquals(1, spots.size)
        val s = spots[0]
        assertEquals("…went to the 市场 to buy some…", s.original)
        assertEquals("市场", s.original.substring(s.originalFocus))
        assertEquals("…went to the market to buy some…", s.english)
        assertEquals("market", s.english.substring(s.englishFocus))
    }

    @Test
    fun `short transcripts are left alone`() {
        assertNull(TranslationFocus.spots("we went to the 市场", "we went to the market"))
    }

    @Test
    fun `a mostly foreign transcript keeps the full translation`() {
        val original = (1..50).joinToString(" ") { "palabra$it" }
        val english = (1..50).joinToString(" ") { "word$it" }
        assertNull(TranslationFocus.spots(original, english))
    }

    @Test
    fun `nearby changes share a spot and distant ones get their own`() {
        val words = (1..60).map { "w$it" }
        val original = words.toMutableList().apply { this[10] = "uno"; this[12] = "dos"; this[45] = "tres" }.joinToString(" ")
        val english = words.toMutableList().apply { this[10] = "one"; this[12] = "two"; this[45] = "three" }.joinToString(" ")
        val spots = TranslationFocus.spots(original, english)!!
        assertEquals(2, spots.size)
        assertEquals("…w8 w9 w10 uno w12 dos w14 w15 w16…", spots[0].original)
        assertEquals("…w43 w44 w45 tres w47 w48 w49…", spots[1].original)
        assertEquals("…w43 w44 w45 three w47 w48 w49…", spots[1].english)
    }

    @Test
    fun `a change at the very start has no leading ellipsis`() {
        val original = "Hola " + (1..45).joinToString(" ") { "w$it" }
        val english = "Hello " + (1..45).joinToString(" ") { "w$it" }
        val s = TranslationFocus.spots(original, english)!!.single()
        assertEquals("Hola w1 w2 w3…", s.original)
        assertEquals("Hello", s.english.substring(s.englishFocus))
    }
}
