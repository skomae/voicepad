package com.voicepad.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Debug builds only: caption text supplied on the command line, so the caption
 * view can be photographed without speaking into the phone.
 *
 * `adb shell am start -n com.voicepad.app.next/com.voicepad.app.MainActivity \
 *   --es voicepad.demoCaption "The quick brown fox\n\njumps over the lazy dog"`
 */
object DemoCaption {
    var text: String? by mutableStateOf(null)
}
