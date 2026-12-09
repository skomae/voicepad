package com.voicepad.app.conversation

/**
 * Languages close enough that a model hearing one as its neighbour is a plausible confusion
 * rather than an error worth overriding. When a transcription says "Portuguese" where we
 * expected Spanish, the transcription is the better authority.
 */
object ConfusableLanguages {
    private val families = listOf(
        setOf("es", "pt"),
        setOf("sr", "hr", "bs"),
        setOf("cs", "sk"),
        setOf("ru", "uk", "be"),
        setOf("da", "nb", "nn", "sv"),
        setOf("id", "ms"),
        setOf("hi", "ne", "mr"),
        setOf("zh", "yue"),
    )

    /** True when [a] and [b] are two languages that are easy to mistake for each other. */
    fun siblings(a: String, b: String): Boolean =
        a != b && families.any { group -> a in group && b in group }
}
