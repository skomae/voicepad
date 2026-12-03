package com.voicepad.app.shizuku

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import android.view.InputEvent
import android.view.KeyEvent
import com.voicepad.app.DebugLog
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper

/** How ready Shizuku is to type into this device's focused field. */
enum class ShizukuStatus(val description: String) {
    UNKNOWN("Checking Shizuku…"),
    NOT_RUNNING("Shizuku isn't running. Install and start the Shizuku app, then check again."),
    NO_PERMISSION("Shizuku is running but VoicePad isn't authorized yet."),
    READY("Ready — finished transcripts type into the focused field."),
    ;

    val usable: Boolean get() = this == READY
}

/**
 * Types text into whichever field has focus on this device, using Shizuku's
 * shell identity to inject a paste key event after putting the text on the
 * clipboard. The clipboard route is deliberate: `input text` mangles non-ASCII
 * (CJK), whereas the clipboard carries the full string and KEYCODE_PASTE
 * inserts it as-is — the same trick scrcpy and similar tools rely on.
 *
 * Requires the Shizuku app installed and running, and its permission granted.
 */
object ShizukuInput {
    private const val TAG = "ShizukuInput"

    /** InputManager.INJECT_INPUT_EVENT_MODE_ASYNC. */
    private const val MODE_ASYNC = 0

    private const val REQUEST_CODE = 1

    @Volatile
    private var appContext: Context? = null

    /** Set by the controller to refresh its [ShizukuStatus] whenever anything changes. */
    var statusChanged: (() -> Unit)? = null

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        Shizuku.addRequestPermissionResultListener(onPermissionResult)
        Shizuku.addBinderReceivedListenerSticky(onBinderReceived)
        Shizuku.addBinderDeadListener(onBinderDead)
    }

    fun status(): ShizukuStatus {
        if (Shizuku.pingBinder()) {
            return if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ShizukuStatus.READY
            } else {
                ShizukuStatus.NO_PERMISSION
            }
        }
        return ShizukuStatus.NOT_RUNNING
    }

    /** Asks Shizuku for permission (no-op unless it is running and unauthorised). */
    fun requestPermission() {
        runCatching {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQUEST_CODE)
            }
        }.onFailure {
            DebugLog.w(TAG, "requestPermission failed", it)
        }
    }

    /** Copies [text] to the clipboard and injects Ctrl+V into the focused field. */
    fun typeText(text: String): Boolean {
        val context = appContext ?: return false
        if (text.isBlank()) return false
        val ready = status()
        if (ready != ShizukuStatus.READY) {
            DebugLog.w(TAG, "typeText skipped: $ready")
            return false
        }
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("VoicePad", text))
        val now = SystemClock.uptimeMillis()
        // Ctrl+V, not KEYCODE_PASTE: WebView and custom inputs (most messengers)
        // handle the shortcut but ignore the dedicated paste key.
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON)
        val up = KeyEvent(now, now + 30, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON)
        return inject(down) && inject(up)
    }

    private fun inject(event: InputEvent): Boolean = runCatching {
        val iim = inputManager()
        val method = iim.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
        method.invoke(iim, event, MODE_ASYNC) as Boolean
    }.getOrElse {
        DebugLog.w(TAG, "inject failed", it)
        false
    }

    /** The hidden IInputManager, wrapped so the call runs with Shizuku's shell identity. */
    private fun inputManager(): Any {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "input") as IBinder
        val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(binder))!!
    }

    private val onPermissionResult = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        DebugLog.i(TAG, "permission result code=$requestCode grant=$grantResult")
        statusChanged?.invoke()
    }

    private val onBinderReceived = Shizuku.OnBinderReceivedListener {
        DebugLog.i(TAG, "binder received")
        // A disruption can leave Shizuku running but unauthorized: re-ask so
        // auto-paste recovers without a manual trip to the Shizuku app.
        if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            runCatching { Shizuku.requestPermission(REQUEST_CODE) }
                .onFailure { DebugLog.w(TAG, "re-request permission failed", it) }
        }
        statusChanged?.invoke()
    }

    private val onBinderDead = Shizuku.OnBinderDeadListener {
        DebugLog.i(TAG, "binder dead")
        statusChanged?.invoke()
    }
}
