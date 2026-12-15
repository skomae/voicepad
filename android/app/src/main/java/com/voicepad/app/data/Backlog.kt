package com.voicepad.app.data

import com.voicepad.capability.Speed

/**
 * How far behind the recogniser is, for the one number the UI needs to break a
 * silent failure.
 *
 * Audio is captured whether or not the model keeps up, and a note is saved before
 * a word is transcribed, so a slow model costs time rather than content. What it
 * does cost is trust: the preview simply stops growing, and nothing on screen says
 * whether the pause is a quiet room or a model that is twenty seconds behind. That
 * is the failure the app is built to refuse — "I thought it was recording".
 *
 * The measure is the age of the oldest finished utterance still waiting for a model
 * call, counted from when it ended: while it is still being spoken there is nothing
 * to be behind on, so a long sentence is not a slow model. Anything
 * below [NOTICE_SECONDS] is noise, not backlog — Whisper deliberately batches up to
 * fifteen seconds before it decodes, and the app must not call that "behind".
 *
 * The arithmetic is the shared library's ([Speed.behindSeconds]); VoicePad keeps its own
 * 20-second line, and the catch-up limit that turns a lagging session into record-only
 * (RecordingController), because a notepad's backlog decision is not a translator's.
 */
object Backlog {
    /** Waiting time that means the model is not keeping up, in seconds. */
    const val NOTICE_SECONDS = 20

    /**
     * Seconds of finished speech waiting for a model call, or 0 while the
     * recogniser is keeping up. [oldestPendingEnd] is the position (in samples)
     * where the oldest waiting utterance ended, or null when nothing waits.
     */
    fun behindSeconds(audioEnd: Int, oldestPendingEnd: Int?, sampleRate: Int): Int =
        Speed.behindSeconds(audioEnd, oldestPendingEnd, sampleRate, noticeSeconds = NOTICE_SECONDS)

    /** Recent quiet left unsettled: the detector confirms speech a moment after it starts. */
    private const val ONSET_SECONDS = 2

    /**
     * The position up to which nothing is left to transcribe. Quiet needs no text, so
     * it counts as done; otherwise a long silence looks like a model falling behind.
     * [idle] means the detector hears no speech and no utterance is waiting.
     */
    fun settledUpTo(committedUpTo: Int, detectedUpTo: Int, idle: Boolean, sampleRate: Int): Int =
        if (idle) maxOf(committedUpTo, detectedUpTo - ONSET_SECONDS * sampleRate) else committedUpTo
}
