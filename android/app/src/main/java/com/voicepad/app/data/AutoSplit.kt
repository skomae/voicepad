package com.voicepad.app.data

/**
 * When to start a new note automatically while recording. Pure Kotlin so the
 * rules can be unit-tested.
 */
enum class AutoSplit(val label: String, val badge: String?, val silenceSeconds: Int?, val everyMinutes: Int?) {
    OFF("Off", null, null, null),
    SILENCE_1S("After 1 s of silence", "1s", 1, null),
    SILENCE_2S("After 2 s of silence", "2s", 2, null),
    SILENCE_3S("After 3 s of silence", "3s", 3, null),
    SILENCE_4S("After 4 s of silence", "4s", 4, null),
    SILENCE_5S("After 5 s of silence", "5s", 5, null),
    SILENCE_10S("After 10 s of silence", "10s", 10, null),
    SILENCE_30S("After 30 s of silence", "30s", 30, null),
    EVERY_5_MIN("Every 5 minutes", "5m", null, 5),
    EVERY_15_MIN("Every 15 minutes", "15m", null, 15),
    EVERY_30_MIN("Every 30 minutes", "30m", null, 30),
    CUSTOM("Custom\u2026", null, null, null);

    /**
     * Whether to split now. Positions are in samples at [rate].
     *
     * @param noteStart where the current note began.
     * @param now how much has been recorded.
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
        // Never split off a note with nothing said in it.
        if (lastVoiceAt == null) return false
        if (speaking) return everyMinutes != null && overdue(noteStart, now, rate)
        silenceSeconds?.let { return now - lastVoiceAt >= it * rate }
        everyMinutes?.let {
            // At the first pause after the interval (no word gets cut)…
            return now - noteStart >= it * 60 * rate && now - lastVoiceAt >= PAUSE_SECONDS * rate
        }
        if (this == CUSTOM) {
            if (customSeconds == null || customSeconds <= 0) return false
            return now - lastVoiceAt >= customSeconds * rate
        }
        return false
    }

    /**
     * How much of the wait for the next split is left, so the app can show it
     * draining: 1 while the clock is just started (speech just stopped, or the
     * note just began), 0 the moment the split is due. Positions are in samples
     * at [rate]; the same arguments as [shouldSplit].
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
                // The pause since the last word counts up to the split.
                total = silenceSeconds * rate
                elapsed = now - lastVoiceAt
            }
            everyMinutes != null -> {
                // The note's age counts up to the interval; after it, the bar stays
                // empty until the next pause (the split comes at the first pause).
                total = everyMinutes * 60 * rate
                elapsed = now - noteStart
            }
            this == CUSTOM && customSeconds != null && customSeconds > 0 -> {
                total = customSeconds * rate
                elapsed = now - lastVoiceAt
            }
            else -> return null
        }
        return ((total - elapsed).toFloat() / total).coerceIn(0f, 1f)
    }

    /** …or regardless, if nobody has paused for a minute past the interval. */
    private fun overdue(noteStart: Int, now: Int, rate: Int): Boolean =
        now - noteStart >= (everyMinutes!! * 60 + GRACE_SECONDS) * rate

    /** The short badge for the scissors and status line; [CUSTOM] shows its seconds. */
    fun badgeFor(customSeconds: Int?): String? =
        badge ?: if (this == CUSTOM) customSeconds?.let { "${it}s" } else null

    companion object {
        /** Until the user picks one: a new note after each 3-second pause. */
        val DEFAULT = SILENCE_3S

        /** A pause at least this long counts as a good place to split. */
        const val PAUSE_SECONDS = 0.7
        const val GRACE_SECONDS = 60
    }
}
