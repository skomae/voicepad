package com.voicepad.app.transcription

/**
 * What choosing a spoken language actually does with the chosen model, in
 * words for Settings, and whether that model can do it at all. A pinned
 * language the model doesn't understand comes with a model that does. Pure
 * Kotlin so it can be unit-tested.
 */
object SpokenLanguageEffect {
    data class Effect(
        /** One or two sentences: what happens to each sentence you say. */
        val text: String,
        /** False when the model can't transcribe this language. */
        val fits: Boolean = true,
        /** A model that can, when it doesn't fit. */
        val suggestion: EngineChoice? = null,
    )

    private val EAST_ASIAN = setOf("zh", "yue", "ja", "ko")

    fun of(language: SpokenLanguage, engine: EngineChoice): Effect {
        val code = language.code
        val name = name(language)
        if (code == null) return auto(engine)
        if (!engine.understands(code)) {
            val better = if (code in EAST_ASIAN) EngineChoice.AUTO_ASIAN else EngineChoice.PARAKEET_V3
            return Effect(
                "${engine.shortName} doesn't understand $name, so this choice can't work with it. " +
                    "Switch the transcription model to one that does.",
                fits = false,
                suggestion = better,
            )
        }
        return when (engine) {
            EngineChoice.AUTO_ASIAN ->
                if (code in EAST_ASIAN) {
                    Effect("Every sentence goes to SenseVoice as $name, even one that sounds like English. Parakeet isn't used.")
                } else {
                    Effect("Every sentence goes to Parakeet as $name. SenseVoice isn't used, so Chinese, Japanese and Korean won't be recognised.")
                }
            EngineChoice.SENSE_VOICE -> Effect("SenseVoice treats every sentence as $name instead of guessing.")
            EngineChoice.WHISPER_SMALL, EngineChoice.WHISPER_TURBO ->
                Effect("Whisper transcribes every sentence as $name instead of guessing.")
            // Understands only English, or has no language setting: nothing to pin.
            else -> Effect("${engine.shortName} has no language setting; it already handles $name, so nothing changes.")
        }
    }

    private fun auto(engine: EngineChoice): Effect = when (engine) {
        EngineChoice.AUTO_ASIAN -> Effect(
            "Each sentence is checked: Mandarin, Cantonese, Japanese and Korean go to SenseVoice, " +
                "English and European languages to Parakeet.",
        )
        EngineChoice.PARAKEET_V3 -> Effect("Parakeet works out which European language each sentence is in by itself.")
        EngineChoice.SENSE_VOICE -> Effect("SenseVoice guesses the language of each sentence.")
        EngineChoice.WHISPER_SMALL, EngineChoice.WHISPER_TURBO -> Effect("Whisper guesses the language of each sentence.")
        else -> Effect("${engine.shortName} only understands English.")
    }

    /** The language's name in English, for sentences (the chips show it in its own script). */
    fun name(language: SpokenLanguage): String = when (language) {
        SpokenLanguage.AUTO -> "any language"
        SpokenLanguage.ENGLISH -> "English"
        SpokenLanguage.MANDARIN -> "Mandarin"
        SpokenLanguage.CANTONESE -> "Cantonese"
        SpokenLanguage.JAPANESE -> "Japanese"
        SpokenLanguage.KOREAN -> "Korean"
    }
}
