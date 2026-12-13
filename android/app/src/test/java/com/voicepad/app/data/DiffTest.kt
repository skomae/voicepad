package com.voicepad.app.data

import org.junit.Assert.*
import org.junit.Test

class DiffTest {

    /** The rewrite: everything except the removed words, in reading order. */
    private fun rewritten(spans: List<DiffSpan>): String =
        spans.joinToString("") { when (it) {
            is DiffSpan.Unchanged -> it.text
            is DiffSpan.Added -> it.text
            is DiffSpan.Removed -> ""
        } }

    /** The original: everything except the added words, in reading order. */
    private fun original(spans: List<DiffSpan>): String =
        spans.joinToString("") { when (it) {
            is DiffSpan.Unchanged -> it.text
            is DiffSpan.Removed -> it.text
            is DiffSpan.Added -> ""
        } }

    @Test
    fun `identical strings are a single unchanged span`() {
        assertEquals(listOf(DiffSpan.Unchanged("same text")), TextDiff.diff("same text", "same text"))
    }

    @Test
    fun `pure removal marks the removed words`() {
        val spans = TextDiff.diff("um so I think", "so I think")
        val removed = spans.filterIsInstance<DiffSpan.Removed>().map { it.text }
        assertEquals(listOf("um "), removed)
        assertEquals("um so I think", original(spans))
        assertEquals("so I think", rewritten(spans))
    }

    @Test
    fun `pure addition marks the added words`() {
        val spans = TextDiff.diff("so I think", "well so I think")
        val added = spans.filterIsInstance<DiffSpan.Added>().map { it.text }
        assertEquals(listOf("well "), added)
        assertEquals("so I think", original(spans))
        assertEquals("well so I think", rewritten(spans))
    }

    @Test
    fun `a replaced word is removed then added`() {
        val spans = TextDiff.diff("I went home", "I went back")
        val removed = spans.filterIsInstance<DiffSpan.Removed>().map { it.text }
        val added = spans.filterIsInstance<DiffSpan.Added>().map { it.text }
        assertEquals(listOf("home"), removed)
        assertEquals(listOf("back"), added)
        assertTrue(spans.indexOfFirst { it is DiffSpan.Removed } < spans.indexOfFirst { it is DiffSpan.Added })
        assertEquals("I went home", original(spans))
        assertEquals("I went back", rewritten(spans))
    }

    @Test
    fun `CJK characters are their own tokens`() {
        assertEquals(listOf("我", "喜", "欢", "苹", "果"), TextDiff.tokens("我喜欢苹果"))
    }

    @Test
    fun `CJK text diffs character by character`() {
        val spans = TextDiff.diff("我 喜欢 苹果", "我喜欢苹果")
        val removed = spans.filterIsInstance<DiffSpan.Removed>().map { it.text }
        val added = spans.filterIsInstance<DiffSpan.Added>().map { it.text }
        assertEquals(listOf("我 ", "欢 "), removed)
        assertEquals(listOf("我", "欢"), added)
        assertEquals("我 喜欢 苹果", original(spans))
        assertEquals("我喜欢苹果", rewritten(spans))
    }

    @Test
    fun `a long note with a small edit skips the shared start and end`() {
        val words = (1..3000).map { "word$it " }
        val original = words.joinToString("")
        val rewritten = words.take(1500).joinToString("") + "inserted " + words.drop(1500).joinToString("")
        assertTrue(TextDiff.isQuick(original, rewritten))
        val spans = TextDiff.diff(original, rewritten)
        assertEquals(3, spans.size)
        assertEquals(DiffSpan.Added("inserted "), spans[1])
        assertEquals(original, original(spans))
        assertEquals(rewritten, rewritten(spans))
    }

    @Test
    fun `a huge rewrite falls back to one removal and one addition without building the table`() {
        val original = "keep " + (1..2500).joinToString("") { "a$it " } + "end"
        val rewritten = "keep " + (1..2500).joinToString("") { "b$it " } + "end"
        assertFalse(TextDiff.isQuick(original, rewritten))
        val spans = TextDiff.diff(original, rewritten)
        assertEquals(DiffSpan.Unchanged("keep "), spans.first())
        assertEquals(DiffSpan.Unchanged("end"), spans.last())
        assertEquals(4, spans.size)
        assertEquals(original, original(spans))
        assertEquals(rewritten, rewritten(spans))
    }
}
