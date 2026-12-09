package com.voicepad.app.conversation

import kotlin.math.abs

/**
 * Where to cut a stretch of audio that holds two languages.
 *
 * A clip cut in the wrong place has the tail of the old phrase and the head of the new one
 * heard as a single language. Re-listening to it split in two puts each half back into its
 * own language, and the cut does not have to be exact: a word on the wrong side is still
 * translated sensibly.
 *
 * The guess comes from the two clips we already have — the switch is a couple of words into
 * the new clip's speaking rate — and it is corrected to the quietest moment near it, which
 * is usually the pause people take when they change language.
 */
object LanguageCut {
    /** A cut at [index] (samples into the buffer), and how quiet it was there. */
    data class Split(val index: Int, val quiet: Boolean)

    /**
     * The best place to cut [samples] between languages, given [estimate] (0..1, as a
     * fraction of the buffer) and the [sampleRate].
     */
    fun find(samples: FloatArray, estimate: Float, sampleRate: Int = 16_000): Split? {
        val frame = maxOf(1, sampleRate / 100) // 10 ms
        if (samples.size < frame * 6) return null
        val frames = samples.size / frame
        val rms = FloatArray(frames) { i ->
            var sum = 0f
            val from = i * frame
            for (j in from until from + frame) sum += samples[j] * samples[j]
            kotlin.math.sqrt(sum / frame)
        }
        val loud = rms.sorted()[frames * 3 / 4].coerceAtLeast(1e-4f)
        val target = (estimate.coerceIn(0.15f, 0.85f) * frames).toInt()
        val window = (sampleRate * 6 / 10 / frame).coerceAtLeast(2)
        var best = -1
        var bestScore = Float.MAX_VALUE
        for (i in (target - window).coerceAtLeast(1)..(target + window).coerceAtMost(frames - 1)) {
            // A quiet frame close to the guess beats a quieter one far from it.
            val score = rms[i] / loud + abs(i - target).toFloat() / window * 0.35f
            if (score < bestScore) {
                bestScore = score
                best = i
            }
        }
        if (best <= 0) return null
        val quiet = rms[best] < loud * 0.35f
        // Cut in the middle of the quiet stretch, so neither half loses its edge.
        var left = best
        while (left > 1 && rms[left - 1] < loud * 0.5f) left--
        var right = best
        while (right < frames - 1 && rms[right + 1] < loud * 0.5f) right++
        return Split((left + right) / 2 * frame, quiet)
    }

    /**
     * Rough syllable count, only ever used to guess how long a couple of words take:
     * vowel groups for Latin and Cyrillic, one per character for scripts that write
     * a syllable at a time.
     */
    fun syllables(text: String): Int {
        var count = 0
        var inVowel = false
        for (ch in text) {
            when {
                ch in '\u4E00'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF' -> {
                    count++
                    inVowel = false
                }
                ch.isLetter() && ch.lowercaseChar() in "aeiouyàáâäãåèéêëìíîïòóôöõøùúûüýÿæœаеёиоуыэюя" -> {
                    if (!inVowel) count++
                    inVowel = true
                }
                else -> inVowel = false
            }
        }
        return count.coerceAtLeast(1)
    }
}
