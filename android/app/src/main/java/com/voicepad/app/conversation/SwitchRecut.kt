package com.voicepad.app.conversation

/**
 * Cuts two clips that met at a language switch back into two phrases.
 *
 * One clip ends with the first words of the new language heard as the old one. Joining the
 * pair and listening again in halves puts each side back into its own language. The cut is
 * guessed from a couple of syllables at the new language's pace, then moved to the quietest
 * moment nearby: people usually pause when they change language.
 *
 * Each half keeps the language it was asked for, unless the model named that language's close
 * neighbour from the conversation's [pair] (Spanish/Portuguese, Serbian/Croatian…): hearing
 * Portuguese where Spanish was expected is information, not noise.
 */
class SwitchRecut(
    private val pair: Pair<String, String>,
    private val transcribe: suspend (FloatArray) -> Hearing?,
) {
    /** What one half was heard as: its text, and the language the model itself named. */
    data class Hearing(val text: String, val language: String? = null)

    data class Split(
        val leftText: String,
        val rightText: String,
        val leftLanguage: String,
        val rightLanguage: String,
        /** Samples into the union where the cut landed. */
        val cut: Int,
        /** True when the cut landed in an actual pause. */
        val quiet: Boolean,
    )

    /**
     * [union] is the two clips joined; [join] is where they met, in samples. [syllables] and
     * [newDurationSeconds] describe the second clip: its speaking pace sets how long the
     * absorbed words are. Null when no cut gives two halves that each read as their language.
     */
    suspend fun split(
        union: FloatArray,
        join: Int,
        previousLanguage: String,
        newLanguage: String,
        syllables: Int,
        newDurationSeconds: Float,
        sampleRate: Int = 16_000,
    ): Split? {
        if (union.size < sampleRate / 2 || join <= 0 || join >= union.size) return null
        val unionSeconds = union.size / sampleRate.toFloat()
        val pace = newDurationSeconds / syllables.coerceAtLeast(1)
        val absorbed = (pace * 4).coerceIn(0.3f, 1.4f)
        val estimate = ((join / sampleRate.toFloat()) - absorbed) / unionSeconds
        val cut = LanguageCut.find(union, estimate, sampleRate) ?: return null
        if (cut.index <= 0 || cut.index >= union.size) return null
        val left = transcribe(union.copyOfRange(0, cut.index)) ?: return null
        val right = transcribe(union.copyOfRange(cut.index, union.size)) ?: return null
        val leftText = left.text.trim()
        val rightText = right.text.trim()
        if (leftText.isEmpty() || rightText.isEmpty()) return null
        val leftLanguage = settle(previousLanguage, left.language)
        val rightLanguage = settle(newLanguage, right.language)
        if (!fits(leftText, leftLanguage) || !fits(rightText, rightLanguage)) return null
        return Split(leftText, rightText, leftLanguage, rightLanguage, cut.index, cut.quiet)
    }

    /** Keep the language asked for, unless the model named its close neighbour in the pair. */
    private fun settle(requested: String, heard: String?): String {
        if (heard == null || heard == requested) return requested
        val inPair = heard == pair.first || heard == pair.second
        return if (inPair && ConfusableLanguages.siblings(requested, heard)) heard else requested
    }

    companion object {
        /**
         * Whether [text] can be in [language]: text with no letters (numbers, say) fits anything,
         * Latin letters fit a Latin-script language, other letters must point to [language].
         */
        fun fits(text: String, language: String): Boolean {
            if (text.none(Char::isLetter)) return true
            val candidates = ConversationLanguages.scriptCandidates(text)
            return if (candidates.isEmpty()) ConversationLanguages.usesLatinScript(language) else language in candidates
        }
    }
}
