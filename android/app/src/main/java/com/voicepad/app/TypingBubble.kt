package com.voicepad.app

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.compose.ui.unit.dp
import com.voicepad.app.ui.ThemeMode
import com.voicepad.app.ui.VoicePadTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs

/**
 * A small floating capsule drawn over other apps while VoicePad listens for
 * Shizuku typing — an iOS-dictation-style bubble: a mic, a voice waveform that
 * pulses with the microphone level, and a "Listening…" label. Because it is a
 * [WindowManager] overlay it stays visible while the user is in whatever app
 * the text will be typed into. Needs "Display over other apps".
 */
object TypingBubble {
    private val level = MutableStateFlow(0f)
    private var view: View? = null
    private var manager: WindowManager? = null
    private var owner: OverlayLifecycleOwner? = null

    val isShowing: Boolean get() = view != null
    fun show(context: Context) {
        if (view != null) return
        val app = context.applicationContext
        val lifecycleOwner = OverlayLifecycleOwner().apply { start() }
        owner = lifecycleOwner
        val compose = ComposeView(app).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                VoicePadTheme(ThemeMode.DARK) {
                    val l by level.collectAsState()
                    Bubble(l)
                }
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (64 * app.resources.displayMetrics.density).toInt()
        }
        val wm = app.getSystemService(WindowManager::class.java)
        wm.addView(compose, params)
        manager = wm
        view = compose
    }

    /** 0..1 microphone level, animating the waveform. */
    fun setLevel(value: Float) {
        level.value = value.coerceIn(0f, 1f)
    }

    fun hide() {
        val v = view ?: return
        runCatching { manager?.removeView(v) }
        view = null
        manager = null
        level.value = 0f
        owner?.stop()
        owner = null
    }
}

@Composable
private fun Bubble(l: Float) {
    Surface(
        shape = RoundedCornerShape(50),
        color = Color(0xF0222228),
        contentColor = Color.White,
        shadowElevation = 8.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Icon(
                Icons.Default.Mic,
                contentDescription = null,
                tint = Color(0xFFFF5A5A),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Waveform(l)
            Spacer(Modifier.width(8.dp))
            Text("Listening…", style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** A few bars that pulse with [level], tallest in the middle, like a voice meter. */
@Composable
private fun Waveform(level: Float) {
    val smooth by animateFloatAsState(level, animationSpec = tween(120), label = "waveform")
    val bar = Color(0xFFFF5A5A)
    Canvas(Modifier.size(width = 22.dp, height = 16.dp)) {
        val count = 5
        val slot = size.width / (count * 2 - 1)
        val barWidth = slot
        val maxH = size.height
        for (i in 0 until count) {
            val mid = abs(i - (count - 1) / 2f) / ((count - 1) / 2f)
            val h = (0.25f + 0.75f * smooth * (1f - mid * 0.55f)) * maxH
            val x = i * (barWidth + slot)
            val y = (maxH - h) / 2
            drawRoundRect(bar, Offset(x, y), Size(barWidth, h), CornerRadius(barWidth / 2))
        }
    }
}

/**
 * A [LifecycleOwner] for the bubble's ComposeView, which lives in a window
 * rather than an activity. Kept RESUMED for as long as the bubble is shown,
 * so the waveform keeps animating even while VoicePad's activity sits behind
 * another app (the overlay's whole point).
 */
private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    fun start() {
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun stop() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}
