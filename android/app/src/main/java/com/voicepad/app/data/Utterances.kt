package com.voicepad.app.data

/**
 * Splits a transcript into utterances a classifier can judge.
 *
 * A pause-heavy transcript comes back punctuated like "Like. This. But. We don't. Want it
 * to." — the recogniser breaks on silence, not on grammar. Measured on the user's own
 * notes (1 034 notes over 40 chars): 29% of naive sentences are three words or fewer, and
 * merging them removes 41% of the boundaries.
 *
 * Decoders don't care (the extraction bench was identical with a full stop every three
 * words), but a sentence-level classifier does: a three-word fragment has no subject and
 * no verb, so "is there something to do here?" scores ~0 on "But. We don't." in the middle
 * of a real task. So this is the first thing a gate runs.
 *
 * Rules, in order, per naive sentence:
 *  - a speaker turn (`Speaker 1:`) always starts a new utterance;
 *  - a sentence with fewer than [MIN_CONTENT_WORDS] content words joins its neighbour
 *    (fillers — um, uh, like, so — do not count);
 *  - a sentence whose predecessor ends on a word that has to continue ("and", "the",
 *    "to", "don't"…) joins it;
 *  - a lowercase start after a sentence that did not end in a terminal mark joins it;
 *  - nothing grows past [MAX_WORDS] words.
 *
 * Pure Kotlin, no Android: unit-tested against the corpus's real fragments.
 */
object Utterances {

    /** One unit a classifier may read, with the span it came from in the original text. */
    data class Utterance(val text: String, val start: Int, val end: Int) {
        val words: Int get() = Utterances.wordCount(text)
    }

    const val MIN_CONTENT_WORDS = 6

    /**
     * A *leading* fragment is shorter still: "But. We don't." (3 content words) has nothing
     * to judge, while "Remind me to get toothpaste" (4) is already a complete instruction
     * and must not be swallowed by the sentence that follows it.
     */
    const val LEADING_FRAGMENT_WORDS = 3
    const val MAX_WORDS = 30

    /** Words that leave a sentence unfinished, so the next one belongs with it. */
    private val CONTINUING = setOf(
        "and", "but", "or", "so", "because", "when", "if", "the", "a", "an", "to", "of", "in",
        "on", "at", "that", "which", "my", "our", "we", "i", "is", "was", "are", "were", "have",
        "has", "do", "does", "did", "not", "don't", "dont", "with", "for", "then", "than", "about",
    )

    /** Sounds and filler words: they make a fragment look long without saying anything. */
    private val FILLER = setOf(
        "um", "uh", "er", "ah", "hmm", "mm", "like", "so", "okay", "ok", "well", "yeah", "oh",
    )

    private val TERMINAL = charArrayOf('.', '!', '?', '。', '！', '？')
    private val SPEAKER = Regex("(?i)^(speaker\\s*\\d+|[\\p{IsHan}\\d]{0,3}\\d+)\\s*[:：]")
    private val WORD = Regex("[^\\s]+")

    /** The utterances of [text], in order, with spans into [text]. */
    fun segment(text: String): List<Utterance> {
        val raw = naiveSentences(text)
        val merged = ArrayList<Utterance>(raw.size)
        for (range in raw) {
            val body = text.substring(range.first, range.second)
            val previous = merged.lastOrNull()
            val sameSpeaker = previous == null || speakerOf(previous.text) == speakerOf(body)
            if (previous != null && sameSpeaker && joins(previous, body)) {
                merged[merged.lastIndex] = Utterance(
                    text = text.substring(previous.start, range.second).trim(),
                    start = previous.start,
                    end = range.second,
                )
            } else {
                merged += Utterance(body.trim(), range.first, range.second)
            }
        }
        return mergeForward(merged, text)
    }

    /**
     * A fragment that leads ("Um. Uh. Like.") belongs to the sentence that follows it, not
     * to itself: a classifier reading it alone sees no subject and no verb.
     */
    private fun mergeForward(units: List<Utterance>, text: String): List<Utterance> {
        val out = ArrayList<Utterance>(units.size)
        var i = 0
        while (i < units.size) {
            val current = units[i]
            val next = units.getOrNull(i + 1)
            val short = contentWords(current.text).size < LEADING_FRAGMENT_WORDS
            val sameSpeaker = next == null || speakerOf(current.text) == speakerOf(next.text)
            if (next != null && short && sameSpeaker && current.words + next.words <= MAX_WORDS) {
                out += Utterance(
                    text = text.substring(current.start, next.end).trim(),
                    start = current.start,
                    end = next.end,
                )
                i += 2
            } else {
                out += current
                i++
            }
        }
        return out
    }

    /** The speaker label an utterance starts with, if any ("Speaker 1"). */
    private fun speakerOf(text: String): String? =
        SPEAKER.find(text.trim())?.value?.trim()?.trimEnd(':', '：')?.lowercase()

    /**
     * The text a classifier should see: lowercase letters, digits and single spaces only.
     * Punctuation rhythm then cannot change the decision, by construction.
     */
    fun forClassifier(text: String): String =
        text.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    /** Content words: what a fragment is judged on, fillers excluded. */
    fun contentWords(text: String): List<String> =
        WORD.findAll(text).map { it.value.lowercase().trim('.', ',', '!', '?', ';', ':', '\'', '"') }
            .filter { it.isNotEmpty() && it !in FILLER }
            .toList()

    fun wordCount(text: String): Int = WORD.findAll(text).count()

    private fun joins(previous: Utterance, next: String): Boolean {
        val total = previous.words + wordCount(next)
        if (total > MAX_WORDS) return false
        val prevWords = WORD.findAll(previous.text).map { it.value }.toList()
        val tail = prevWords.lastOrNull()?.lowercase()?.trim('.', ',', '!', '?', ';', ':', '\'', '"')
        if (tail != null && tail in CONTINUING) return true
        if (next.firstOrNull()?.isLowerCase() == true &&
            prevWords.lastOrNull()?.lastOrNull() !in TERMINAL.map { it }
        ) return true
        return contentWords(next).size < MIN_CONTENT_WORDS
    }

    /**
     * Naive sentence ranges: a boundary after every terminal mark (and at a blank line),
     * which is exactly what a pause-heavy transcript gives us.
     */
    private fun naiveSentences(text: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var start = -1
        var i = 0
        fun close(at: Int) {
            if (start >= 0) {
                var end = at
                while (end > start && text[end - 1].isWhitespace()) end--
                if (end > start) out += start to end
                start = -1
            }
        }
        while (i < text.length) {
            val c = text[i]
            if (start < 0 && !c.isWhitespace() && c !in TERMINAL) start = i
            val terminal = c in TERMINAL
            val blankLine = c == '\n' && start >= 0 &&
                text.substring(start, i).trim().isEmpty().not() &&
                text.regionMatches(i, "\n\n", 0, 2)
            if (terminal) {
                // skip runs of terminal marks ("...") and the space after them
                var j = i + 1
                while (j < text.length && text[j] in TERMINAL) j++
                close(j)
                i = j
                continue
            }
            if (blankLine) {
                close(i)
                i += 2
                continue
            }
            i++
        }
        close(text.length)
        return out
    }
}
