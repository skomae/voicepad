package com.voicepad.app.ui

import android.content.Context
import android.widget.Toast
import com.voicepad.app.DebugLog

/**
 * Short messages over the app. While captions own the screen (either variant) they
 * are noise across the words being read, so [CaptionStage] mutes them here and every
 * toast goes through this one place rather than checking the state at each call.
 */
object Quiet {
    @Volatile
    var captions: Boolean = false

    fun toast(context: Context, text: CharSequence, long: Boolean = false) {
        DebugLog.record("Toast", "I", text.toString())
        if (captions) return
        Toast.makeText(context, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }
}
