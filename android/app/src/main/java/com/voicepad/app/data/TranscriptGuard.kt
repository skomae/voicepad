package com.voicepad.app.data

/**
 * Catches a transcript that ran away.
 *
 * Asked for five seconds of audio, a model can return two hundred words: a decoder
 * loop ("all all all…", "some use of some use of…") that keeps emitting until a
 * token or time limit stops it. Nothing downstream checks the text against the audio,
 * so the loop is committed into the note as words the user never said — and the bogus
 * word count then also defeats the "no speech" check, which looks at length.
 *
 * Two rules. Both are deliberately conservative, because dropping a real word is
 * worse than keeping a wrong one:
 *
 * - **Rate**: keep only as many words as the fastest plausible speaker could have
 *   produced in that much audio, and drop the tail. Fast talkers reach about five
 *   words per second; six and a half leaves room for the model splitting one word
 *   into two, plus a fixed margin so a short fast utterance is never touched.
 * - **Loop**: a phrase of four or more words repeated immediately after itself is
 *   kept once. Shorter repeats are real speech ("no no no"), so they are left alone.
 *
 * Pure Kotlin, so the rules can be tested without a model.
 */
object TranscriptGuard {
    /** Words per second of audio no human reaches; see the class comment. */
    const val MAX_WORDS_PER_SECOND = 6.5

    /** Slack on top of the rate, so ordinary speech is never cut. */
    const val WORD_MARGIN = 6

    /** Shortest repeated phrase that is a loop rather than speech ("no no no"). */
    const val MIN_REPEATED_WORDS = 4

    /** Longest repeated phrase the loop rule looks for. */
    const val MAX_REPEATED_WORDS = 12

    /** The most words [seconds] of audio can plausibly hold. */
    fun maxWords(seconds: Double): Int =
        (seconds.coerceAtLeast(0.0) * MAX_WORDS_PER_SECOND).toInt() + WORD_MARGIN

    /**
     * [text] as it should be kept: loops collapsed, runaway tail cut, and anything
     * else returned exactly as it arrived (including its own whitespace).
     *
     * Text without spaces — Chinese, Japanese — is left alone: there is no word
     * count to judge it by, and a wrong guess there would cut real characters.
     */
    fun clean(text: String, seconds: Double): String {
        if (text.isBlank()) return text
        val words = text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.size < MIN_REPEATED_WORDS) return text

        val collapsed = collapseLoops(words)
        val kept = if (collapsed.size > maxWords(seconds)) collapsed.take(maxWords(seconds)) else collapsed
        if (kept.size == words.size) return text
        return kept.joinToString(" ")
    }

    /**
     * Drops a phrase that repeats itself back to back, keeping the first copy and
     * whatever follows the last. Only matches of [MIN_REPEATED_WORDS]–[MAX_REPEATED_WORDS]
     * words directly after the same words, so ordinary text is untouched.
     */
    private fun collapseLoops(words: List<String>): List<String> {
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            val max = minOf(MAX_REPEATED_WORDS, out.size, words.size - i)
            var dropped = 0
            for (n in max downTo MIN_REPEATED_WORDS) {
                if (out.size < n) continue
                if (out.subList(out.size - n, out.size) == words.subList(i, i + n)) {
                    i += n
                    dropped = n
                    break
                }
            }
            if (dropped == 0) {
                out.add(words[i])
                i++
            }
        }
        return out
    }

    private val WHITESPACE = Regex("\\s+")
}
