package com.voicepad.app.data

/**
 * A note's text while it's being edited and dictated at once. The user types
 * and moves the cursor freely; each newly settled stretch of speech goes in at
 * the cursor (the "voice cursor"), with a space either side when the words
 * around it need one. Select some text and start talking, and what you say
 * replaces it; words you'd already said before selecting go in where the
 * cursor was instead, leaving the selection alone. Immutable, so a Compose
 * state can hold it.
 *
 * Offsets are String (UTF-16) indices, the same ones Compose selections use.
 */
data class VoiceCursorBuffer(
    val text: String,
    /** The user's selection; spoken words go in at the cursor, or replace a selection. */
    val selectionStart: Int,
    val selectionEnd: Int = selectionStart,
    /** The words that came in by voice last, for a brief highlight. */
    val lastInserted: IntRange? = null,
    /** How much of the note's settled transcript is already in [text]. */
    val consumed: String = "",
    /**
     * While a selection is open: how much of the transcript had been heard
     * (settled or not) when it was made. Speech past this point was said
     * after selecting, so it replaces the selection.
     */
    val heardAtSelection: Int? = null,
    /** While a selection is open: where the cursor was before it, for words said before selecting. */
    val cursorBeforeSelection: Int = selectionEnd,
) {
    companion object {
        /** Starts from the transcript so far, with the cursor at the end. */
        fun start(committed: String): VoiceCursorBuffer {
            val text = committed.trim()
            return VoiceCursorBuffer(text, text.length, text.length, null, committed)
        }

        /**
         * A space between two pieces of text, unless one side already has
         * whitespace, either side is written without spaces (Chinese, Japanese),
         * or the right side is closing punctuation / the left an opening bracket.
         */
        fun needsSpace(left: String, right: String): Boolean {
            val l = left.lastOrNull() ?: return false
            val r = right.firstOrNull() ?: return false
            if (l.isWhitespace() || r.isWhitespace()) return false
            if (unspaced(l) || unspaced(r)) return false
            if (r in ".,;:!?)]}”’%") return false
            if (l in "([{“‘") return false
            return true
        }

        private fun unspaced(c: Char): Boolean {
            val code = c.code
            return Character.isIdeographic(code) ||
                code in 0x3040..0x30FF || // hiragana, katakana
                code in 0x3000..0x303F || // CJK punctuation
                code in 0xFF00..0xFFEF // full-width forms
        }
    }

    /**
     * The user typed, pasted, deleted or moved the cursor: their text replaces ours.
     * [heard] is how much of the transcript has been heard so far, settled or not
     * (the settled text plus the words still being heard), so a new selection
     * knows which speech came after it.
     */
    fun userEdited(newText: String, start: Int, end: Int, heard: Int = consumed.length): VoiceCursorBuffer {
        val s = start.coerceIn(0, newText.length)
        val e = end.coerceIn(s, newText.length)
        val selecting = s != e
        val wasSelecting = selectionStart != selectionEnd
        val mark = when {
            !selecting -> null
            // Dragging the handles of a selection keeps the moment it was made.
            wasSelecting && heardAtSelection != null -> heardAtSelection
            else -> heard
        }
        val before = when {
            !selecting -> e
            wasSelecting -> cursorBeforeSelection.coerceIn(0, newText.length)
            newText == text -> selectionEnd.coerceIn(0, newText.length)
            else -> s
        }
        return copy(
            text = newText, selectionStart = s, selectionEnd = e,
            lastInserted = if (newText == text) lastInserted else null,
            heardAtSelection = mark, cursorBeforeSelection = before,
        )
    }

    /**
     * The transcript settled further: puts the new words in at the cursor.
     * It only ever grows by appending; if it changed some other way, nothing
     * already taken is taken again. With a selection open, words said after it
     * was made replace it, and words said before it go where the cursor was.
     */
    fun receive(committed: String): VoiceCursorBuffer {
        if (committed == consumed) return this
        val fresh = when {
            committed.startsWith(consumed) -> committed.substring(consumed.length)
            committed.length > consumed.length -> committed.substring(consumed.length)
            else -> ""
        }
        val next = copy(consumed = committed)
        if (selectionStart == selectionEnd) return next.insertAtCursor(fresh)

        // Split the new words where the selection was made, on a word boundary.
        var split = ((heardAtSelection ?: consumed.length) - consumed.length).coerceIn(0, fresh.length)
        while (split in 1 until fresh.length && !fresh[split - 1].isWhitespace()) split++
        val said = fresh.substring(0, split)
        val replacing = fresh.substring(split)
        return next.insertBeforeSelection(said).replaceSelection(replacing)
    }

    /** Words said before the selection was made: in where the cursor was, the selection kept. */
    private fun insertBeforeSelection(words: String): VoiceCursorBuffer {
        val w = words.trim()
        if (w.isEmpty()) return this
        val at = cursorBeforeSelection.coerceIn(0, text.length)
        val before = text.substring(0, at)
        val after = text.substring(at)
        val lead = if (needsSpace(before, w)) " " else ""
        val trail = if (needsSpace(w, after)) " " else ""
        val added = lead.length + w.length + trail.length
        val wordsStart = at + lead.length
        fun shift(i: Int) = if (i >= at) i + added else i
        return copy(
            text = before + lead + w + trail + after,
            selectionStart = shift(selectionStart),
            selectionEnd = shift(selectionEnd),
            cursorBeforeSelection = wordsStart + w.length,
            lastInserted = wordsStart until wordsStart + w.length,
        )
    }

    /** Words said after selecting: they take the selection's place, and the cursor follows them. */
    private fun replaceSelection(words: String): VoiceCursorBuffer {
        val w = words.trim()
        if (w.isEmpty() || selectionStart == selectionEnd) return this
        val before = text.substring(0, selectionStart)
        val after = text.substring(selectionEnd)
        val lead = if (needsSpace(before, w)) " " else ""
        val trail = if (needsSpace(w, after)) " " else ""
        val wordsStart = selectionStart + lead.length
        val wordsEnd = wordsStart + w.length
        return copy(
            text = before + lead + w + trail + after,
            selectionStart = wordsEnd,
            selectionEnd = wordsEnd,
            lastInserted = wordsStart until wordsEnd,
            heardAtSelection = null,
            cursorBeforeSelection = wordsEnd,
        )
    }

    /** Puts [words] in at the cursor (also used for the words still being heard when it's saved). */
    fun insertAtCursor(words: String): VoiceCursorBuffer {
        val w = words.trim()
        if (w.isEmpty()) return this
        val at = selectionEnd.coerceIn(0, text.length)
        val before = text.substring(0, at)
        val after = text.substring(at)
        val lead = if (needsSpace(before, w)) " " else ""
        val trail = if (needsSpace(w, after)) " " else ""
        val wordsStart = at + lead.length
        val wordsEnd = wordsStart + w.length
        // The cursor follows the words, so the next ones go after them.
        return copy(
            text = before + lead + w + trail + after,
            selectionStart = wordsEnd,
            selectionEnd = wordsEnd,
            lastInserted = wordsStart until wordsEnd,
            heardAtSelection = null,
            cursorBeforeSelection = wordsEnd,
        )
    }
}
