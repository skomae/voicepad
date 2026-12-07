package com.voicepad.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCursorBufferTest {
    @Test
    fun `starts with the transcript and the cursor at the end`() {
        val b = VoiceCursorBuffer.start("hello there ")
        assertEquals("hello there", b.text)
        assertEquals(11, b.selectionEnd)
    }

    @Test
    fun `new words go at the end, and are marked`() {
        val b = VoiceCursorBuffer.start("hello there").receive("hello there how are you")
        assertEquals("hello there how are you", b.text)
        assertEquals(23, b.selectionEnd)
        assertEquals(12 until 23, b.lastInserted)
    }

    @Test
    fun `words go in where the cursor was moved, and the next ones follow them`() {
        var b = VoiceCursorBuffer.start("buy milk tomorrow").userEdited("buy milk tomorrow", 8, 8)
        b = b.receive("buy milk tomorrow and eggs")
        assertEquals("buy milk and eggs tomorrow", b.text)
        b = b.receive("buy milk tomorrow and eggs please")
        assertEquals("buy milk and eggs please tomorrow", b.text)
    }

    @Test
    fun `typed edits are kept as words arrive`() {
        val b = VoiceCursorBuffer.start("the meeting is at 3")
            .userEdited("The meeting is at 3pm.", 22, 22)
            .receive("the meeting is at 3 bring the slides")
        assertEquals("The meeting is at 3pm. bring the slides", b.text)
    }

    @Test
    fun `at the start, a space goes after the words`() {
        val b = VoiceCursorBuffer.start("world").userEdited("world", 0, 0).receive("world hello")
        assertEquals("hello world", b.text)
    }

    @Test
    fun `no space for Chinese or before punctuation`() {
        assertEquals("你好世界", VoiceCursorBuffer.start("你好").receive("你好 世界").text)
        val b = VoiceCursorBuffer.start("Hello.").userEdited("Hello.", 5, 5).receive("Hello. there")
        assertEquals("Hello there.", b.text)
    }

    @Test
    fun `a typed replacement keeps the user's text and words go in after it`() {
        val b = VoiceCursorBuffer.start("one two three").userEdited("one 2 three", 5, 5).receive("one two three four")
        assertEquals("one 2 four three", b.text)
    }

    @Test
    fun `the same transcript adds nothing`() {
        val b = VoiceCursorBuffer.start("a b").receive("a b")
        assertEquals("a b", b.text)
        assertNull(b.lastInserted)
    }

    @Test
    fun `words still being heard go in on save, trimmed`() {
        assertEquals("send it today", VoiceCursorBuffer.start("send it").insertAtCursor("  today ").text)
    }

    @Test
    fun `emoji offsets are UTF-16`() {
        val b = VoiceCursorBuffer.start("ok 👍")
        assertEquals(5, b.selectionEnd)
        assertEquals("ok 👍 done", b.receive("ok 👍 done").text)
    }

    @Test
    fun `select a word and talk, and the words replace it`() {
        val selected = VoiceCursorBuffer.start("hello big world").userEdited("hello big world", 6, 9)
        val b = selected.receive("hello big world small")
        assertEquals("hello small world", b.text)
        assertEquals(11, b.selectionStart)
        assertEquals(11, b.selectionEnd)
        assertEquals("small", b.text.substring(b.lastInserted!!))
        // More speech follows the replacement.
        assertEquals("hello small and round world", b.receive("hello big world small and round").text)
    }

    @Test
    fun `words said before selecting go where the cursor was, and the selection survives a delete`() {
        // "and more" was still being heard when "big" was selected.
        val committed = "hello big world"
        val heard = (committed + " and more").length
        val selected = VoiceCursorBuffer.start(committed).userEdited(committed, 6, 9, heard)
        val b = selected.receive("hello big world and more")
        assertEquals("hello big world and more", b.text)
        assertEquals("big", b.text.substring(b.selectionStart, b.selectionEnd))
        // Delete removes the selected word, not the letter before it.
        val deleted = b.userEdited("hello  world and more", 6, 6, heard)
        assertEquals("hello  world and more", deleted.text)
        assertEquals(6, deleted.selectionEnd)
    }

    @Test
    fun `speech that settles across the moment of selecting is split between the two`() {
        val committed = "one two three"
        val heard = (committed + " four").length
        val selected = VoiceCursorBuffer.start(committed).userEdited(committed, 4, 7, heard)
        val b = selected.receive("one two three four TWO")
        assertEquals("one TWO three four", b.text)
    }

    @Test
    fun `selecting text before the cursor keeps earlier words at the old cursor`() {
        // Cursor at the end, then the user selects "one" at the start.
        val committed = "one two"
        val heard = (committed + " three").length
        val selected = VoiceCursorBuffer.start(committed).userEdited(committed, 0, 3, heard)
        val b = selected.receive("one two three")
        assertEquals("one two three", b.text)
        assertEquals("one", b.text.substring(b.selectionStart, b.selectionEnd))
    }
}
