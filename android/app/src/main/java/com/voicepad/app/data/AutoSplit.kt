package com.voicepad.app.data

/**
 * When to start a new note automatically while recording. Pure Kotlin so the
 * rules can be unit-tested.
 */
enum class AutoSplit(val label: String, val badge: String?, val silenceSeconds: Int?) {
    OFF("Off", null, null),
    SILENCE_1S("After 1 s of silence", "1s", 1),
    SILENCE_2S("After 2 s of silence", "2s", 2),
    SILENCE_3S("After 3 s of silence", "3s", 3),
    SILENCE_4S("After 4 s of silence", "4s", 4),
    SILENCE_5S("After 5 s of silence", "5s", 5),
    SILENCE_10S("After 10 s of silence", "10s", 10),
    SILENCE_30S("After 30 s of silence", "30s", 30),
    CUSTOM("Custom\u2026", null, null);

    /**
     * Whether to split now. Positions are in samples at [rate].
     *
     * @param now how far the voice detector has listened, not how far the recording has got:
     *   audio it hasn't heard yet may be speech.
     * @param speaking the voice detector hears speech right now.
     * @param lastVoiceAt last moment speech was heard in this note (null: none yet).
     * @param customSeconds the silence length for [CUSTOM], in seconds (null/<= 0: never split).
     */
    fun shouldSplit(
        noteStart: Int,
        now: Int,
        speaking: Boolean,
        lastVoiceAt: Int?,
        rate: Int,
        customSeconds: Int? = null,
    ): Boolean {
        // Never split off a note with nothing said in it, or while speech continues.
        if (lastVoiceAt == null || speaking) return false
        silenceSeconds?.let { return now - lastVoiceAt >= it * rate }
        if (this == CUSTOM) {
            if (customSeconds == null || customSeconds <= 0) return false
            return now - lastVoiceAt >= customSeconds * rate
        }
        return false
    }

    /**
     * How much of the wait for the next split is left, so the app can show it
     * draining: 1 while the clock is just started (speech just stopped), 0 the
     * moment the split is due. Positions are in samples at [rate].
     *
     * Null when this mode has no running timer, or when nothing has been said in
     * the note yet, because then no split can happen however long the silence.
     */
    fun waitLeft(noteStart: Int, now: Int, lastVoiceAt: Int?, rate: Int, customSeconds: Int? = null): Float? {
        if (lastVoiceAt == null) return null
        val total: Int
        val elapsed: Int
        when {
            silenceSeconds != null -> {
                total = silenceSeconds * rate
                elapsed = now - lastVoiceAt
            }
            this == CUSTOM && customSeconds != null && customSeconds > 0 -> {
                total = customSeconds * rate
                elapsed = now - lastVoiceAt
            }
            else -> return null
        }
        return ((total - elapsed).toFloat() / total).coerceIn(0f, 1f)
    }

    /** The short badge for the scissors and status line; [CUSTOM] shows its seconds. */
    fun badgeFor(customSeconds: Int?): String? =
        badge ?: if (this == CUSTOM) customSeconds?.let { "${it}s" } else null

    companion object {
        /** Until the user picks one: a new note after each 3-second pause. */
        val DEFAULT = SILENCE_3S
    }
}
