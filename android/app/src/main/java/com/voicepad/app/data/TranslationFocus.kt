package com.voicepad.app.data

/**
 * For a long transcript that is almost all English with a foreign word or two,
 * the translation repeats the whole text to change a few words. This finds the
 * places that changed and cuts each out with a few words either side, so the
 * note can show just those instead of the whole text twice. Pure Kotlin so it
 * can be unit-tested.
 */
object TranslationFocus {
    /** Transcripts shorter than this (in words) are shown in full as before. */
    const val LONG_WORDS = 40

    /** Words of context kept on each side of a changed word. */
    const val CONTEXT = 3

    /** At most this share of the transcript's words may have changed. */
    const val MAX_CHANGED = 0.15

    /** At most this many separate places; more and the full translation reads better. */
    const val MAX_SPOTS = 3

    /**
     * A snippet of the original and the same place in the translation. The
     * ranges are the changed words, as character ranges into each snippet
     * (empty when that side only lost words).
     */
    data class Spot(
        val original: String,
        val originalFocus: IntRange,
        val english: String,
        val englishFocus: IntRange,
    )

    /** The changed places, or null when the full translation should be shown. */
    fun spots(original: String, english: String): List<Spot>? {
        val a = words(original)
        val b = words(english)
        if (a.size < LONG_WORDS || b.isEmpty()) return null
        val pairs = matches(a.map(::key), b.map(::key))

        // Each gap between matched words with anything unmatched on either side is a change.
        data class Region(var aStart: Int, var aEnd: Int, var bStart: Int, var bEnd: Int)
        val regions = mutableListOf<Region>()
        var pa = 0
        var pb = 0
        for ((i, j) in pairs + (a.size to b.size)) {
            if (i > pa || j > pb) {
                val last = regions.lastOrNull()
                // Changes close together share a snippet.
                if (last != null && pa - last.aEnd <= 2 * CONTEXT) {
                    last.aEnd = i; last.bEnd = j
                } else {
                    regions.add(Region(pa, i, pb, j))
                }
            }
            pa = i + 1
            pb = j + 1
        }
        if (regions.isEmpty() || regions.size > MAX_SPOTS) return null
        val changed = a.size - pairs.size
        if (changed > a.size * MAX_CHANGED || b.size - pairs.size > b.size * MAX_CHANGED) return null

        return regions.map { r ->
            val (os, of) = snippet(a, r.aStart, r.aEnd)
            val (es, ef) = snippet(b, r.bStart, r.bEnd)
            Spot(os, of, es, ef)
        }
    }

    fun words(text: String): List<String> = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** Compared without case or punctuation: translators often re-punctuate. */
    private fun key(word: String): String =
        word.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { word }

    /** Longest common subsequence of the two word lists, as index pairs in order. */
    private fun matches(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        val out = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { out.add(i to j); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
        return out
    }

    /** Words [start, end) with [CONTEXT] either side, ellipses where cut, and the changed words' range. */
    private fun snippet(words: List<String>, start: Int, end: Int): Pair<String, IntRange> {
        val from = (start - CONTEXT).coerceAtLeast(0)
        val to = (end + CONTEXT).coerceAtMost(words.size)
        val sb = StringBuilder()
        if (from > 0) sb.append("…")
        var focusStart = -1
        var focusEnd = -1
        for (k in from until to) {
            if (k > from) sb.append(' ')
            if (k == start) focusStart = sb.length
            sb.append(words[k])
            if (k == end - 1) focusEnd = sb.length
        }
        if (to < words.size) sb.append("…")
        val focus = if (focusStart >= 0 && focusEnd >= focusStart) focusStart until focusEnd else IntRange.EMPTY
        return sb.toString() to focus
    }
}
