package com.voicepad.app.data

/** Pieces of the model's version of the live transcript, put together for display. */
object LiveRewrite {
    /**
     * What to show for [settled] (finished utterances, each rewritten once) and
     * [tail] (the utterance still being spoken): one space between them, and none
     * for whichever is empty.
     */
    fun join(settled: String, tail: String): String = when {
        settled.isEmpty() -> tail
        tail.isEmpty() -> settled
        else -> "$settled $tail"
    }
}
