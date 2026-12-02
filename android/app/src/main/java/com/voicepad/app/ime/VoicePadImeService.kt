package com.voicepad.app.ime

import android.inputmethodservice.InputMethodService
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.voicepad.app.VoicePadApplication
import com.voicepad.app.data.Note
import com.voicepad.app.ui.ThemeMode
import com.voicepad.app.ui.VoicePadTheme

/**
 * VoicePad's keyboard: a two-tab IME. "Keys" is a raw keyboard with no
 * autocorrect for typing tokens dictation can't handle; "Notes" searches the
 * user's notes and pastes one into the focused field. Commits go through
 * InputConnection.commitText, so text lands where the cursor is in any app.
 */
class VoicePadImeService : InputMethodService() {
    private var owner: ImeLifecycleOwner? = null

    override fun onCreateInputView(): View {
        val app = application as VoicePadApplication
        val lifecycleOwner = ImeLifecycleOwner().apply { start() }
        owner = lifecycleOwner
        // Compose resolves the lifecycle owner from the IME window's decor view
        // (getWindow() returns a Dialog, not a Window), not from the ComposeView —
        // so set it on the decor view too.
        window?.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(lifecycleOwner)
            decor.setViewTreeSavedStateRegistryOwner(lifecycleOwner)
        }
        return ComposeView(this).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                VoicePadTheme(ThemeMode.DARK) {
                    // Surface provides the light-on-dark content colour; without it
                    // LocalContentColor stays black and every label is illegible.
                    Surface(color = MaterialTheme.colorScheme.background) {
                        val notes by app.controller.store.notes.collectAsState()
                        ImeRoot(notes)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        owner?.stop()
        owner = null
        super.onDestroy()
    }

    private fun commit(text: String) {
        currentInputConnection?.commitText(text, 1)
    }

    private fun delete() {
        currentInputConnection?.deleteSurroundingText(1, 0)
    }

    private fun close() {
        requestHideSelf(0)
    }

    @Composable
    private fun ImeRoot(notes: List<Note>) {
        var tab by remember { mutableStateOf(ImeTab.KEYS) }
        Column(Modifier.fillMaxWidth().height(280.dp)) {
            Row(Modifier.fillMaxWidth()) {
                TabButton("Keys", tab == ImeTab.KEYS) { tab = ImeTab.KEYS }
                TabButton("Notes", tab == ImeTab.NOTES) { tab = ImeTab.NOTES }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (tab) {
                    ImeTab.KEYS -> KeysTab(onCommit = ::commit, onDelete = ::delete, onClose = ::close)
                    ImeTab.NOTES -> NotesTab(notes = notes, onCommit = ::commit, onClose = ::close)
                }
            }
        }
    }
}

private enum class ImeTab { KEYS, NOTES }

@Composable
private fun RowScope.TabButton(label: String, selected: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.weight(1f)) {
        Text(
            label,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * An [InputMethodService] is not a LifecycleOwner, so a bare ComposeView here
 * has no ViewTreeLifecycleOwner (the same reason the typing bubble needed one).
 * Kept RESUMED while the keyboard is up.
 */
private class ImeLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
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
