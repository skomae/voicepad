package com.voicepad.app.llm

/**
 * Which models may sit in memory while the user is where they are.
 *
 * The note model (the LLM) is the one that must not stay resident: it holds about a gigabyte,
 * and reading the whole note backlog behind it was enough to make the phone hang. So it goes
 * hot only while the pinned-notes page is open with the model turned on, and the speech models
 * — the live recognizers and the final pass — step aside there to make room. Leaving the page
 * puts them back: a recording must not have to wait for a model to load.
 *
 * Nothing here touches a device: [move] is the whole policy, so the rules can be read in one
 * place and tested without a phone.
 */
object Residency {

    /** Where the user is, and what they allowed. */
    data class Where(
        /** The pinned-notes page is on screen. */
        val pinnedPage: Boolean = false,
        /** The app is in front of the user, not behind another one. */
        val appInFront: Boolean = true,
        /** The "on-device model" setting. */
        val llmEnabled: Boolean = false,
        /** A recording or a conversation owns the microphone (and the speech models with it). */
        val micBusy: Boolean = false,
    )

    /** What is loaded, or on its way into memory, right now. */
    data class Loaded(
        val llm: Boolean = false,
        val llmLoading: Boolean = false,
        /** The live speech recognizers (sherpa-onnx). */
        val speech: Boolean = false,
        val speechLoading: Boolean = false,
        /** The final-pass model, whose whole note is re-read after a recording. */
        val finalPass: Boolean = false,
        /** The final pass is reading a note right now: releasing it under that call would crash. */
        val finalPassBusy: Boolean = false,
    )

    /** What to do about it. Every flag is safe to apply in any order; each is a no-op if already so. */
    data class Move(
        val loadLlm: Boolean = false,
        val releaseLlm: Boolean = false,
        /** Free the live recognizers. Never set while [Where.micBusy]. */
        val unloadSpeech: Boolean = false,
        val loadSpeech: Boolean = false,
        val unloadFinalPass: Boolean = false,
        val loadFinalPass: Boolean = false,
    ) {
        val nothing: Boolean
            get() = !loadLlm && !releaseLlm && !unloadSpeech && !loadSpeech && !unloadFinalPass && !loadFinalPass
    }

    /** The note model may be hot only on the pinned page, with the app in front, and turned on. */
    fun wantsLlm(where: Where): Boolean = where.pinnedPage && where.appInFront && where.llmEnabled

    /**
     * The speech models are the ones wanted everywhere the note model isn't. Loading them back
     * is another question ([bringsSpeechBack]): nothing is loaded behind another app, and a
     * recording always gets its models.
     */
    fun wantsSpeech(where: Where): Boolean = !wantsLlm(where)

    /** Where the speech models are worth having in memory at all. */
    fun bringsSpeechBack(where: Where): Boolean = where.appInFront || where.micBusy

    /**
     * Automatic model work — the backlog scan for tasks, the rewrite given to a finished note —
     * runs only where the note model is allowed to be hot. Work the user initiates (a rewrite
     * they ask for) goes through on demand instead and is let go when idle; see the controller.
     */
    fun allowsAutomaticWork(where: Where): Boolean = wantsLlm(where)

    /** What to load and what to release to get from [loaded] to what [where] allows. */
    fun move(where: Where, loaded: Loaded): Move {
        val llm = wantsLlm(where)
        val speech = wantsSpeech(where) && bringsSpeechBack(where)
        return Move(
            loadLlm = llm && !loaded.llm && !loaded.llmLoading,
            releaseLlm = !llm && (loaded.llm || loaded.llmLoading),
            // Only to make room for the note model, and never under the microphone: that guard
            // is the rule, not a side effect of the other flags. The final pass is freed on the
            // same terms: it reads the note that just finished, and a recording started here
            // still wants its note polished.
            unloadSpeech = llm && !where.micBusy && loaded.speech,
            loadSpeech = speech && !loaded.speech && !loaded.speechLoading,
            unloadFinalPass = llm && !where.micBusy && loaded.finalPass && !loaded.finalPassBusy,
            loadFinalPass = speech && !loaded.finalPass && !loaded.finalPassBusy,
        )
    }
}
