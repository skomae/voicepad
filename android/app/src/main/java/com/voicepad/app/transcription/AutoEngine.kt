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

    override fun transcribe(samples: FloatArray, languageHint: String?, preview: Boolean): Transcript {
        // Pinned to a language: that model transcribes it, preview or not.
        forced.code?.let { code ->
            return if (code in EAST_ASIAN) senseVoice.transcribe(samples)
            else parakeet.transcribe(samples).copy(language = code)
        }

        // The live preview only needs SenseVoice: it covers every language the
        // Auto engine understands, and the full routing below is applied once
        // the utterance is committed.
        if (preview) return senseVoice.transcribe(samples)

        val first = senseVoice.transcribe(samples)
        // A language latched earlier in this utterance stops the decision from
        // flipping engines mid-sentence.
        val language = languageHint ?: first.language
        // East Asian script in the output means the utterance really is one of
        // those languages: never send Han/kana/hangul to Parakeet, which has
        // no Asian languages at all.
        val asianScript = LanguageTags.isEastAsianScript(first.text)
        if (language in EAST_ASIAN && (languageHint != null || asianScript)) {
            // SenseVoice mishears some European languages as Japanese, writing
            // them as a katakana string. Real Japanese always has hiragana, so
            // a katakana-dominant answer is suspicious: ask Parakeet for a
            // second opinion and trust it when it reads the audio as Latin.
            if (languageHint == null && language == "ja" && LanguageTags.katakanaDominant(first.text)) {
                val second = parakeet.transcribe(samples)
                if (second.text.isNotBlank() && !LanguageTags.isEastAsianScript(second.text)) return second
            }
            return first
        }
        // Latin-only output is English or a European language. Parakeet v3
        // transcribes all of them, and SenseVoice mislabels European languages
        // (Spanish comes back "ja"), so its tag can't be trusted here — the
        // script decides instead.
        if (!asianScript) return parakeet.transcribe(samples)
        return first
    }

    override fun release() {
        parakeet.release()
        senseVoice.release()
    }

    companion object {
        val EAST_ASIAN = setOf("zh", "yue", "ja", "ko")
    }
}
