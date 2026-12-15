package com.voicepad.app

import android.app.Application
import androidx.core.content.edit
import com.voicepad.app.conversation.ConversationController
import com.voicepad.app.data.NoteStore
import com.voicepad.app.glasses.GlassesController
import com.voicepad.app.shizuku.ShizukuInput
import com.voicepad.app.speech.AppMessages
import com.voicepad.app.speech.AppVoices
import com.voicepad.app.speech.LocalVoice
import com.voicepad.app.transcription.MlKitTranslationModels
import com.voicepad.app.transcription.ModelDownloads
import com.voicepad.app.transcription.ModelFolder
import com.voicepad.speechoutput.SpeechOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class VoicePadApplication : Application() {
    lateinit var controller: RecordingController
        private set
    lateinit var conversation: ConversationController
        private set
    lateinit var speech: SpeechOutput<LocalVoice>
        private set
    lateinit var glasses: GlassesController
        private set

    private val startup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        CrashGuard.init(this)
        DebugLog.init(this)
        ModelDownloads.excuseCrashes(this, RecordingController.savedLlmChoice(this))
        ShizukuInput.init(this)
        controller = RecordingController(this, NoteStore(filesDir))
        val speechPrefs = getSharedPreferences("speech", MODE_PRIVATE)
        speech = SpeechOutput(
            context = this,
            voices = AppVoices(this),
            messages = AppMessages,
            localVoicesEnabled = speechPrefs.getBoolean("useLocalVoices", true),
            onLocalVoicesChanged = { speechPrefs.edit { putBoolean("useLocalVoices", it) } },
            log = { message, error -> DebugLog.w("SpeechOutput", message, error) },
        )
        glasses = GlassesController(this)
        controller.glasses = glasses
        conversation = ConversationController(this, controller, speech, glasses)
        // Put the user's model folder in step: copy back what a reinstall lost
        // (ML Kit's translation packs included) and copy up anything installed
        // since the folder was chosen.
        startup.launch {
            runCatching { MlKitTranslationModels.restore(this@VoicePadApplication) }
            runCatching { ModelFolder.get(this@VoicePadApplication).saveAll() }
        }
    }
}
