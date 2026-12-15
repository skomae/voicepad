package com.voicepad.app.data

/**
 * One piece of a diff between the spoken transcript and the model's rewrite:
 * text kept as-is, text the rewrite dropped, or text the rewrite added.
 */
sealed interface DiffSpan {
    /** Text present in both the original and the rewrite. */
    data class Unchanged(val text: String) : DiffSpan

    /** Text from the original the rewrite dropped. */
    data class Removed(val text: String) : DiffSpan

    /** Text the rewrite added that wasn't in the original. */
    data class Added(val text: String) : DiffSpan
}

/**
 * Word- and character-level diff between two short pieces of text, the kind of
 * transcript and rewrite a note holds.
 */
object TextDiff {
    /**
     * Splits [text] into diff units. Runs of non-whitespace stay whole, with
     * their trailing whitespace attached so the tokens rejoin into the exact
     * source text; each CJK, kana or Hangul character is its own token because
     * those languages do not separate words with spaces.
     */
    fun tokens(text: String): List<String> {
        val result = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isWhitespace()) {
                // Attach the whole run to the previous token (leading
                // whitespace stays as its own token) so nothing is lost.
                val start = i
                while (i < text.length && text[i].isWhitespace()) i++
                val ws = text.substring(start, i)
                if (result.isEmpty()) result.add(ws) else result[result.lastIndex] = result.last() + ws
                continue
            }
            if (isCjkChar(c)) {
                result.add(c.toString())
                i++
                continue
            }
            val start = i
            while (i < text.length && !text[i].isWhitespace() && !isCjkChar(text[i])) i++
            result.add(text.substring(start, i))
        }
        return result
    }

    /**
     * Past this many table cells (after the shared start and end are set aside)
     * the middle is shown as one removal and one addition: an LCS table that size
     * takes long enough, and enough memory, to freeze the phone.
     */
    const val MAX_CELLS = 4_000_000

    /** Below this many table cells a diff takes a few milliseconds and can run on the main thread. */
    const val QUICK_CELLS = 150_000

    /**
     * Roughly how much work [diff] does for these two texts: table cells once the
     * shared start and end are set aside.
     */
    fun cost(original: String, rewritten: String): Long {
        val a = tokens(original)
        val b = tokens(rewritten)
        val (start, end) = sharedEnds(a, b)
        return (a.size - start - end).toLong() * (b.size - start - end)
    }

    /** Whether [diff] is cheap enough for the main thread. */
    fun isQuick(original: String, rewritten: String): Boolean = cost(original, rewritten) <= QUICK_CELLS

    /** Tokens [a] and [b] share at the start, and then at the end (never overlapping). */
    private fun sharedEnds(a: List<String>, b: List<String>): Pair<Int, Int> {
        val limit = minOf(a.size, b.size)
        var start = 0
        while (start < limit && a[start] == b[start]) start++
        var end = 0
        while (end < limit - start && a[a.size - 1 - end] == b[b.size - 1 - end]) end++
        return start to end
    }

    /**
     * Minimal-edit diff of [original] against [rewritten], using an LCS table
     * over the token lists. The shared start and end are set aside first, so
     * a rewrite that touches a few words of a long note stays cheap.
     * A replaced region reads as the removed tokens followed by the added
     * tokens, and adjacent spans of the same kind are collapsed.
     */
    fun diff(original: String, rewritten: String): List<DiffSpan> {
        val all = tokens(original)
        val allB = tokens(rewritten)
        if (all == allB) return listOf(DiffSpan.Unchanged(original))
        val (start, end) = sharedEnds(all, allB)
        val head = all.subList(0, start).map { DiffSpan.Unchanged(it) }
        val tail = all.subList(all.size - end, all.size).map { DiffSpan.Unchanged(it) }
        val a = all.subList(start, all.size - end)
        val b = allB.subList(start, allB.size - end)
        val n = a.size
        val m = b.size
        if (n.toLong() * m > MAX_CELLS) {
            return merge(head + DiffSpan.Removed(a.joinToString("")) + DiffSpan.Added(b.joinToString("")) + tail)
        }
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 1..n) {
            for (j in 1..m) {
                dp[i][j] = if (a[i - 1] == b[j - 1]) {
                    dp[i - 1][j - 1] + 1
                } else {
                    maxOf(dp[i - 1][j], dp[i][j - 1])
                }
            }
        }
        // Walk the table back to a minimal edit script, preferring inserts on
        // ties so a replacement comes out as removed-then-added after reversal.
        val ops = mutableListOf<DiffSpan>()
        var i = n
        var j = m
        while (i > 0 && j > 0) {
            when {
                a[i - 1] == b[j - 1] -> {
                    ops.add(DiffSpan.Unchanged(a[i - 1]))
                    i--
                    j--
                }
                dp[i][j - 1] >= dp[i - 1][j] -> {
                    ops.add(DiffSpan.Added(b[j - 1]))
                    j--
                }
                else -> {
                    ops.add(DiffSpan.Removed(a[i - 1]))
                    i--
                }
            }
        }
        while (i > 0) {
            ops.add(DiffSpan.Removed(a[i - 1]))
            i--
        }
        while (j > 0) {
            ops.add(DiffSpan.Added(b[j - 1]))
            j--
        }
        ops.reverse()
        return merge(head + ops + tail)
    }

    /** Collapses adjacent spans of the same kind into one. */
    private fun merge(spans: List<DiffSpan>): List<DiffSpan> {
        val out = mutableListOf<DiffSpan>()
        for (span in spans) {
            val last = out.lastOrNull()
            val merged = when {
                last is DiffSpan.Unchanged && span is DiffSpan.Unchanged -> DiffSpan.Unchanged(last.text + span.text)
                last is DiffSpan.Removed && span is DiffSpan.Removed -> DiffSpan.Removed(last.text + span.text)
                last is DiffSpan.Added && span is DiffSpan.Added -> DiffSpan.Added(last.text + span.text)
                else -> null
            }
            if (merged != null) out[out.lastIndex] = merged else out.add(span)
        }
        return out
    }
}

/** Han, kana and Hangul characters are each a diff token of their own. */
private fun isCjkChar(c: Char): Boolean {
    val cp = c.code
    return cp in 0x4E00..0x9FFF || cp in 0x3040..0x30FF || cp in 0xAC00..0xD7AF
}
