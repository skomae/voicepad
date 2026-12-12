package com.voicepad.app.conversation

/**
 * When a listening session has run long enough to end its note and begin
 * another.
 *
 * Conversation mode keeps the audio it still needs in memory — the speech in
 * progress, and utterances waiting for the recogniser — because a span's
 * position is an offset into that buffer. A session that never ends keeps
 * growing it: 32 minutes of one channel is 123 MB, and the next growth doubles
 * it, which is past a phone's heap (measured: a 245 MB allocation, 64 minutes
 * of audio, out of memory on a Retroid Pocket Flip 2).
 *
 * So a session ends at a natural break: a long stretch of silence after it has
 * been running a while. A session that finds no break — a monologue, or a
 * recogniser that has fallen behind and can't let go of the audio it owes text
 * for — ends at a hard ceiling instead, so RAM can't run out whatever happens.
 */
object SessionCut {
    /** A break in speech this long ends the note (and begins another). */
    const val IDLE_SECONDS = 45

    /** ... but only once the session has run this long, so short chats stay one note. */
    const val MIN_SESSION_SECONDS = 5 * 60

    /** Audio held in memory for one session; past this a cut happens even mid-sentence. */
    const val MAX_BUFFERED_SECONDS = 10 * 60

    /**
     * Whether the session should end now.
     *
     * [quietSeconds] is how long no channel has heard speech, [sessionSeconds]
     * how long the session has been listening, [bufferedSeconds] how much audio
     * the recorder is still holding in memory. [busy] is true while speech is in
     * progress or utterances are waiting for the recogniser: a pause is only a
     * natural break when there is nothing left to transcribe. [hasSpeech] is
     * false for a session that has heard nothing yet — silence alone is no
     * reason to write an empty note.
     */
    fun shouldCut(
        quietSeconds: Double,
        sessionSeconds: Double,
        bufferedSeconds: Double,
        busy: Boolean,
        hasSpeech: Boolean,
    ): Boolean {
        // Memory comes first: this one holds whatever the model is doing.
        if (bufferedSeconds >= MAX_BUFFERED_SECONDS) return true
        if (busy || !hasSpeech) return false
        return quietSeconds >= IDLE_SECONDS && sessionSeconds >= MIN_SESSION_SECONDS
    }
}
