package com.voicepad.app.transcription

/**
 * "Auto: Asian + English": for each utterance, SenseVoice decides whether it
 * is Mandarin, Cantonese, Japanese or Korean (keeps its own text) or English
 * (transcribed again by Parakeet, which is stronger on English).
 *
 * SenseVoice's language tag is reliable for that choice — in testing it never
 * mistook English and got Chinese, Japanese and Korean right from about two
 * seconds of speech — though it is not for European languages (it labels
 * Spanish "Japanese"); those belong in "Auto: Western" (Parakeet alone).
 *
 * Works per utterance, so a recording that switches language at a pause gets
 * the right model for each part.
 */
class AutoEngine(
    private val parakeet: SpeechEngine,
    private val senseVoice: SpeechEngine,
    /** Pinned language: no routing or detecting, every utterance goes to that model. */
    private val forced: SpokenLanguage = SpokenLanguage.AUTO,
) : SpeechEngine {
    override val grouping = ChunkPlanner.Grouping.UTTERANCES

    /** Per-run tally of the languages actually chosen, to learn the speaker's language. */
    private val languageCounts = mutableMapOf<String, Int>()

    override fun transcribe(samples: FloatArray, languageHint: String?, preview: Boolean): Transcript {
        // Pinned to a language: that model transcribes it, preview or not.
        forced.code?.let { code ->
            val result = if (code in EAST_ASIAN) senseVoice.transcribe(samples)
            else parakeet.transcribe(samples).copy(language = code)
            return record(result)
        }

        // The live preview only needs SenseVoice: it covers every language the
        // Auto engine understands, and the full routing below is applied once
        // the utterance is committed. It isn't recorded — its raw tag may be a
        // mislabel.
        if (preview) return senseVoice.transcribe(samples)

        val first = senseVoice.transcribe(samples)
        // A language latched earlier in this utterance stops the decision from
        // flipping engines mid-sentence.
        val language = languageHint ?: first.language
        // East Asian script in the output means the utterance really is one of
        // those languages: never send Han/kana/hangul to Parakeet, which has
        // no Asian languages at all.
        val asianScript = LanguageTags.isEastAsianScript(first.text)

        // SenseVoice heard nothing usable (no letters or digits): a language it
        // doesn't know. Ask Parakeet before anything else.
        if (languageHint == null && first.text.none { it.isLetterOrDigit() }) {
            val second = parakeet.transcribe(samples)
            if (second.text.isNotBlank()) return record(second)
        }

        if (language in EAST_ASIAN && (languageHint != null || asianScript)) {
            if (languageHint == null && suspicious(language, first.text)) {
                val second = parakeet.transcribe(samples)
                if (second.text.isNotBlank() && !LanguageTags.isEastAsianScript(second.text)) return record(second)
            }
            return record(first)
        }
        // Latin-only output is English or a European language. Parakeet v3
        // transcribes all of them, and SenseVoice mislabels European languages
        // (Spanish comes back "ja"), so its tag can't be trusted here — the
        // script decides instead.
        if (!asianScript) return record(parakeet.transcribe(samples))
        return record(first)
    }

    /** Whether SenseVoice's East-Asian answer deserves a Parakeet second opinion. */
    private fun suspicious(language: String?, text: String): Boolean {
        // Foreign audio misheard as Japanese comes back katakana-dominant.
        if (language == "ja" && LanguageTags.katakanaDominant(text)) return true
        // A run that has produced only European languages so far makes a
        // Cantonese/Japanese/Korean claim doubtful. Mandarin ("zh") is left
        // alone: SenseVoice detects it reliably and never mislabels European
        // audio as Mandarin.
        return language != "zh" && europeanOnlyPrior()
    }

    /** True when this run has produced European languages and no Asian one yet. */
    private fun europeanOnlyPrior(): Boolean {
        val european = languageCounts.entries
            .filter { it.key in EngineChoice.PARAKEET_V3_LANGUAGES }.sumOf { it.value }
        val asian = languageCounts.entries
            .filter { it.key in EAST_ASIAN }.sumOf { it.value }
        return asian == 0 && european >= 2
    }

    private fun record(result: Transcript): Transcript {
        result.language?.let { languageCounts[it] = (languageCounts[it] ?: 0) + 1 }
        return result
    }

    override fun release() {
        parakeet.release()
        senseVoice.release()
    }

    companion object {
        val EAST_ASIAN = setOf("zh", "yue", "ja", "ko")
    }
}
