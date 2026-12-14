package com.voicepad.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import com.voicepad.app.ui.Quiet
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.voicepad.app.audio.AudioArchive
import com.voicepad.app.audio.AudioInputs
import com.voicepad.app.audio.HumDetector
import com.voicepad.app.audio.InputDevice
import com.voicepad.app.audio.RecordingService
import com.voicepad.app.audio.WavFile
import com.voicepad.app.conversation.SpeakerEmbedder
import com.voicepad.app.conversation.SpeakerTranscript
import com.voicepad.app.data.AutoSplit
import com.voicepad.app.data.Backlog
import com.voicepad.app.data.DictionaryStore
import com.voicepad.app.data.LiveRewrite
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteCleanup
import com.voicepad.app.data.NoteMerge
import com.voicepad.app.data.ExtractionStatus
import com.voicepad.app.data.NoteExtraction
import com.voicepad.app.data.NoteTask
import com.voicepad.app.data.NoteTasks
import com.voicepad.app.llm.TaskPrompt
import com.voicepad.app.tasks.TaskReminders
import com.voicepad.app.tasks.TaskSignals
import com.voicepad.app.data.NoteRewrite
import com.voicepad.app.data.NoteStore
import com.voicepad.app.data.NoSpeechText
import com.voicepad.app.data.NoteTranslation
import com.voicepad.app.data.Revision
import com.voicepad.app.data.RevisionSource
import com.voicepad.app.data.TranscriptionStatus
import com.voicepad.app.data.TextSimilarity
import com.voicepad.app.data.TranscriptGuard
import com.voicepad.app.data.TranslationJoin
import com.voicepad.app.data.TranslationStatus
import com.voicepad.app.data.VocabularyCorrector
import com.voicepad.app.data.withTranscription
import com.voicepad.app.glasses.GlassesController
import com.voicepad.app.llm.DeviceSpecs
import com.voicepad.app.llm.LlmAdvice
import com.voicepad.app.llm.LlmChoice
import com.voicepad.app.llm.LlmEngine
import com.voicepad.app.shizuku.ShizukuInput
import com.voicepad.app.shizuku.ShizukuStatus
import com.voicepad.app.llm.Guidance
import com.voicepad.app.llm.LlmGuidance
import com.voicepad.app.llm.LlmModelManager
import com.voicepad.app.llm.LlmNpu
import com.voicepad.app.llm.LlmPrompt
import com.voicepad.app.llm.Residency
import com.voicepad.app.llm.createLlmEngine
import com.voicepad.app.transcription.AudioLevel
import com.voicepad.app.transcription.CapabilityDetector
import com.voicepad.app.transcription.CapabilityTier
import com.voicepad.app.transcription.AutoEngine
import com.voicepad.app.transcription.ChunkPlanner
import com.voicepad.app.transcription.ChunkPlanner.Span
import com.voicepad.app.transcription.EngineChoice
import com.voicepad.app.transcription.EnglishTranslator
import com.voicepad.app.transcription.FinalPass
import com.voicepad.app.transcription.LanguageTags
import com.voicepad.app.transcription.ModelDownloads
import com.voicepad.app.transcription.ModelManager
import com.voicepad.app.transcription.NpuGate
import com.voicepad.app.transcription.RtfWindow
import com.voicepad.app.transcription.SherpaEngine
import com.voicepad.app.transcription.SpeechDetector
import com.voicepad.app.transcription.SpeechEngine
import com.voicepad.app.transcription.SpokenLanguage
import com.voicepad.app.transcription.StepDownOffer
import com.voicepad.app.transcription.StepDownPrompt
import com.voicepad.app.transcription.Transcript
import com.voicepad.engine.LlamaModel
import com.voicepad.engine.Npu
import com.voicepad.app.transmit.AutoSend
import com.voicepad.app.transmit.KeyboardHost
import com.voicepad.app.transmit.KeyboardSend
import com.voicepad.app.transmit.KeyboardSendTimer
import com.voicepad.app.transmit.PendingKeyboardSend
import com.voicepad.app.transmit.ScanState
import com.voicepad.app.transmit.KeyboardSupport
import com.voicepad.app.transmit.SinkStatus
import com.voicepad.app.transmit.TypeOutcome
import com.voicepad.app.transmit.TypeResult
import com.voicepad.app.transmit.probeKeyboardSupport
import com.voicepad.app.transmit.quickKeyboardSupport
import com.voicepad.app.transmit.createKeyboardSink
import com.voicepad.app.ui.NoteTapAction
import com.voicepad.app.ui.SwipeLeftAction
import com.voicepad.app.ui.ThemeMode
import com.voicepad.capability.Speed
import com.voicepad.models.DamagedModelException
import com.voicepad.models.MobileData
import com.voicepad.models.MobileDataGate
import com.voicepad.recorder.AudioRecorder
import com.voicepad.recorder.AudioSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import org.json.JSONArray

/**
 * Owns the recorder and the speech engine and turns audio into text.
 *
 * Recordings are never thrown away because a model failed. Every note carries
 * a saved [TranscriptionStatus]; the audio stays on disk until it has text,
 * and notes that still need text are retried automatically whenever a model
 * becomes ready (up to [MAX_AUTO_ATTEMPTS] times, so a model that crashes the
 * app can't trap it in a loop) or on demand from the UI.
 *
 * Audio reaches the model in pieces chosen by a voice-activity detector
 * (Silero): silence is skipped, and pieces end at pauses (see [ChunkPlanner]).
 * While recording, each finished utterance is transcribed and committed as
 * soon as the pause after it is detected, and the utterance still being
 * spoken is re-transcribed every [TICK_MS] for the live preview. Committed
 * audio is dropped from memory (it is in the WAV), and saved recordings are
 * read from disk piece by piece, so length is limited only by storage.
 */

/**
 * Where a finished transcript is typed: this phone's focused field via Shizuku,
 * or the paired computer via the Bluetooth keyboard. The typing bubble's
 * Bluetooth icon toggles between the two.
 */
enum class TypingDestination { ON_DEVICE, BLUETOOTH }

/** When the floating widget (the typing bubble over other apps) is on screen. */
enum class WidgetMode(val label: String) {
    OFF("Off"),
    ALWAYS("Always"),
    WHILE_RECORDING("While recording"),
}

/**
 * How big the floating widget draws: Standard is the small capsule; Large is
 * wider, with bigger text and more lines, for reading at arm's length.
 */
enum class WidgetSize(val label: String) {
    STANDARD("Standard"),
    LARGE("Large"),
}

/**
 * How the microphone captures sound, from close speech to a distant loudspeaker.
 * Room modes record the whole room, even out loudness, and use Whisper turbo.
 */
enum class CaptureTuning(val label: String, val badge: String, val roomCapture: Boolean) {
    NEAR_FIELD("Near field", "", false),
    BACKGROUND("Background", "background voices", true),
    SPEAKER_ANNOUNCEMENTS("Speaker announcements", "announcements", true),
}

/**
 * The audio source the recorder should open for this tuning: the shared
 * recorder's [AudioSources] speak the same language, so the choice stays here
 * with the rest of the policy.
 */
fun CaptureTuning.sourceFor(context: Context): Int = when (this) {
    CaptureTuning.NEAR_FIELD -> AudioSources.NEAR_FIELD
    CaptureTuning.BACKGROUND -> AudioSources.roomSound(context)
    CaptureTuning.SPEAKER_ANNOUNCEMENTS -> AudioSources.SPEAKER
}

class RecordingController(
    private val context: Context,
    val store: NoteStore,
) {
    sealed interface EngineStatus {
        data object Idle : EngineStatus
        data class Loading(val progress: Double, val downloading: Boolean) : EngineStatus
        data object Ready : EngineStatus
        data class Failed(val message: String) : EngineStatus
    }

    sealed interface LlmStatus {
        data object Idle : LlmStatus
        data class Loading(val progress: Double, val downloading: Boolean) : LlmStatus
        data object Ready : LlmStatus
        data class Failed(val message: String) : LlmStatus
    }

    /** Progress of the first-run "pre-download models" flow. */
    sealed interface PreloadStatus {
        data object Idle : PreloadStatus
        data class Running(val progress: Double, val label: String) : PreloadStatus
    }

    /**
     * The on-device model's version of what is being said, shown under the live
     * transcript instead of a translation: [Status.WAITING] while the model loads
     * or thinks, [Status.WRITING] while the words arrive, then done.
     */
    data class LiveTransform(
        /** The finished part: the model's version of words already said, never redone. */
        val settled: String = "",
        /** The part being written now, for the words still being spoken. */
        val tail: String = "",
        val status: Status = Status.WAITING,
        /** The instruction being followed, e.g. "Clean dictation". */
        val label: String = "",
    ) {
        enum class Status { WAITING, WRITING, DONE, FAILED }

        /** Both parts as one piece of text. */
        val text: String get() = LiveRewrite.join(settled, tail)
    }

    data class UiState(
        val isRecording: Boolean = false,
        val startedAt: Long? = null,
        val liveText: String = "",
        /**
         * Conversation mode's live turn, surfaced in the floating widget while
         * conversation mode holds the microphone (notes aren't recording then).
         * Pushed by the conversation controller; see [setConversationLive].
         */
        val conversationLiveText: String = "",
        /** The live conversation turn's translation, or null while it's being made. */
        val conversationLiveTranslation: String? = null,
        val recordingNoteId: String? = null,
        /** The note open in the live editor (see [beginLiveEdit]), if any. */
        val liveEditNoteId: String? = null,
        /** That note's settled transcript, growing as speech is committed. */
        val liveEditCommitted: String = "",
        /** Words still being heard in it: shown, not yet editable. */
        val liveEditTail: String = "",
        /**
         * The New note action started the microphone for the note in the editor, so its
         * Cancel discards it instead of keeping its words as every other live edit does.
         * The sheet labels that button Discard and treats a swipe away as a save.
         * A lap of a recording already running is not new in this sense: nothing about
         * its editor is destructive.
         */
        val liveEditIsNew: Boolean = false,
        /** The microphone is closed for now (from the live editor); the recording carries on when it reopens. */
        val micPaused: Boolean = false,
        /**
         * Something else has the microphone — a call, another recorder, the system mute — with the
         * reason in words fit for the screen. Null while the microphone is ours. The recorder never
         * stops or pauses over it; the app only says so (see [RecordingController]'s onMicBusyChanged).
         */
        val micBusyReason: String? = null,
        /**
         * The step-down question on the bar while the model can't keep up: *"Can't keep up — switch
         * to X?"*, with the download it would cost in the same sentence. The app changes nothing
         * until the user taps Switch (see [RecordingController.acceptStepDown]); a decline takes
         * the question away and keeps the model.
         */
        val stepDownOffer: StepDownOffer? = null,
        val engineStatus: EngineStatus = EngineStatus.Idle,
        val engineChoice: EngineChoice = EngineChoice.PARAKEET_V3,
        /** Background voices (announcements, TV): room microphone, louder speech, Whisper turbo. */
        val captureTuning: CaptureTuning = CaptureTuning.NEAR_FIELD,
        /**
         * The model conversation mode runs on, when it differs from [engineChoice]
         * (SenseVoice for an East Asian pair). Null outside conversation mode.
         */
        val conversationEngine: EngineChoice? = null,
        /** Light, dark, pure black (OLED), or follow the phone. */
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        /** What a single tap on a note bubble does. */
        val noteTapAction: NoteTapAction = NoteTapAction.EDIT,
        /** What a swipe to the left on a note bubble does; a right swipe pins. */
        val swipeLeftAction: SwipeLeftAction = SwipeLeftAction.ARCHIVE,
        /** Half-folded with a horizontal hinge: transcript on top, controls below. */
        val tabletopLayout: Boolean = true,
        /** When a recording (or split part) finishes transcribing, copy it to the clipboard (with a toast). */
        val copyWhenDone: Boolean = true,
        /** Start a new note automatically after a silence or every few minutes. */
        val autoSplit: AutoSplit = AutoSplit.DEFAULT,
        /** The silence length for [autoSplit] when it is [AutoSplit.CUSTOM], in seconds. */
        val customSilenceSeconds: Int? = null,
        /** Delete "No speech detected" notes and their audio once they are this old. */
        val autoDeleteEmpty: NoteCleanup.AutoAge = NoteCleanup.AutoAge.OFF,
        /** Compress notes' audio (WAV → AAC) once they are this old. */
        val autoCompress: NoteCleanup.AutoAge = NoteCleanup.AutoAge.OFF,
        val autoDeleteAudio: NoteCleanup.AutoAge = NoteCleanup.AutoAge.OFF,
        /** Models already on the phone, for the quick switcher. */
        val installedEngines: Set<EngineChoice> = emptySet(),
        val autoRecordOnOpen: Boolean = true,
        val autoTranslate: Boolean = true,
        /** Save a copy of everything the app logs and toasts to an on-device file (Settings > Debug). */
        val debugLogEnabled: Boolean = false,
        /** Type each finished transcript into this device's focused field via Shizuku. */
        val shizukuTyping: Boolean = false,
        /** Whether Shizuku is running and authorized (see [ShizukuStatus]). */
        val shizukuStatus: ShizukuStatus = ShizukuStatus.UNKNOWN,
        /** Where finished transcripts are typed: this device (Shizuku) or a paired computer (Bluetooth). */
        val typingDestination: TypingDestination = TypingDestination.ON_DEVICE,
        /** When the floating widget shows over other apps. */
        val widgetMode: WidgetMode = WidgetMode.OFF,
        /** The widget annotates Chinese characters with inline pinyin, e.g. 汉hàn. */
        val widgetPinyin: Boolean = true,
        /** How big the floating widget draws (see [WidgetSize]). */
        val widgetSize: WidgetSize = WidgetSize.STANDARD,
        /** Hold the detected language for the whole sentence (Auto models). */
        val stableLanguage: Boolean = true,
        /**
         * Caption view: while recording, the notes give way to a full-screen
         * teleprompter of what's being said (large text, newest words brightest),
         * for reading speech rather than taking notes, e.g. for someone hard of hearing.
         */
        val captionView: Boolean = false,
        /** Mirror caption view onto the G1 glasses when a pair is available. */
        val captionGlasses: Boolean = true,
        /** Caption view's text size, in sp. */
        val captionTextSize: Int = DEFAULT_CAPTION_SIZE,
        /** OLED captions: a black field with rainbow shimmering text and almost nothing else. */
        val captionOled: Boolean = false,
        /** Refresh-rate cap while OLED captions show; VRR screens may drop to it and save power. */
        val captionHz: Int = DEFAULT_CAPTION_HZ,
        /** Tell voices apart in notes: a new "Speaker N:" paragraph when someone else talks. */
        val separateSpeakers: Boolean = false,
        /** The voice model behind [separateSpeakers], while it downloads/loads or if it failed; null once ready or unused. */
        val speakerModelStatus: String? = null,
        /** Preview with the fast SenseVoice-only pass; route fully at commit. */
        val quickPreview: Boolean = true,
        /** First launch with no models yet: offer to pre-download them now. */
        val showSetup: Boolean = false,
        /** Progress of the first-run pre-download (see [PreloadStatus]). */
        val preload: PreloadStatus = PreloadStatus.Idle,
        val errorMessage: String? = null,
        /** Microphones currently connected. */
        val inputDevices: List<InputDevice> = emptyList(),
        /** Spoken language pinned for every utterance, or Auto to let the model decide. */
        val spokenLanguage: SpokenLanguage = SpokenLanguage.AUTO,
        /** Chosen microphone's key; null means the phone picks (automatic). */
        val selectedInputKey: String? = null,
        /** Mic Android is actually recording from right now, if recording. */
        val activeInputName: String? = null,
        /** Translation of the note being recorded, updated as it is spoken. */
        val liveTranslation: NoteTranslation? = null,
        /** The on-device model's rewrite of what's being said, in place of the translation. */
        val liveTransform: LiveTransform? = null,
        /** Which part of a split recording is being recorded (1 = not split). */
        val partNumber: Int = 1,
        /** Stopped or split-off notes still being transcribed (the notification stays until 0). */
        val finishingCount: Int = 0,
        /**
         * Seconds of finished speech the recogniser has not transcribed yet, or 0
         * while it keeps up. Shown in the bar so a stalled model cannot pass for a
         * quiet room; see [Backlog].
         */
        val behindSeconds: Int = 0,
        /** Whether the phone is paired as a Bluetooth keyboard (type-as-keyboard). */
        val transmitStatus: SinkStatus = SinkStatus.UNAVAILABLE,
        /** Whether this device can be a Bluetooth keyboard at all; false hides the button. */
        val keyboardSupport: KeyboardSupport = KeyboardSupport.UNKNOWN,
        val transmitError: String? = null,
        /** What to do about model downloads on mobile data. */
        val cellularDownloads: MobileData = MobileData.ASK,
        /** What this phone can carry (see [CapabilityDetector]); the user may override it. */
        val capabilityTier: CapabilityTier = CapabilityTier.FULL,
        /** What the hardware check said, shown next to an override. */
        val detectedTier: CapabilityTier = CapabilityTier.FULL,
        /** Whether the on-device model runs at all: finding tasks in notes and,
         *  with [rewriteEnabled], rewriting text. */
        val llmEnabled: Boolean = false,
        /** Whether the model rewrites text; off, the model is used only for finding tasks. */
        val rewriteEnabled: Boolean = false,
        /** Whether task extraction reads every finished note, not just pinned ones. */
        val scanAllNotes: Boolean = false,
        /** What the task reader is doing right now, for the pinned screen's activity view. */
        val taskScan: com.voicepad.app.tasks.TaskScanState = com.voicepad.app.tasks.TaskScanState(),
        val llmStatus: LlmStatus = LlmStatus.Idle,
        val llmChoice: LlmChoice = LlmChoice.LFM2_5_1_2B,
        /** Instruction the LLM follows before typing (a preset or the user's own). */
        val typePrompt: String = LlmPrompt.DICTATION.instruction,
        /** Prompt 2: the laptop pad's second rewrite button. */
        val typePrompt2: String = LlmPrompt.CASUAL.instruction,
        /** Keep the screen on while the laptop (tabletop) view is showing. */
        val keepAwake: Boolean = false,
        /** What gets typed on the computer automatically. */
        val autoSend: AutoSend = AutoSend.ON_COPY,
        /**
         * Wait for a hum to confirm each auto-send instead of sending as soon as
         * a recording finishes: "uh huh" sends, silence leaves the note. Off,
         * auto-send behaves as before.
         */
        val confirmSendsByVoice: Boolean = false,
        /** While recording, a hum cuts the note and sends it at once (no confirm gate). */
        val detectDuringSpeech: Boolean = false,
        /** The note waiting for a vocal hum, while the confirm gate is armed. */
        val confirmingText: String? = null,
        /** When the confirm gate's window ends (epoch ms); drives the yellow timeout bar. */
        val confirmDeadline: Long? = null,
        /** User-written prompts, most recent first (presets aren't included). */
        val recentPrompts: List<String> = emptyList(),
        /** Name of the computer the keyboard is connected to. */
        val transmitHost: String? = null,
        /** Text is being transformed and/or typed on the paired host. */
        val isTyping: Boolean = false,
        /** Which version a keyboard send types by default (tap to override in the interstitial). */
        val keyboardSend: KeyboardSend = KeyboardSend.DEFAULT,
        /** Seconds the keyboard-send interstitial waits before sending the default. */
        val keyboardSendTimerSeconds: Int = KeyboardSendTimer.DEFAULT,
        /** A keyboard send waiting for the user to pick a version or the timer to run out. */
        val pendingSend: PendingKeyboardSend? = null,
        /** The model's rewrite of [pendingSend], once computed; null while it loads. */
        val pendingRewrite: String? = null,
        /** True when a rewrite was asked for and the model failed (or isn't loaded). */
        val pendingRewriteFailed: Boolean = false,
    ) {
        /**
         * The model actually in use: the conversation's own pick while conversation
         * mode runs, Whisper turbo while background voices is on.
         */
        val activeEngine: EngineChoice
            get() = conversationEngine ?: if (captureTuning.roomCapture) BACKGROUND_ENGINE else engineChoice

        /**
         * Keyboard mode: Bluetooth keyboard turned on (connected or on its way). Recording
         * turns blue instead of red, and tapping a note types it on the computer.
         */
        val keyboardMode: Boolean get() =
            transmitStatus == SinkStatus.CONNECTED || transmitStatus == SinkStatus.ADVERTISING ||
                transmitStatus == SinkStatus.REGISTERING
    }

    companion object {
        /** How long a Shizuku paste gets to read the clipboard before the next send replaces it. */
        const val SHIZUKU_PASTE_SETTLE_MS = 400L
        private const val TAG = "RecordingController"
        /** Longest audio one model call gets (Whisper's window is 30 s). */
        private const val MAX_CHUNK_SECONDS = 25.0
        /** With Whisper, utterances are batched until about this long before committing. */
        private const val WHISPER_BATCH_SECONDS = 15.0
        /** Context kept either side of detected speech. */
        private const val PAD_SECONDS = 0.25
        private val MAX_CHUNK = (MAX_CHUNK_SECONDS * AudioRecorder.SAMPLE_RATE).toInt()
        /**
         * How far behind the model may fall before live text is given up for the
         * rest of the note. Audio keeps recording to disk; the note finishes as
         * PENDING and is transcribed from the complete WAV afterwards, so a slow
         * model costs live text rather than an ever-growing heap.
         */
        private const val MAX_CATCH_UP = 10 * 60 * AudioRecorder.SAMPLE_RATE
        private val PAD = (PAD_SECONDS * AudioRecorder.SAMPLE_RATE).toInt()
        private const val TICK_MS = 1200L
        /** How often the "behind" notice is refreshed; independent of model calls. */
        private const val BACKLOG_TICK_MS = 500L
        /**
         * Shortest call that gets timed for the speed verdict. Below about a second the call's
         * fixed cost dominates its audio, so a two-word utterance would read as a slow phone.
         */
        private const val MIN_TIMED_AUDIO_MS = 1_000L
        /** No new audio for this long while recording means capture has stalled. */
        private const val NO_AUDIO_RESTART_MS = 15_000L
        const val MAX_AUTO_ATTEMPTS = 3
        /** Below this peak the microphone was hearing a room, not a voice: -40 dBFS. */
        private const val SILENT_PEAK = 0.01f
        const val DEFAULT_CAPTION_SIZE = 34
        val CAPTION_SIZES = 22..72
        /** How often the screen redraws in OLED caption mode, in Hz. */
        const val DEFAULT_CAPTION_HZ = 60
        val CAPTION_HZ = 5..120
        private const val AUTO_CLEANUP_INTERVAL_MS = 15 * 60 * 1000L
        /** How long the live transcript must hold still before the model is asked to rewrite it. */
        private const val LIVE_TRANSFORM_DEBOUNCE_MS = 900L
        /** A note longer than this is not rewritten: a small model would lose its thread. */
        private const val MAX_NOTE_REWRITE_CHARS = 4000
        /**
         * How long a model loaded for a rewrite the user asked for stays: long enough to ask
         * again without loading it twice, short enough that it is gone while they do something
         * else. The pinned page keeps it regardless (see [Residency]).
         */
        private const val LLM_IDLE_MS = 60_000L
        /**
         * Most robust to distant, noisy speech: in testing with echo and
         * background noise it made 10% word errors where Parakeet made 41%.
         */
        val BACKGROUND_ENGINE = EngineChoice.WHISPER_TURBO

        /** How long the vocal-confirm gate waits for a hum or a "no" before giving up. */
        private const val CONFIRM_TIMEOUT_MS = 5_000L
        /** How often the gate re-checks the mic and the transcript. */
        private const val CONFIRM_POLL_MS = 200L

        /** Whether the note model may use the NPU; off only if the user said so after a crash. */
        private const val LLM_NPU_KEY = "llmNpu"

        /** How long the note model waits for the NPU slot before settling for the CPU. */
        private const val SLOT_WAIT_MS = 3_000L

        /** How long an NPU load may take before the CPU takes the model (a fresh HTP loads in 1-4 s). */
        private const val NPU_LOAD_TIMEOUT_MS = 20_000L

        /** The LLM the user picked, or the default. */
        fun savedLlmChoice(context: Context): LlmChoice =
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("llmChoice", null)
                ?.let { runCatching { LlmChoice.valueOf(it) }.getOrNull() } ?: LlmChoice.LFM2_5_1_2B
    }

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val detectedTier = CapabilityDetector.detect(context)

    /** Holds big downloads back on mobile data; MainActivity shows its question. */
    val downloads = MobileDataGate(context) { _state.value.cellularDownloads }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder = AudioRecorder(context)
    private val modelDownloads = ModelDownloads.get(context)
    private val models = ModelManager(context)
    /** Qwen3-ASR re-transcribing each finished note before it's copied (Settings > Final pass). */
    val finalPass = FinalPass(context, models, scope, downloads::clear).also { pass ->
        // Which model the user's corrections side with, for the final-pass log.
        store.onUserRevision = { note -> scope.launch(Dispatchers.IO) { pass.log.userCorrected(note) } }
    }
    private val engineMutex = Mutex()
    /**
     * The speed verdict for the model in use: three finished turns averaging over 1.5× real
     * time is a phone that can't keep up (see [noteSpeechSpeed]). Cleared whenever the model
     * changes, so one model's slowness never steps down another.
     */
    private val rtfWindow = RtfWindow()

    /**
     * The step-down question the user has not answered yet (see [offerStepDown]).
     *
     * A slow phone is asked about, not acted on: this holds the question in front of the user and
     * changes nothing by itself. [acceptStepDown] is the only path that switches models — and the
     * only one that can start the lighter model's download.
     */
    private val stepDownPrompt = StepDownPrompt()
    private val inputs = AudioInputs(context)
    private val keyboard = createKeyboardSink(context)
    private val llmModels = LlmModelManager(context)
    private val deviceSpecs = DeviceSpecs.read(context)

    /** The user's dictionaries; the enabled ones correct every transcript. */
    val dictionaries = DictionaryStore(context.filesDir)
    @Volatile private var vocabulary = VocabularyCorrector(dictionaries.activeWords())

    private val _state = MutableStateFlow(
        UiState(
            engineChoice = prefs.getString("engine", null)
                ?.let { runCatching { EngineChoice.valueOf(it) }.getOrNull() }
                ?: EngineChoice.PARAKEET_V3,
            autoRecordOnOpen = prefs.getBoolean("autoRecord", true),
            autoTranslate = prefs.getBoolean("autoTranslate", true),
            debugLogEnabled = prefs.getBoolean("debugLogEnabled", false),
            shizukuTyping = prefs.getBoolean("shizukuTyping", false),
            shizukuStatus = ShizukuInput.status(),
            typingDestination = prefs.getString("typingDestination", null)
                ?.let { runCatching { TypingDestination.valueOf(it) }.getOrNull() } ?: TypingDestination.ON_DEVICE,
            // Before this setting, the widget came with Shizuku typing and stayed up between recordings.
            widgetMode = prefs.getString("widgetMode", null)
                ?.let { runCatching { WidgetMode.valueOf(it) }.getOrNull() }
                ?: if (prefs.getBoolean("shizukuTyping", false)) WidgetMode.ALWAYS else WidgetMode.OFF,
            widgetPinyin = prefs.getBoolean("widgetPinyin", true),
            widgetSize = prefs.getString("widgetSize", null)
                ?.let { runCatching { WidgetSize.valueOf(it) }.getOrNull() } ?: WidgetSize.STANDARD,
            spokenLanguage = runCatching {
                SpokenLanguage.valueOf(prefs.getString("spokenLanguage", null) ?: SpokenLanguage.AUTO.name)
            }.getOrDefault(SpokenLanguage.AUTO),
            captureTuning = prefs.getString("captureTuning", null)
                ?.let { runCatching { CaptureTuning.valueOf(it) }.getOrNull() }
                ?: if (prefs.getBoolean("backgroundVoices", false)) CaptureTuning.BACKGROUND else CaptureTuning.NEAR_FIELD,
            copyWhenDone = prefs.getBoolean("copyWhenDone", true),
            themeMode = prefs.getString("theme", null)
                ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM,
            tabletopLayout = prefs.getBoolean("tabletopLayout", true),
            keepAwake = prefs.getBoolean("keepAwake", false),
            noteTapAction = prefs.getString("noteTapAction", null)
                ?.let { runCatching { NoteTapAction.valueOf(it) }.getOrNull() } ?: NoteTapAction.EDIT,
            swipeLeftAction = prefs.getString("swipeLeftAction", null)
                ?.let { runCatching { SwipeLeftAction.valueOf(it) }.getOrNull() } ?: SwipeLeftAction.ARCHIVE,
            autoSplit = prefs.getString("autoSplit", null)
                ?.let { runCatching { AutoSplit.valueOf(it) }.getOrNull() } ?: AutoSplit.DEFAULT,
            customSilenceSeconds = prefs.getInt("customSilenceSeconds", -1).takeIf { it > 0 },
            autoDeleteEmpty = prefs.getString("autoDeleteEmpty", null)
                ?.let { runCatching { NoteCleanup.AutoAge.valueOf(it) }.getOrNull() } ?: NoteCleanup.AutoAge.OFF,
            autoCompress = prefs.getString("autoCompress", null)
                ?.let { runCatching { NoteCleanup.AutoAge.valueOf(it) }.getOrNull() } ?: NoteCleanup.AutoAge.OFF,
            autoDeleteAudio = prefs.getString("autoDeleteAudio", null)
                ?.let { runCatching { NoteCleanup.AutoAge.valueOf(it) }.getOrNull() } ?: NoteCleanup.AutoAge.OFF,
            stableLanguage = prefs.getBoolean("stableLanguage", true),
            quickPreview = prefs.getBoolean("quickPreview", true),
            separateSpeakers = prefs.getBoolean("separateSpeakers", false),
            captionView = prefs.getBoolean("captionView", false),
            captionGlasses = prefs.getBoolean("captionGlasses", true),
            captionTextSize = prefs.getInt("captionTextSize", DEFAULT_CAPTION_SIZE),
            captionHz = prefs.getInt("captionHz", DEFAULT_CAPTION_HZ).coerceIn(CAPTION_HZ),
            inputDevices = inputs.devices.value,
            selectedInputKey = prefs.getString("inputDevice", null),
            detectedTier = detectedTier,
            cellularDownloads = prefs.getString("cellularDownloads", null)
                ?.let { runCatching { MobileData.valueOf(it) }.getOrNull() } ?: MobileData.ASK,
            capabilityTier = prefs.getString("capabilityTier", null)
                ?.let { runCatching { CapabilityTier.valueOf(it) }.getOrNull() } ?: detectedTier,
            llmEnabled = prefs.getBoolean("llmEnabled", false),
            rewriteEnabled = prefs.getBoolean("rewriteEnabled", false),
            scanAllNotes = prefs.getBoolean("scanAllNotes", false),
            llmChoice = savedLlmChoice(context),
            typePrompt = prefs.getString("typePrompt", null)?.takeIf { it.isNotBlank() }?.let(LlmPrompt::migrate)
                ?: LlmPrompt.DICTATION.instruction,
            typePrompt2 = prefs.getString("typePrompt2", null)?.takeIf { it.isNotBlank() }?.let(LlmPrompt::migrate)
                ?: LlmPrompt.CASUAL.instruction,
            autoSend = prefs.getString("autoSend", null)
                ?.let { runCatching { AutoSend.valueOf(it) }.getOrNull() } ?: AutoSend.ON_COPY,
            confirmSendsByVoice = prefs.getBoolean("confirmSendsByVoice", false),
            detectDuringSpeech = prefs.getBoolean("detectDuringSpeech", false),
            keyboardSend = prefs.getString("keyboardSend", null)
                ?.let { runCatching { KeyboardSend.valueOf(it) }.getOrNull() } ?: KeyboardSend.DEFAULT,
            keyboardSendTimerSeconds = prefs.getInt("keyboardSendTimerSeconds", KeyboardSendTimer.DEFAULT)
                .coerceIn(KeyboardSendTimer.RANGE),
            recentPrompts = prefs.getString("recentPrompts", null)?.let { json ->
                runCatching {
                    val array = JSONArray(json)
                    List(array.length()) { array.getString(it) }
                }.getOrNull()
            }.orEmpty(),
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Live input level 0..1, polled by the UI. */
    val level: Float get() = recorder.level

    /** One call to the speech model, for Settings' look under the hood. */
    data class ModelCall(
        val engine: String?,
        val language: String?,
        val audioSeconds: Double,
        val millis: Long,
        val preview: Boolean,
        val at: Long,
    )

    /** The speech model's most recent call. */
    @Volatile
    var lastModelCall: ModelCall? = null
        private set

    /** The speech model is working on some audio right now. */
    val modelBusy: Boolean get() = engineMutex.isLocked

    /**
     * How much of the auto-split wait is left, polled by the UI for the marker
     * beside the record button: 1 = the wait just started, 0 = the next note is
     * due now. Null when no timer is running (auto-split off, not recording, or
     * nothing said in this note yet).
     */
    val autoSplitWait: Float?
        get() {
            val current = session ?: return null
            if (!_state.value.isRecording) return null
            return _state.value.autoSplit
                .waitLeft(current.origin, recorder.sampleCount, current.lastVoiceAt, AudioRecorder.SAMPLE_RATE, _state.value.customSilenceSeconds)
        }

    private var engine: SpeechEngine? = null
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var liveJob: Job? = null
    /** Debounced rewrite of the live transcript, and the model call behind it. */
    private var rewriteJob: Job? = null
    private var queueJob: Job? = null
    private var translateJob: Job? = null
    /** Notes already attempted since the app was last opened; failures wait for the next open. */
    private val translationTried = mutableSetOf<String>()
    private val translator by lazy { EnglishTranslator(context) }
    private var extractJob: Job? = null
    /** Pinned notes already read for tasks since the app was last opened (id:revision). */
    private val extractionTried = mutableSetOf<String>()
    private var llm: LlmEngine? = null
    private var llmLoadJob: Job? = null
    private var typingJob: Job? = null
    private var pendingSendJob: Job? = null
    /** The model's rewrite for the pending keyboard send (null result = unavailable). */
    private var pendingRewriteJob: Deferred<String?>? = null
    /** A commit in progress (it may be waiting on [pendingRewriteJob]). */
    private var commitSendJob: Job? = null
    /** True once [commitSendJob] has picked its text and is copying/typing it. */
    @Volatile private var commitSendTyping = false
    private val llmMutex = Mutex()

    /**
     * Where the note model may be hot: the pinned page, with the app in front of the user.
     * Both are set from the UI and the activity, and [reconcileResidency] does the rest.
     */
    @Volatile private var pinnedPageVisible = false
    @Volatile private var appInFront = true
    /** Lets an on-demand load go once the rewrite the user asked for has been idle a while. */
    private var llmIdleJob: Job? = null

    // Vocal confirmation gate (see armConfirmation): hum → send, silence → nothing.
    private var confirmJob: Job? = null
    private val humDetector = HumDetector()
    /** Tail of a 20 ms frame not yet a whole one, carried across reads. */
    private var humCarry = ShortArray(0)
    /** Recording position already fed to [humDetector]. */
    private var humFeedUpTo = 0
    /** Recording position when the confirm gate armed; its audio is discarded on resolve. */
    private var confirmArmPos = 0
    /** The note the confirm gate is holding, so a tap can send it (see [confirmByTap]). */
    private var confirmNoteId: String? = null
    /** Hears a hum while recording, to snip the note early (see [maybeSnipOnHum]). */
    private val liveHumDetector = HumDetector()
    private var liveHumCarry = ShortArray(0)
    private var liveHumFeedUpTo = 0

    /** One finished utterance (or chunk) of a live recording, with its translation. */
    private class LiveSegment(val text: String, val language: String?) {
        /** Language the translator settled on (the model's tag may be missing). */
        var detectedLanguage: String? = null
        var english: String? = null
        var romanization: String? = null
        var translated = false
        /** The model's version of this segment, once written. Never redone. */
        var rewritten: String? = null
    }

    /**
     * Live state of one note: the one being recorded, or one still finishing
     * its transcription after Stop or Split. Positions are in the recording
     * (the microphone stream), which runs on across splits.
     */
    private inner class LiveSession(val noteId: String, val origin: Int) {
        var committedText = ""
        var committedUpTo = origin
        /** Recording position fed to the speech detector so far. */
        var detectedUpTo = origin
        /** Last position at which the detector heard no speech; the current utterance began after it. */
        var quietAt = origin
        var detector: SpeechDetector? = newDetector()
        /** Finished utterances not yet committed. */
        val pending = mutableListOf<Span>()
        val languages = mutableListOf<String>()
        val engines = mutableListOf<String>()
        /**
         * Finished utterances. Copy-on-write: the audio thread appends here while the
         * live rewrite loop reads them, and a plain list threw
         * ConcurrentModificationException mid-rewrite.
         */
        val segments = java.util.concurrent.CopyOnWriteArrayList<LiveSegment>()
        var tail = LiveSegment("", null)
        /** Where this note's audio ends; null while it is still being recorded. */
        var end: Int? = null
        /** Last moment speech was heard in this note (null: nothing said yet). */
        var lastVoiceAt: Int? = null
        /** Ended with Stop (not a split). */
        var stoppedByUser = false
        /** Cut by a mid-recording hum, so it sends without the confirm gate. */
        var snipConfirmed = false
        /** Language latched for the in-progress utterance (Auto: Asian + English). */
        var latchedLanguage: String? = null
        /** [quietAt] last time we checked, to detect a new utterance. */
        var lastQuietAt = origin
        /** Speakers told apart for this note (null: the option was off when it started). */
        val speakers: SpeakerTranscript? = if (_state.value.separateSpeakers) SpeakerTranscript() else null
        /**
         * The model fell so far behind that live text was abandoned for this
         * note: audio is only written to disk, and the note is transcribed from
         * its complete WAV when it finishes.
         */
        var recordOnly = false
    }

    private var session: LiveSession? = null
    /** Sessions finishing their transcription after Stop or Split. */
    private val finishing = mutableSetOf<LiveSession>()
    private var tailTranslateJob: Job? = null
    private val liveTranslateMutex = Mutex()
    private var autoCleanupJob: Job? = null
    /** Notes whose audio failed to compress automatically; not retried until the app restarts. */
    private val autoCompressFailed = mutableSetOf<String>()

    init {
        // A download held for Wi-Fi says so once, rather than sitting at 0%.
        scope.launch {
            downloads.waiting.collect { w -> w?.let { toast("Waiting for Wi-Fi to download ${it.name}.", long = true) } }
        }
    }

    init {
        // Before anything records: repair what a crash or kill left behind.
        store.recoverAfterRestart()
        // Shizuku's binder and authorization can change at any time; reflect it in the UI.
        ShizukuInput.statusChanged = { _state.update { it.copy(shizukuStatus = ShizukuInput.status()) } }
        refreshInstalled()
        // First launch with nothing downloaded: offer to pre-download before
        // the app quietly starts fetching the active model.
        _state.update {
            it.copy(showSetup = !prefs.getBoolean("setupOffered", false) && it.installedEngines.isEmpty())
        }

        inputs.onDevicesChanged = {
            val before = _state.value.inputDevices.map { it.key }.toSet()
            _state.update { it.copy(inputDevices = inputs.devices.value) }
            // The chosen mic was just plugged back in mid-recording: switch to it.
            val key = _state.value.selectedInputKey
            val reconnected = key != null && key !in before && inputs.devices.value.any { it.key == key }
            if (_state.value.isRecording && reconnected) {
                recorder.setPreferredDevice(inputs.beginRecording(key))
            }
        }
        recorder.onRoutingChanged = {
            _state.update { it.copy(activeInputName = recorder.routedDeviceName) }
        }
        // Another app has taken the microphone, or the system muted it. The recorder keeps
        // recording (our audio just goes quiet); saying why is all this app does about it.
        recorder.onMicBusyChanged = { busy, reason ->
            DebugLog.w(TAG, "mic busy=$busy: ${reason ?: "clear"}")
            _state.update { it.copy(micBusyReason = if (busy) reason else null) }
        }

        // Only offer "type as keyboard" where the Bluetooth stack has the keyboard role.
        _state.update { it.copy(keyboardSupport = quickKeyboardSupport(context)) }
        scope.launch {
            val support = probeKeyboardSupport(context)
            if (support != _state.value.keyboardSupport) {
                DebugLog.i(TAG, "keyboard support: $support")
                _state.update { it.copy(keyboardSupport = support) }
            }
        }

        // The keyboard's one-off news: the computer dropped it, it's back, or it gave up.
        scope.launch { keyboard.notices.collect { toast(it, long = true) } }

        // Reflect the Bluetooth keyboard sink's state into the UI.
        scope.launch {
            keyboard.state.collect { s ->
                _state.update { it.copy(transmitStatus = s.status, transmitError = s.error, transmitHost = s.host) }
                // A failed registration is the stack saying it has no keyboard role:
                // ask again, which now answers from what that attempt recorded.
                if (s.status == SinkStatus.FAILED) {
                    val support = probeKeyboardSupport(context)
                    if (support != _state.value.keyboardSupport) {
                        _state.update { it.copy(keyboardSupport = support) }
                    }
                }
            }
        }

        // Translate whenever a note gets new text (transcription, edit, restore).
        scope.launch { store.notes.collect { processTranslations(); processExtractions() } }

        // Automatic clean-up: now, then every so often while the app is alive.
        scope.launch {
            while (isActive) {
                runAutoCleanup()
                delay(AUTO_CLEANUP_INTERVAL_MS)
            }
        }
        scope.launch {
            dictionaries.dictionaries.collect { vocabulary = VocabularyCorrector(dictionaries.activeWords()) }
        }
    }

    // region Microphone

    /** Chooses the mic to record from (null = automatic) and applies it immediately if recording. */
    fun setInputDevice(key: String?) {
        prefs.edit { putString("inputDevice", key) }
        _state.update { it.copy(selectedInputKey = key) }
        if (_state.value.isRecording) recorder.setPreferredDevice(inputs.beginRecording(key))
    }

    // endregion

    // region Engine

    fun setEngineChoice(choice: EngineChoice) {
        // A model the user picked by hand gets measured from scratch: the speed verdict that
        // stepped the last one down says nothing about this one.
        rtfWindow.reset()
        if (choice == _state.value.engineChoice) return
        // A question about the model we are leaving is moot.
        forgetStepDown()
        prefs.edit { putString("engine", choice.name) }
        _state.update { it.copy(engineChoice = choice) }
        // While background voices is on, Whisper turbo stays in use.
        if (!_state.value.captureTuning.roomCapture) loadEngine()
    }

    fun setAutoRecord(enabled: Boolean) {
        prefs.edit { putBoolean("autoRecord", enabled) }
        _state.update { it.copy(autoRecordOnOpen = enabled) }
    }

    /** Persists the on-device debug-log setting and applies it immediately. */
    fun setDebugLog(enabled: Boolean) {
        prefs.edit { putBoolean("debugLogEnabled", enabled) }
        _state.update { it.copy(debugLogEnabled = enabled) }
        DebugLog.setEnabled(enabled)
    }

    /**
     * Sets how the microphone captures sound. Room modes switch the mic source
     * right away (even mid-recording), normalise loudness, and use Whisper turbo.
     */
    fun setCaptureTuning(tuning: CaptureTuning) {
        if (tuning == _state.value.captureTuning) return
        // Room modes force another model: a question about the near-field one is moot.
        forgetStepDown()
        prefs.edit { putString("captureTuning", tuning.name) }
        _state.update { it.copy(captureTuning = tuning) }
        if (_state.value.isRecording) {
            recorder.switchSource(tuning.sourceFor(context))
            session?.let { s -> if (tuning.roomCapture) store.update(s.noteId) { it.copy(backgroundVoices = true) } }
        }
        loadEngine()
    }

    /**
     * Quick switcher: use [choice] from now on. The engine applies in near-field
     * tuning; room modes force Whisper turbo.
     */
    fun selectModel(choice: EngineChoice) {
        rtfWindow.reset()
        forgetStepDown()
        prefs.edit { putString("engine", choice.name) }
        _state.update { it.copy(engineChoice = choice) }
        loadEngine()
    }

    private fun refreshInstalled() =
        _state.update { s -> s.copy(installedEngines = EngineChoice.entries.filter(models::isInstalled).toSet()) }

    /**
     * Pins the spoken language (or returns to Auto). The models take the language
     * when they load, so a change reloads the engine.
     */
    fun setSpokenLanguage(language: SpokenLanguage) {
        if (_state.value.spokenLanguage == language) return
        prefs.edit { putString("spokenLanguage", language.name) }
        _state.update { it.copy(spokenLanguage = language) }
        loadEngine()
    }

    fun setStableLanguage(enabled: Boolean) {
        prefs.edit { putBoolean("stableLanguage", enabled) }
        _state.update { it.copy(stableLanguage = enabled) }
    }

    fun setQuickPreview(enabled: Boolean) {
        prefs.edit { putBoolean("quickPreview", enabled) }
        _state.update { it.copy(quickPreview = enabled) }
    }

    /** Pushes the microphone level to the floating bubble while it is shown. */
    private var bubbleLevelJob: Job? = null

    /** The G1 glasses, wired after construction; caption mode mirrors the newest words onto them. */
    var glasses: GlassesController? = null
        set(value) {
            field = value
            applyCaptionGlasses()
        }

    /** Starts or stops the glasses' view of caption mode, following [UiState.captionView]. */
    private fun applyCaptionGlasses() {
        val g = glasses ?: return
        if (_state.value.captionView && _state.value.captionGlasses) {
            g.followCaptions(_state.map { it.liveText })
        } else {
            g.stop()
        }
    }

    /** Turns the G1 on or off for caption view (the disconnect/connect control). */
    fun setCaptionGlasses(enabled: Boolean) {
        prefs.edit { putBoolean("captionGlasses", enabled) }
        _state.update { it.copy(captionGlasses = enabled) }
        applyCaptionGlasses()
    }

    fun setCaptionView(enabled: Boolean) {
        prefs.edit { putBoolean("captionView", enabled) }
        _state.update { it.copy(captionView = enabled) }
        applyCaptionGlasses()
    }

    fun setCaptionTextSize(size: Int) {
        val clamped = size.coerceIn(CAPTION_SIZES)
        prefs.edit { putInt("captionTextSize", clamped) }
        _state.update { it.copy(captionTextSize = clamped) }
    }

    /** OLED captions: black field, pastel ripple, the bare minimum else. A mode for the
     *  recording (the CC button in the top bar opens it), not a setting, so it is not kept. */
    fun setCaptionOled(enabled: Boolean) {
        _state.update { it.copy(captionOled = enabled) }
    }

    /** How often OLED captions redraw (and cap the display's refresh rate at the same time). */
    fun setCaptionHz(hz: Int) {
        val clamped = hz.coerceIn(CAPTION_HZ)
        prefs.edit { putInt("captionHz", clamped) }
        _state.update { it.copy(captionHz = clamped) }
    }

    /**
     * Separate speakers in notes. Takes effect from the next note (the one being
     * recorded keeps how it started); re-transcribe an older note to label it.
     */
    fun setSeparateSpeakers(enabled: Boolean) {
        prefs.edit { putBoolean("separateSpeakers", enabled) }
        _state.update { it.copy(separateSpeakers = enabled, speakerModelStatus = null) }
        if (enabled) {
            ensureSpeakerModel()
        } else {
            speakerJob?.cancel()
            val model = speakerEmbedder
            speakerEmbedder = null
            // Release under the lock so an embedding in flight finishes first.
            if (model != null) scope.launch { speakerMutex.withLock { model.release() } }
        }
    }

    /** Closes the first-run setup and continues with the normal start-up. */
    fun dismissSetup() {
        preloadJob?.cancel()
        prefs.edit { putBoolean("setupOffered", true) }
        _state.update { it.copy(showSetup = false, preload = PreloadStatus.Idle) }
        appBecameActive()
    }

    /**
     * First-run setup: downloads every model in [choices] (skipping ones
     * already on the phone) so they work offline. Reports progress through
     * [UiState.preload] and resumes the normal start-up when done.
     */
    fun preloadModels(choices: Collection<EngineChoice>) {
        if (_state.value.preload is PreloadStatus.Running) return
        val targets = choices.distinct().filterNot(models::isInstalled)
        preloadJob?.cancel()
        if (targets.isEmpty()) {
            prefs.edit { putBoolean("setupOffered", true) }
            _state.update { it.copy(showSetup = false, preload = PreloadStatus.Idle) }
            appBecameActive()
            return
        }
        preloadJob = scope.launch {
            val failures = mutableListOf<String>()
            var done = 0
            modelDownloads.together("Speech models") { together ->
                for (choice in targets) {
                    _state.update { it.copy(preload = PreloadStatus.Running(done.toDouble() / targets.size, choice.displayName)) }
                    try {
                        models.install(choice, { together.clear { downloads.clear(it.displayName, it.sizeMb) } }) { p ->
                            _state.update { it.copy(preload = PreloadStatus.Running((done + p) / targets.size, choice.displayName)) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        failures += "${choice.displayName}: ${e.message ?: e}"
                    }
                    done++
                }
            }
            refreshInstalled()
            prefs.edit { putBoolean("setupOffered", true) }
            _state.update { it.copy(showSetup = false, preload = PreloadStatus.Idle) }
            if (failures.isEmpty()) {
                toast("Models are ready to use offline.")
            } else {
                toast("Some models couldn't be downloaded.", long = true)
            }
            appBecameActive()
        }
    }

    fun loadEngine() {
        // First run: the walkthrough decides which model to fetch, and when.
        if (_state.value.showSetup) return
        val choice = _state.value.activeEngine
        // A large model closed the app last time and the user hasn't answered yet: don't load it unasked.
        if (CrashGuard.Risky.HEAVY_ASR in CrashGuard.crashedDuring && CapabilityDetector.hasLighterRung(choice)) {
            setStatus(EngineStatus.Failed("Held back: the app closed while transcribing with this model last time."))
            return
        }
        loadJob?.cancel()
        loadJob = scope.launch {
            val old = engineMutex.withLock { engine.also { engine = null } }
            // Freeing a model can take a while; never on the main thread.
            if (old != null) releaseOffMain(old::release)
            val downloading = !models.isInstalled(choice)
            setStatus(EngineStatus.Loading(0.0, downloading))
            var installed = false
            try {
                models.install(choice, { downloads.clear(it.displayName, it.sizeMb) }) { p ->
                    scope.launch { if (_state.value.activeEngine == choice) setStatus(EngineStatus.Loading(p, true)) }
                }
                installed = true
                setStatus(EngineStatus.Loading(1.0, false))
                val loaded = withContext(Dispatchers.Default) { createEngine(choice) }
                engineMutex.withLock { engine = loaded }
                setStatus(EngineStatus.Ready)
                refreshInstalled()
                processQueue()
                // The page may have changed while this loaded: the models follow the user.
                reconcileResidency()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A model that won't load should not stick around; a broken-off download continues next time.
                if (installed) models.discard(choice)
                setStatus(EngineStatus.Failed(e.message ?: e.toString()))
            }
        }
    }

    private fun createEngine(choice: EngineChoice): SpeechEngine {
        val spoken = _state.value.spokenLanguage
        return if (choice.kind == EngineChoice.Kind.AUTO) {
            AutoEngine(
                parakeet = SherpaEngine(
                    EngineChoice.PARAKEET_V3,
                    models.directory(EngineChoice.PARAKEET_V3),
                    spoken,
                ),
                senseVoice = SherpaEngine(
                    EngineChoice.SENSE_VOICE,
                    models.directory(EngineChoice.SENSE_VOICE),
                    spoken,
                ),
                forced = spoken,
            )
        } else {
            SherpaEngine(choice, models.directory(choice), spoken)
        }
    }

    /** The bundled voice-activity detector, or null if it can't load (then whole stretches are used). */
    private fun newDetector(): SpeechDetector? =
        runCatching { SpeechDetector(context.assets) }.getOrNull()

    /**
     * One utterance per model call when separating speakers, so every piece of text
     * has a single voice to fingerprint (Whisper would otherwise pack several).
     */
    private val grouping get() =
        if (_state.value.separateSpeakers) ChunkPlanner.Grouping.UTTERANCES
        else engine?.grouping ?: ChunkPlanner.Grouping.UTTERANCES

    private fun setStatus(status: EngineStatus) = _state.update { it.copy(engineStatus = status) }

    private val engineReady get() = _state.value.engineStatus == EngineStatus.Ready

    /** Runs one model call at a time on a background thread. */
    private suspend fun transcribe(
        samples: FloatArray,
        languageHint: String? = null,
        preview: Boolean = false,
        normalize: Boolean = _state.value.captureTuning.roomCapture,
    ): Transcript {
        var tooSlow: EngineChoice? = null
        val transcript = engineMutex.withLock {
            val current = engine ?: throw IllegalStateException("The model isn't loaded.")
            withContext(Dispatchers.Default) {
                val started = android.os.SystemClock.elapsedRealtime()
                val result = current.transcribe(if (normalize) AudioLevel.normalize(samples) else samples, languageHint, preview)
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                lastModelCall = ModelCall(
                    engine = result.engine,
                    language = result.language,
                    audioSeconds = samples.size.toDouble() / AudioRecorder.SAMPLE_RATE,
                    millis = elapsed,
                    preview = preview,
                    at = System.currentTimeMillis(),
                )
                // Is this model keeping up? (A preview pass is not a finished turn, so it isn't timed.)
                if (!preview) tooSlow = noteSpeechSpeed(samples.size, elapsed)
                // A decoder loop is cut here, before it reaches a note, a translation or
                // a typed-out word; the audio is measured, not guessed, from the samples
                // this call actually saw.
                val text = TranscriptGuard.clean(result.text, samples.size.toDouble() / AudioRecorder.SAMPLE_RATE)
                if (text != result.text) {
                    val seconds = samples.size / AudioRecorder.SAMPLE_RATE
                    DebugLog.i(TAG, "transcript guard: ${result.text.length} chars -> ${text.length} for ${seconds}s of audio")
                }
                // The user's dictionary words, spelled their way.
                result.copy(text = vocabulary.correct(text))
            }
        }
        // Outside the model lock: the question the UI shows is state, and answering it reloads
        // the engine, which wants that lock.
        tooSlow?.let(::offerStepDown)
        return transcript
    }

    /**
     * Feeds one finished call's real-time factor to the running model's window (the rule is the
     * shared [Speed.tooSlow]: the last three turns averaging over 1.5× real time). Returns the
     * model to ask the user about when the phone is too slow for it, else null.
     *
     * Only calls that took at least [MIN_TIMED_AUDIO_MS] of audio count: below that, the call's
     * fixed overhead dominates and a three-word utterance would look slow on any phone.
     */
    private fun noteSpeechSpeed(sampleCount: Int, elapsedMs: Long): EngineChoice? {
        val audioMs = sampleCount * 1000L / AudioRecorder.SAMPLE_RATE
        if (audioMs < MIN_TIMED_AUDIO_MS) return null
        val s = _state.value
        // Background voices and conversation mode load a model for the situation, not for the
        // setting: stepping the setting down would not change what is running, so don't pretend.
        val engine = s.activeEngine
        if (engine != s.engineChoice) return null
        val rtf = Speed.realTimeFactor(audioMs, elapsedMs)
        if (!rtfWindow.record(engine, rtf)) return null
        DebugLog.i(TAG, "$engine took ${elapsedMs}ms for ${audioMs}ms of audio (${"%.2f".format(rtf)}× real time)")
        return engine
    }

    /**
     * Asks whether to step [from] down a rung because it can't keep up — and says what saying yes
     * costs, download included.
     *
     * Nothing switches here: the question goes on the bar and waits for the user, and
     * [acceptStepDown] is the only path that changes the model (and the only one that can start the
     * lighter model's download, still behind the mobile-data question). Asking costs the user
     * nothing, so the app never spends their data or their model choice on its own guess.
     *
     * When nothing lighter still understands what the user speaks, there is no question to ask: the
     * backlog notice ("N s behind") is already saying the phone is behind, and a step down that
     * transcribes French as English would be a worse answer than being slow.
     */
    private fun offerStepDown(from: EngineChoice) {
        val languages = spokenLanguages()
        val offer = CapabilityDetector.stepDownOffer(from, languages, models::isInstalled)
        if (offer == null) {
            DebugLog.i(TAG, "$from is too slow, but nothing lighter keeps $languages — keeping it")
            return
        }
        // Asked once per model: the answer, or a question still on screen, is not repeated.
        if (!stepDownPrompt.ask(offer)) return
        // State is safe to update from this coroutine: the bar collects it on the main thread.
        _state.update { it.copy(stepDownOffer = offer) }
        DebugLog.i(TAG, "$from can't keep up — asking to switch to ${offer.to} (downloads=${offer.downloads})")
    }

    /** The user said yes: step down now, with the same Lite lock the crash downgrade leaves behind. */
    fun acceptStepDown() {
        val offer = stepDownPrompt.accept() ?: return
        _state.update { it.copy(stepDownOffer = null) }
        // A question about a model that is no longer running: nothing to do.
        if (offer.from != _state.value.engineChoice) return
        // The model change persists on its own; Lite mode keeps the heavy ones from being
        // suggested again, which is the same lock the crash downgrade leaves behind. Loading the
        // lighter model downloads it if it isn't here yet, which the prompt already said.
        setCapabilityTier(CapabilityTier.LITE)
        setEngineChoice(offer.to)
        toast(CapabilityDetector.switchNotice(offer.from, offer.to), long = true)
    }

    /** The user said no: the model stays, the question goes away, and it is not asked again. */
    fun declineStepDown() {
        val offer = stepDownPrompt.offer ?: return
        stepDownPrompt.decline()
        _state.update { it.copy(stepDownOffer = null) }
        DebugLog.i(TAG, "step down declined — keeping $offer.from")
    }

    /** Whatever was being asked is about a model that is no longer the one in use. */
    private fun forgetStepDown() {
        stepDownPrompt.reset()
        hideStepDown()
    }

    /** Takes the question off the bar, keeping the answer it got (the user is not asked again). */
    private fun hideStepDown() {
        if (_state.value.stepDownOffer != null) _state.update { it.copy(stepDownOffer = null) }
    }

    /** The languages a step down has to keep: the pinned one, plus what this note has heard. */
    private fun spokenLanguages(): Set<String> = CapabilityDetector.spokenLanguages(
        pinned = _state.value.spokenLanguage.code,
        heard = session?.languages.orEmpty() + listOfNotNull(lastModelCall?.language),
    )

    // endregion

    // region Recording

    /** Called whenever the app comes to the foreground. */
    fun appBecameActive() {
        // First launch with no models: the setup sheet takes over. Don't
        // quietly start downloading the active model or recording under it.
        if (_state.value.showSetup) return
        // Recording first: opening the app to record is the latency that matters, so
        // nothing below runs until the microphone is live. Everything else here —
        // translations, the model, the queue for saved audio — can wait for it.
        val s = _state.value
        val canRecord = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (s.autoRecordOnOpen && !s.isRecording && !conversationActive && canRecord) start()
        translationTried.clear()
        processTranslations()
        extractionTried.clear()
        processExtractions()
        // The models follow where the user is: the speech model in the app, the note model on
        // the pinned page (see [Residency]). Notes waiting for transcription go when it's ready.
        reconcileResidency()
        if (engine != null) processQueue()
        finalPass.prepare()
    }

    fun toggle() {
        if (_state.value.isRecording) stop() else start()
    }

    fun start() {
        val s = _state.value
        if (s.isRecording || conversationActive) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showError("Microphone access is needed to record.")
            return
        }
        cancelConfirmation()
        // The speech model steps aside while the pinned page is open (see [Residency]); capture
        // gets it back before the first words are read, so a recording started there still
        // has live text.
        if (engine == null && loadJob?.isActive != true) loadEngine()
        val fileName = "${UUID.randomUUID()}.wav"
        try {
            // A chosen mic that isn't connected falls back to the phone's default.
            val preferred = inputs.beginRecording(s.selectedInputKey)
            recorder.start(File(store.recordingsDir, fileName), preferred, s.captureTuning.sourceFor(context))
        } catch (e: Throwable) {
            inputs.endRecording()
            showError(e.message ?: "Could not start recording.")
            return
        }
        RecordingService.start(context)
        if (s.separateSpeakers) ensureSpeakerModel()
        beginNote(fileName, origin = 0, part = 1)
        _state.update { it.copy(isRecording = true, errorMessage = null) }
        showTypingBubble()
        DebugLog.i(TAG, "start: recording from ${s.selectedInputKey ?: "default input"}")
        liveJob = scope.launch {
            // A loop of its own, never the one below: that one waits on the model,
            // so a stalled call would freeze the very number meant to reveal it —
            // and by the time the call returned its audio would be committed and
            // the count back at 0. A child, so stopping cancels it with the rest.
            launch {
                // Watchdog state: a stalled AudioRecord keeps its state but
                // delivers nothing, and only a new one brings the audio back.
                var lastCount = recorder.sampleCount
                var lastAdvanceAt = android.os.SystemClock.elapsedRealtime()
                while (isActive) {
                    delay(BACKLOG_TICK_MS)
                    session?.let { publishBacklog(it) }
                    val count = recorder.sampleCount
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    if (count != lastCount) {
                        lastCount = count
                        lastAdvanceAt = nowMs
                    } else if (nowMs - lastAdvanceAt >= NO_AUDIO_RESTART_MS &&
                        _state.value.isRecording && recorder.isRunning && !recorder.isPaused
                    ) {
                        DebugLog.w(TAG, "no audio for ${NO_AUDIO_RESTART_MS / 1000} s — restarting capture")
                        // Retries at most once per interval: the clock is reset
                        // below even if the restart itself fails to help.
                        lastAdvanceAt = nowMs
                        withContext(Dispatchers.IO) { recorder.restartCapture() }
                    }
                }
            }
            while (isActive) {
                delay(TICK_MS)
                val current = session ?: continue
                when {
                    // Live text was given up for this note; its audio goes to disk only.
                    current.recordOnly -> Unit
                    engineReady -> processLive(current)
                    else -> feedDetector(current, recorder.sampleCount, final = false)
                }
                // Again after [processLive]: a short note may only now have its first words.
                considerEarlyPass(current)
                maybeAutoSplit(current)
                maybeSnipOnHum()
                // Not only after a commit: in a long silence there is none, and memory would grow.
                freeCommittedAudio()
            }
        }
    }

    /** Creates the note (saved before any audio arrives, so a crash can always find it) and its live session. */
    private fun beginNote(fileName: String, origin: Int, part: Int) {
        val note = Note(
            audioFileName = fileName,
            status = TranscriptionStatus.RECORDING,
            backgroundVoices = _state.value.captureTuning.roomCapture,
        )
        store.add(note)
        session = LiveSession(note.id, origin)
        tailTranslateJob?.cancel()
        _state.update {
            it.copy(
                startedAt = System.currentTimeMillis(),
                liveText = "",
                liveTranslation = null,
                liveTransform = null,
                recordingNoteId = note.id,
                partNumber = part,
                behindSeconds = 0,
            )
        }
    }

    /**
     * Like a stopwatch lap: ends the current note and starts a new one at this
     * exact moment. The microphone keeps running, so nothing is lost between
     * the two; the finished note transcribes in the background.
     */
    // region Live edit
    //
    // Tapping the words being transcribed opens them in an editor while you keep
    // talking: settled words go in at the cursor. While it's open, that note is
    // held (nothing goes to the clipboard or keyboard) until it's saved, saved
    // and sent, or cancelled.

    enum class LiveEditOutcome { SAVE, SAVE_AND_SEND, CANCEL }

    /** Notes opened in the editor never send themselves; only Save & Send does. */
    private val heldNotes = mutableSetOf<String>()
    /** Other notes that finished while the editor was open, sent once it closes. */
    private val deferredSends = mutableListOf<String>()

    /** Opens the note being recorded in the live editor. False when there's nothing to edit or it's already open. */
    fun beginLiveEdit(): Boolean {
        val s = session ?: return false
        if (_state.value.liveEditNoteId != null || !_state.value.isRecording) return false
        heldNotes += s.noteId
        _state.update { it.copy(liveEditNoteId = s.noteId, liveEditCommitted = s.committedText, liveEditTail = s.tail.text) }
        return true
    }

    /** How the note open in the editor was begun: see [startLiveNote] and [splitLiveNote]. */
    private enum class LiveNoteStart {
        /**
         * The New note action started the microphone for it: Save stops recording and keeps
         * it, Cancel (or a save with nothing said) stops and discards it, saying so.
         */
        RECORDING,

        /**
         * A lap of a recording already running: nothing here may stop the microphone or
         * delete audio — closing the editor laps again into the next note and this one
         * keeps everything said into it.
         */
        LAP,
    }

    /** Set while the editor holds a note the New note action began. */
    private var liveNoteStart: LiveNoteStart? = null

    /**
     * The New note action with nothing recording: starts the microphone and opens the live
     * editor on the note that began with it, so the note is written by voice from an empty
     * field. Save and Save & Send keep it (and stop); Cancel — or a save with nothing said —
     * stops and throws it away, and a toast says so.
     *
     * False when it can't start: already recording (use [splitLiveNote]), already editing,
     * or the microphone didn't start (start said why).
     */
    fun startLiveNote(): Boolean {
        val s = _state.value
        if (s.isRecording || s.liveEditNoteId != null) return false
        start()
        // start() starts the note and its session synchronously (beginNote); if it failed
        // there is no session to open.
        val started = _state.value
        if (!started.isRecording || started.recordingNoteId == null || session == null) return false
        return openLiveNote(LiveNoteStart.RECORDING)
    }

    /**
     * The New note action while a recording is already running: laps it (see [split]) so the
     * words said so far stay in the note before it, and opens the new, empty note in the live
     * editor. The microphone is never stopped for this: whatever closes the editor — Save,
     * Cancel or a swipe away — laps again into the next note, and this one keeps everything
     * said into it.
     */
    fun splitLiveNote(): Boolean {
        val s = _state.value
        if (s.liveEditNoteId != null) return false
        if (!s.isRecording) return startLiveNote()
        split()
        val after = _state.value
        if (!after.isRecording || after.recordingNoteId == null || session == null) return false
        return openLiveNote(LiveNoteStart.LAP)
    }

    private fun openLiveNote(start: LiveNoteStart): Boolean {
        liveNoteStart = start
        // The sheet reads this: only a note the New note action started the microphone for
        // has a destructive Cancel, so only it says Discard and saves on a swipe away.
        _state.update { it.copy(liveEditIsNew = start == LiveNoteStart.RECORDING) }
        if (beginLiveEdit()) return true
        liveNoteStart = null
        _state.update { it.copy(liveEditIsNew = false) }
        return false
    }

    /**
     * Closes the editor. Save keeps [text] as the note's text; Save & Send also copies it and
     * types it where auto-send would; Cancel keeps the transcript and sends nothing. Either
     * way the note ends here (the recording laps into a new one) and never sends itself. The
     * one exception is a note the New note action started the microphone for: there Cancel
     * (or a save with nothing said) stops recording and discards it, and a toast says so —
     * see [endStartedNote].
     */
    fun endLiveEdit(outcome: LiveEditOutcome, text: String) {
        val noteId = _state.value.liveEditNoteId ?: return
        val began = liveNoteStart
        liveNoteStart = null
        // Recording carries on into a new note, so a mic closed for editing opens again.
        setMicPaused(false)
        _state.update { it.copy(liveEditNoteId = null, liveEditCommitted = "", liveEditTail = "", liveEditIsNew = false) }
        val edited = text.trim()
        if (began == LiveNoteStart.RECORDING) {
            endStartedNote(noteId, outcome, edited)
            return
        }
        // A lap of a recording already running — or any ordinary live edit (began == null) —
        // ends exactly as it always did. The microphone was never stopped for the editor, so
        // nothing here may stop it: that would lose everything said since the lap.
        endHeldNote(noteId, outcome, edited)
    }

    /**
     * Closes the editor on a note being recorded into — an ordinary live edit, or a lap the
     * New note action took. The microphone keeps running: it laps again into a new note, this
     * one keeps everything said into it, and nothing is deleted, whatever was chosen. Cancel
     * keeps its words and sends nothing; a save with nothing said says so instead of saving
     * an empty revision.
     */
    private fun endHeldNote(noteId: String, outcome: LiveEditOutcome, edited: String) {
        if (_state.value.isRecording && _state.value.recordingNoteId == noteId) split()
        // Notes held back while the editor was open go first, in order.
        val waiting = deferredSends.toList()
        deferredSends.clear()
        waiting.forEach { id -> queueSend { finishOrConfirm(id) } }
        if (outcome == LiveEditOutcome.CANCEL) return
        if (edited.isEmpty()) {
            toast("Nothing to save")
            return
        }
        store.addRevision(noteId, edited, RevisionSource.EDIT)
        if (outcome == LiveEditOutcome.SAVE) {
            toast("Saved, not sent")
        } else {
            queueSend { copyWhenDone(noteId, edited) }
        }
    }

    /**
     * Closes the editor on the note the New note action started the microphone for. Save keeps
     * the words and then stops (that recording has nothing left to record). Cancel — and Save
     * with nothing said — stops recording and discards the note, so no empty note is left
     * behind; either way a toast says what happened, because the note and any audio not yet
     * transcribed go with it.
     */
    private fun endStartedNote(noteId: String, outcome: LiveEditOutcome, edited: String) {
        // Notes held back while the editor was open go first, in order.
        val waiting = deferredSends.toList()
        deferredSends.clear()
        waiting.forEach { id -> queueSend { finishOrConfirm(id) } }
        if (outcome == LiveEditOutcome.CANCEL || edited.isEmpty()) {
            discardRecording(noteId)
            toast(if (outcome == LiveEditOutcome.CANCEL) "Note discarded" else "Nothing to save")
            return
        }
        // The user's words stay current; the final transcription goes behind them.
        store.addRevision(noteId, edited, RevisionSource.EDIT)
        stop()
        if (outcome == LiveEditOutcome.SAVE) {
            toast("Saved, not sent")
        } else {
            queueSend { copyWhenDone(noteId, edited) }
        }
    }

    /**
     * Closes or reopens the microphone without ending the recording: for editing
     * in peace, then picking up where you left off. What was being said when it
     * closed is still transcribed.
     */
    fun setMicPaused(paused: Boolean) {
        if (paused == _state.value.micPaused) return
        if (paused && !_state.value.isRecording) return
        try {
            if (paused) recorder.pause() else recorder.resume()
        } catch (e: Throwable) {
            showError(e.message ?: "The microphone couldn't start again.")
            return
        }
        // The recorder stays paused when the microphone can't be reopened (the library reports
        // it rather than throwing), so don't show a live microphone that isn't one.
        if (!paused && recorder.isPaused) {
            showError(recorder.captureError ?: "The microphone couldn't start again.")
            return
        }
        _state.update { it.copy(micPaused = paused) }
        DebugLog.i(TAG, if (paused) "mic paused for editing" else "mic resumed")
    }

    /**
     * Sends one after another: the editor closing can release several notes at once,
     * and back-to-back sends would collide. The keyboard drops a send while it's
     * still typing, and Shizuku's paste reads the clipboard after the next send
     * may have replaced it.
     */
    private val sendQueue = Mutex()

    private fun queueSend(send: () -> Unit) {
        scope.launch {
            sendQueue.withLock {
                typingJob?.join()
                send()
                typingJob?.join()
                // Give a Shizuku paste time to read the clipboard before the next one replaces it.
                if (_state.value.shizukuTyping) delay(SHIZUKU_PASTE_SETTLE_MS)
            }
        }
    }

    // endregion

    fun split() {
        val old = session ?: return
        if (!_state.value.isRecording) return
        if (old.noteId == _state.value.liveEditNoteId) {
            toast("Finish editing first: save or cancel")
            return
        }
        val fileName = "${UUID.randomUUID()}.wav"
        val at = try {
            recorder.switchFile(File(store.recordingsDir, fileName))
        } catch (e: Throwable) {
            showError("Couldn't split: ${e.message}")
            return
        }
        // The recorder reports a file it couldn't open instead of throwing (capture carries on in
        // memory then). A note pointing at a file that doesn't exist loses the rest of the audio,
        // so stop the split here and say why.
        recorder.writeError?.let { error ->
            showError("Couldn't split: $error")
            return
        }
        old.end = at
        markFinishing(old)
        beginNote(fileName, origin = at, part = _state.value.partNumber + 1)
        scope.launch { finishSession(old) }
    }

    fun stop() {
        val current = session ?: return
        if (!_state.value.isRecording) return
        cancelConfirmation()
        recorder.stop()
        inputs.endRecording()
        current.end = recorder.sampleCount
        current.stoppedByUser = true
        markFinishing(current)
        session = null
        tailTranslateJob?.cancel()
        rewriteJob?.cancel()
        _state.update {
            it.copy(isRecording = false, startedAt = null, activeInputName = null, recordingNoteId = null, micPaused = false,
                liveText = "", liveTranslation = null, liveTransform = null, partNumber = 1, behindSeconds = 0)
        }
        recorder.writeError?.let { showError("Part of this recording couldn't be saved: $it") }
        if (!widgetWanted()) hideTypingBubble()
        // Taken now, so a quick restart's new live job isn't the one cancelled.
        val job = liveJob
        liveJob = null
        scope.launch {
            job?.cancelAndJoin()
            finishSession(current)
        }
    }

    /**
     * Stops the recording and throws [noteId] away, audio and all, without transcribing
     * or sending it: the note the New note action started the microphone for, when the editor
     * is cancelled or left empty. Only that note is ever discarded — a lap of a running
     * recording is kept, with the audio said into it. Nothing of a discarded note reaches the
     * clipboard, the keyboard or the history, and its caller says so with a toast.
     */
    private fun discardRecording(noteId: String) {
        val current = session
        if (current != null && current.noteId == noteId && _state.value.isRecording) {
            cancelConfirmation()
            try {
                recorder.stop()
            } catch (e: Throwable) {
                DebugLog.w(TAG, "discard: the microphone wouldn't stop", e)
            }
            inputs.endRecording()
            current.end = recorder.sampleCount
            session = null
            tailTranslateJob?.cancel()
            rewriteJob?.cancel()
            _state.update {
                it.copy(
                    isRecording = false, startedAt = null, activeInputName = null, recordingNoteId = null, micPaused = false,
                    liveText = "", liveTranslation = null, liveTransform = null, partNumber = 1, behindSeconds = 0,
                )
            }
            if (!widgetWanted()) hideTypingBubble()
            val job = liveJob
            liveJob = null
            // The detector is released only once the live loop is out of it.
            scope.launch {
                job?.cancelAndJoin()
                current.detector?.release()
            }
        }
        heldNotes -= noteId
        deferredSends -= noteId
        finalPass.dropEarly(noteId)
        store.delete(noteId)
        DebugLog.i(TAG, "discarded the note the New note action began")
    }

    /** Final transcription of a stopped or split-off note, then its saved revision and translation. */
    private suspend fun finishSession(s: LiveSession) {
        val noteId = s.noteId
        try {
            val duration = ((s.end ?: recorder.sampleCount) - s.origin).toDouble() / AudioRecorder.SAMPLE_RATE
            // Opening the app always starts a recording; drop ones stopped before
            // anything could have been said — unless the user already wrote words
            // into it (Save in the live editor), which are never thrown away.
            if (duration < NoteStore.MIN_SECONDS && store.note(noteId)?.currentText.isNullOrBlank()) {
                store.delete(noteId)
                return
            }
            if (!engineReady || s.recordOnly) {
                // Audio is safe on disk; it is transcribed once the model is ready
                // (or, after a record-only stretch, from the complete WAV: the
                // live text was given up because the model fell too far behind).
                store.update(noteId) {
                    it.copy(status = TranscriptionStatus.PENDING, durationSeconds = duration, partialText = s.committedText.ifBlank { null })
                }
                return
            }
            store.update(noteId) {
                it.copy(status = TranscriptionStatus.IN_PROGRESS, durationSeconds = duration, attempts = it.attempts + 1)
            }
            val error = processLive(s, final = true)
            val text = s.committedText
            store.update(noteId) {
                if (error == null) {
                    val done = it.withTranscription(text, RevisionSource.TRANSCRIPTION, engineLabel(s.engines), mostCommon(s.languages))
                        .copy(status = TranscriptionStatus.DONE, lastError = null, partialText = null)
                    // Reuse the live translation when every part of it finished
                    // (and the transcription is the current text, not behind an edit).
                    val current = done.revisions.lastOrNull()
                    if (current != null && current.source == RevisionSource.TRANSCRIPTION && current.text == text.trim()) {
                        // The rewrite made while the words were being said travels with them.
                        done.copy(
                            translation = liveTranslationFor(s.segments, current.id),
                            rewrite = liveRewriteFor(s.segments, current.id),
                        )
                    } else {
                        done
                    }
                } else {
                    it.copy(status = TranscriptionStatus.FAILED, lastError = error, partialText = text.ifBlank { null })
                }
            }
            // The final pass's text, when it's better, replaces the live one before it's copied.
            if (error == null && s.speakers == null) applyFinalPass(noteId, text, duration, s.lastVoiceAt)
            // Every finished part is copied: after Stop, a manual split or an auto-split.
            if (error == null) finishOrConfirm(noteId, sendNow = s.snipConfirmed)
            // The words that just left the live view keep their rewrite on the note.
            if (error == null) rewriteNote(noteId)
            dropAudioIfImmediate(noteId)
        } finally {
            s.detector?.release()
            finalPass.dropEarly(noteId)
            unmarkFinishing(s)
            processQueue()
        }
    }

    /**
     * Re-transcribes a just-finished note with the final-pass model (Qwen3-ASR);
     * its text, with the user's dictionary applied, becomes the current
     * revision after the live one, which stays in the history. Keeps the live
     * text when the final pass is off, paused, not ready, too slow, or its
     * text looks wrong. Skipped with speaker labels, which it can't produce.
     */
    private suspend fun applyFinalPass(noteId: String, live: String, seconds: Double, heardUpTo: Int?) {
        if (!finalPass.isActive) return
        val note = store.note(noteId) ?: return
        val file = store.audioFile(note)?.takeIf { it.exists() && it.extension == "wav" } ?: return
        val outcome = finalPass.polish(noteId, seconds, live, note.revisions.lastOrNull()?.engine, heardUpTo) {
            withContext(Dispatchers.IO) {
                val samples = WavFile.read(file)
                if (note.backgroundVoices) AudioLevel.normalize(samples) else samples
            }
        }
        when (outcome) {
            is FinalPass.Outcome.Polished -> {
                val result = outcome.transcript
                val text = vocabulary.correct(result.text)
                store.update(noteId) {
                    val language = result.language ?: it.revisions.lastOrNull()?.language
                    it.withTranscription(text, RevisionSource.RETRANSCRIPTION, result.engine, language)
                }
                // The live translation belonged to the live text.
                processTranslations()
            }
            FinalPass.Outcome.NotReady -> toast("Final pass still loading — used the live text")
            is FinalPass.Outcome.Kept -> Unit
        }
    }

    /**
     * Gives a finished note the model's version of its text, in the background: the
     * note is saved and shown straight away, and the rewrite appears under it when
     * it is ready. Skipped when the note already has one, when rewriting is off,
     * for notes too long for a small model to hold — and anywhere but the pinned
     * page, since this is automatic work and the model is hot only there (see
     * [Residency]). A rewrite the live transcript already made stays on the note.
     */
    private fun rewriteNote(noteId: String) {
        if (!_state.value.llmEnabled || !_state.value.rewriteEnabled) return
        if (!Residency.allowsAutomaticWork(residencyWhere())) return
        scope.launch {
            val note = store.notes.value.firstOrNull { it.id == noteId } ?: return@launch
            val revision = note.revisions.lastOrNull() ?: return@launch
            val text = revision.text.trim()
            if (text.isEmpty() || text.length > MAX_NOTE_REWRITE_CHARS) return@launch
            if (note.currentRewrite != null || !NoSpeechText.isSubstantive(revision.text)) return@launch
            if (awaitLlm() == null) return@launch
            val written = try {
                rewrite(text, rewriteInstruction())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.w(TAG, "rewrite of a finished note failed", e)
                return@launch
            }
            if (written.isBlank()) return@launch
            store.update(noteId) { current ->
                // Only while the text it was made from is still the note's text.
                if (current.revisions.lastOrNull()?.id == revision.id) {
                    current.copy(rewrite = NoteRewrite(revisionId = revision.id, text = written, prompt = rewriteLabel()))
                } else {
                    current
                }
            }
        }
    }

    /**
     * One live step for [s]: finds newly finished utterances, commits them, and
     * (while it's the note being recorded) refreshes the preview of speech in
     * progress. Returns null on success or the error message. Nothing is
     * skipped on failure: utterances leave [LiveSession.pending] only once
     * their text is committed, so the next pass retries them.
     */
    private suspend fun processLive(s: LiveSession, final: Boolean = false): String? {
        return try {
            val now = s.end ?: recorder.sampleCount
            if (!final && !s.recordOnly && now - s.committedUpTo > MAX_CATCH_UP) {
                // The model is more than ten minutes behind. Stop chasing live
                // text: drop the pending utterances and let this note's audio go
                // to the WAV only. finishSession marks it PENDING and the queue
                // transcribes the complete file, which is far better than an
                // ever-growing heap of audio waiting for a slow model.
                s.recordOnly = true
                s.pending.clear()
                s.committedUpTo = now
                s.detectedUpTo = now
                _state.update { it.copy(behindSeconds = 0) }
                freeCommittedAudio()
                DebugLog.w(TAG, "model ${MAX_CATCH_UP / AudioRecorder.SAMPLE_RATE} s behind — recording audio only")
                return null
            }
            val vad = s.detector
            feedDetector(s, now, final)
            // Before the commit, not after: that can take the CPU a second, and the pass runs on the NPU.
            if (!final) considerEarlyPass(s)

            val batchReady = when {
                final -> true
                grouping == ChunkPlanner.Grouping.UTTERANCES -> true
                else -> s.pending.isNotEmpty() &&
                    now - s.pending.first().start >= (WHISPER_BATCH_SECONDS * AudioRecorder.SAMPLE_RATE).toInt()
            }
            if (batchReady && s.pending.isNotEmpty()) {
                commit(s, now)
                // A finished utterance keeps the rewrite it gets now for good.
                rewriteLive(s)
            }

            if (!final && s === session) {
                // Preview: whatever is still uncommitted, but only while there's speech.
                // A new utterance (quietAt advanced) re-decides the language.
                if (s.quietAt != s.lastQuietAt) {
                    s.latchedLanguage = null
                    s.lastQuietAt = s.quietAt
                }
                val speaking = vad?.inSpeech ?: true
                val tail = if (speaking || s.pending.isNotEmpty()) {
                    // The detector confirms speech ~0.25 s after it starts; back up a second.
                    val openStart = if (vad == null) s.committedUpTo else s.quietAt - AudioRecorder.SAMPLE_RATE
                    val from = minOf(s.pending.firstOrNull()?.start?.minus(PAD) ?: openStart, openStart)
                    val latch = _state.value.stableLanguage && vad != null
                    transcribe(
                        recorder.samples(maxOf(from, s.committedUpTo, s.origin, now - MAX_CHUNK), now),
                        languageHint = if (latch) s.latchedLanguage else null,
                        preview = _state.value.quickPreview,
                    )
                } else {
                    Transcript("", null)
                }
                if (_state.value.stableLanguage && vad != null && s.latchedLanguage == null && tail.text.isNotBlank()) {
                    s.latchedLanguage = tail.language
                }
                if (tail.text != s.tail.text) {
                    s.tail = LiveSegment(tail.text, tail.language)
                    translateTail(s)
                    rewriteLive(s)
                }
                _state.update {
                    it.copy(
                        liveText = join(s.committedText, tail.text),
                        liveEditTail = if (s.noteId == it.liveEditNoteId) tail.text else it.liveEditTail,
                    )
                }
                publishLiveTranslation(s)
            }
            null
        } catch (e: CancellationException) {
            if (final) throw e
            null
        } catch (e: Throwable) {
            val message = e.message ?: e.toString()
            if (final) showError("Transcription failed — the recording is saved and can be retried.")
            message
        }
    }

    /**
     * Passes new audio of [s] to its speech detector, collecting finished
     * utterances and noting when speech was last heard (for auto-split).
     * Runs even while no model is loaded, so nothing is missed.
     */
    private fun feedDetector(s: LiveSession, now: Int, final: Boolean) {
        val vad = s.detector
        if (vad != null) {
            if (now > s.detectedUpTo) {
                // The detector counts from the first sample it was given: this note's origin.
                val found = vad.feed(recorder.samples(s.detectedUpTo, now)).map { Span(it.start + s.origin, it.end + s.origin) }
                s.pending += found
                found.lastOrNull()?.let { s.lastVoiceAt = maxOf(s.lastVoiceAt ?: 0, it.end) }
                s.detectedUpTo = now
                if (vad.inSpeech) s.lastVoiceAt = now else s.quietAt = now
                s.committedUpTo = Backlog.settledUpTo(
                    s.committedUpTo, now, idle = !vad.inSpeech && s.pending.isEmpty(), AudioRecorder.SAMPLE_RATE,
                )
            }
            if (final) s.pending += vad.flush().map { Span(it.start + s.origin, minOf(it.end + s.origin, now)) }
        } else {
            s.lastVoiceAt = now // no detector: can't tell silence apart, so assume speech
            if (final || now - s.committedUpTo >= MAX_CHUNK) {
                // Treat everything as speech; the planner cuts at quiet points.
                s.pending.clear()
                s.pending += Span(s.committedUpTo, now)
            }
        }
    }

    fun setTabletopLayout(enabled: Boolean) {
        prefs.edit { putBoolean("tabletopLayout", enabled) }
        _state.update { it.copy(tabletopLayout = enabled) }
    }

    fun setKeepAwake(enabled: Boolean) {
        prefs.edit { putBoolean("keepAwake", enabled) }
        _state.update { it.copy(keepAwake = enabled) }
    }

    fun setNoteTapAction(action: NoteTapAction) {
        prefs.edit { putString("noteTapAction", action.name) }
        _state.update { it.copy(noteTapAction = action) }
    }

    fun setSwipeLeftAction(action: SwipeLeftAction) {
        prefs.edit { putString("swipeLeftAction", action.name) }
        _state.update { it.copy(swipeLeftAction = action) }
    }

    /** Creates a hand-written note (no audio) with [text] as its first revision. */
    fun writeNote(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        store.add(
            Note(
                audioFileName = null,
                status = TranscriptionStatus.DONE,
                revisions = listOf(Revision(text = trimmed, source = RevisionSource.EDIT)),
            ),
        )
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit { putString("theme", mode.name) }
        _state.update { it.copy(themeMode = mode) }
    }

    fun setCopyWhenDone(enabled: Boolean) {
        prefs.edit { putBoolean("copyWhenDone", enabled) }
        _state.update { it.copy(copyWhenDone = enabled) }
    }

    fun setShizukuTyping(enabled: Boolean) {
        prefs.edit { putBoolean("shizukuTyping", enabled) }
        _state.update { it.copy(shizukuTyping = enabled) }
        if (enabled) {
            refreshShizuku()
            // The widget shows where typing goes; offer it with Shizuku unless it was chosen already.
            if (!prefs.contains("widgetMode") && _state.value.widgetMode == WidgetMode.OFF) setWidgetMode(WidgetMode.ALWAYS)
        }
    }

    /** Off, always, or only while recording: whether the floating widget is drawn over other apps. */
    fun setWidgetMode(mode: WidgetMode) {
        prefs.edit { putString("widgetMode", mode.name) }
        _state.update { it.copy(widgetMode = mode) }
        if (mode != WidgetMode.OFF && !Settings.canDrawOverlays(context)) {
            // The widget draws over other apps; ask for that the first time it's needed.
            requestOverlayPermission()
        }
        if (widgetWanted()) showTypingBubble() else hideTypingBubble()
    }

    /** Show pinyin in the widget next to the Chinese characters, e.g. 汉hàn. */
    fun setWidgetPinyin(enabled: Boolean) {
        prefs.edit { putBoolean("widgetPinyin", enabled) }
        _state.update { it.copy(widgetPinyin = enabled) }
    }

    /** Standard or large: the widget redraws at the new size on its next tick. */
    fun setWidgetSize(size: WidgetSize) {
        prefs.edit { putString("widgetSize", size.name) }
        _state.update { it.copy(widgetSize = size) }
    }

    private fun widgetWanted(): Boolean = when (_state.value.widgetMode) {
        WidgetMode.OFF -> false
        WidgetMode.ALWAYS -> true
        WidgetMode.WHILE_RECORDING -> _state.value.isRecording || conversationActive
    }

    /** Opens the system screen for "Display over other apps", so the bubble can float. */
    fun requestOverlayPermission() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun showTypingBubble() {
        if (!widgetWanted()) return
        if (!Settings.canDrawOverlays(context)) return
        TypingBubble.show(
            context,
            onCut = ::split,
            onStop = ::stop,
            onStart = ::start,
            onSetSeconds = ::setCustomSilence,
            onToggleBluetooth = ::toggleTypingDestination,
            onConfirm = ::confirmByTap,
        )
        if (bubbleLevelJob?.isActive == true) return
        var lastTransmit = _state.value.transmitStatus
        var bluetoothConnected = bluetoothConnectedNow()
        bubbleLevelJob = scope.launch {
            while (isActive) {
                // The Bluetooth sink state changes rarely; refresh the flag
                // only then, not every tick.
                if (_state.value.transmitStatus != lastTransmit) {
                    lastTransmit = _state.value.transmitStatus
                    bluetoothConnected = bluetoothConnectedNow()
                }
                val deadline = _state.value.confirmDeadline
                // While conversation mode holds the microphone, notes aren't
                // recording; the widget shows the live conversation turn instead.
                val conversing = conversationActive
                val s = _state.value
                // Note recording: the live translation when auto-translate is on and it differs
                // from the original (an English recording shouldn't repeat itself).
                val noteTranslation = if (!conversing && s.autoTranslate) {
                    s.liveTranslation?.takeIf {
                        it.status != TranslationStatus.NOT_NEEDED &&
                            !TextSimilarity.nearlySame(it.english, s.liveText)
                    }?.english
                } else null
                TypingBubble.update(
                    recording = if (conversing) true else s.isRecording,
                    text = if (conversing) s.conversationLiveText else s.liveText,
                    translation = if (conversing) s.conversationLiveTranslation else noteTranslation,
                    pinyin = s.widgetPinyin,
                    large = s.widgetSize == WidgetSize.LARGE,
                    splitWait = autoSplitWait,
                    level = level,
                    splitSeconds = _state.value.customSilenceSeconds ?: _state.value.autoSplit.silenceSeconds ?: 3,
                    bluetoothConnected = bluetoothConnected,
                    shizukuReady = _state.value.shizukuStatus == ShizukuStatus.READY,
                    confirmingText = _state.value.confirmingText,
                    confirmWait = deadline?.let { ((it - System.currentTimeMillis()) / CONFIRM_TIMEOUT_MS.toFloat()).coerceIn(0f, 1f) },
                    noAudio = recorder.captureError != null,
                )
                delay(100)
            }
        }
    }

    private fun hideTypingBubble() {
        bubbleLevelJob?.cancel()
        bubbleLevelJob = null
        TypingBubble.hide()
    }

    /** Re-reads Shizuku's running/authorized state and updates the UI. */
    fun refreshShizuku() {
        _state.update { it.copy(shizukuStatus = ShizukuInput.status()) }
    }

    /** Asks Shizuku for permission (Shizuku shows the system dialog itself). */
    fun requestShizukuPermission() {
        ShizukuInput.requestPermission()
    }

    /** Sets the typing destination directly (the keyboard menu's "this device" vs a computer). */
    fun setTypingDestination(dest: TypingDestination) {
        prefs.edit { putString("typingDestination", dest.name) }
        _state.update { it.copy(typingDestination = dest) }
    }

    /** Flips where finished transcripts are typed; on Bluetooth, connects to the last known computer if none is connected. */
    fun toggleTypingDestination() {
        val next = if (_state.value.typingDestination == TypingDestination.ON_DEVICE) TypingDestination.BLUETOOTH else TypingDestination.ON_DEVICE
        prefs.edit { putString("typingDestination", next.name) }
        _state.update { it.copy(typingDestination = next) }
        if (next == TypingDestination.ON_DEVICE) {
            toast("Typing on this device")
            return
        }
        if (_state.value.transmitStatus == SinkStatus.CONNECTED) {
            toast("Typing to Bluetooth \u2014 ${_state.value.transmitHost ?: "the computer"}")
        } else {
            val host = keyboard.hosts().firstOrNull { it.isKnown && it.isBonded }
            if (host != null) {
                connectKeyboard(host.address)
                toast("Typing to Bluetooth \u2014 connecting to ${host.name}\u2026")
            } else {
                toast("No paired computer to type to. Pair one from the keyboard menu.")
            }
        }
    }

    /** Whether the bubble should offer Bluetooth: a remembered still-paired computer, or one already connected. */
    private fun bluetoothConnectedNow(): Boolean =
        _state.value.transmitStatus == SinkStatus.CONNECTED

    /** Puts a just-finished recording's transcript on the clipboard and says so with a toast. */
    private fun copyWhenDone(noteId: String, edited: String? = null) {
        val text = (edited ?: store.note(noteId)?.currentText)?.takeIf { it.isNotBlank() } ?: return
        // Save & Send is an explicit send: it copies even with copying-when-done off.
        val copy = _state.value.copyWhenDone || edited != null
        if (copy) {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("VoicePad transcript", text))
        }
        // The typing bubble's destination picks the sink: Shizuku types into this
        // device's focused field, the keyboard sink types into a paired computer.
        // Without the bubble, the keyboard auto-send still fires when connected.
        val shizukuActive = _state.value.shizukuTyping
        val destination = _state.value.typingDestination
        val shizukuWanted = shizukuActive && destination == TypingDestination.ON_DEVICE
        val shizukuTyped = shizukuWanted && ShizukuInput.typeText(text)
        val typing = if (shizukuActive) {
            destination == TypingDestination.BLUETOOTH && sendToKeyboardIfConnected(text, noteId)
        } else {
            sendToKeyboardIfConnected(text, noteId)
        }
        if (copy || shizukuTyped || typing || shizukuWanted) {
            toast(
                when {
                    shizukuTyped && typing -> "Typed into the field and the keyboard"
                    shizukuTyped -> "Typed into the focused field"
                    shizukuWanted -> {
                        val reason = when (_state.value.shizukuStatus) {
                            ShizukuStatus.NOT_RUNNING -> "Shizuku isn't running"
                            ShizukuStatus.NO_PERMISSION -> "Shizuku isn't authorized"
                            else -> "Shizuku isn't ready"
                        }
                        "$reason — couldn't auto-type" + if (copy) "; copied to clipboard" else ""
                    }
                    copy && typing -> "Transcript copied and typing on the keyboard"
                    typing -> "Typing the transcript on the keyboard"
                    else -> "Transcript copied to clipboard"
                },
            )
        }
    }

    /**
     * The moment a recording finishes transcribing: auto-send normally fires here.
     * With [UiState.confirmSendsByVoice] on, the immediate copy-and-send is held
     * back for a vocal confirmation instead (see [armConfirmation]); otherwise it
     * behaves exactly as before.
     */
    private fun finishOrConfirm(noteId: String, sendNow: Boolean = false) {
        if (noteId in heldNotes) {
            // Opened in the live editor: its Save & Send decides (or did).
            if (noteId != _state.value.liveEditNoteId) heldNotes -= noteId
            return
        }
        if (_state.value.liveEditNoteId != null) {
            // Nothing goes to the clipboard or keyboard while the editor is open: send it after.
            deferredSends += noteId
            return
        }
        val text = store.note(noteId)?.currentText ?: ""
        if (!sendNow && _state.value.confirmSendsByVoice && text.isNotBlank()) {
            armConfirmation(noteId)
        } else {
            copyWhenDone(noteId)
        }
    }

    fun setAutoSplit(mode: AutoSplit) {
        prefs.edit { putString("autoSplit", mode.name) }
        _state.update { it.copy(autoSplit = mode) }
    }

    /**
     * Sets a custom silence length (in seconds) and switches to [AutoSplit.CUSTOM].
     * The value is clamped to 1..30 seconds before it is saved.
     */
    fun setCustomSilence(seconds: Int) {
        val clamped = seconds.coerceIn(1, 30)
        prefs.edit {
            putInt("customSilenceSeconds", clamped)
            putString("autoSplit", AutoSplit.CUSTOM.name)
        }
        _state.update { it.copy(customSilenceSeconds = clamped, autoSplit = AutoSplit.CUSTOM) }
    }

    /**
     * At a pause, starts the final pass on the note so far, so its text is ready if
     * the note ends here; once more is said, stops it. See [FinalPass.early].
     */
    private fun considerEarlyPass(s: LiveSession) {
        if (s !== session || s.recordOnly || s.speakers != null || !_state.value.isRecording) return
        val heardUpTo = s.lastVoiceAt ?: return // nothing said yet
        // While it's open in the live editor the note can't end by itself.
        if (s.detector?.inSpeech != false || s.noteId == _state.value.liveEditNoteId) return finalPass.dropEarly(s.noteId)
        val end = recorder.sampleCount
        val live = join(s.committedText, s.tail.text)
        finalPass.early(s.noteId, heardUpTo, (end - s.origin).toDouble() / AudioRecorder.SAMPLE_RATE, live) {
            // Only whole notes: some of it may already have left memory (see freeCommittedAudio).
            recorder.samples(s.origin, end).takeIf { it.size == end - s.origin }
                ?.let { if (store.note(s.noteId)?.backgroundVoices == true) AudioLevel.normalize(it) else it }
        }
    }

    /** Splits the note being recorded when the auto-split rule says so. */
    private fun maybeAutoSplit(s: LiveSession) {
        if (s !== session || !_state.value.isRecording) return
        // A record-only session never hears its speech, so lastVoiceAt is stale
        // and would split it for no reason.
        if (s.recordOnly) return
        // Never splits a note that's open in the live editor.
        if (s.noteId == _state.value.liveEditNoteId) return
        // A model call may have just taken seconds: hear what was said meanwhile first, or
        // that time counts as silence and the note splits mid-sentence.
        feedDetector(s, recorder.sampleCount, final = false)
        val speaking = s.detector?.inSpeech ?: true
        if (_state.value.autoSplit.shouldSplit(
                s.origin,
                s.detectedUpTo,
                speaking,
                s.lastVoiceAt,
                AudioRecorder.SAMPLE_RATE,
                _state.value.customSilenceSeconds,
            )
        ) {
            split()
        }
    }

    /**
     * Keeps [UiState.behindSeconds] true: audio captured, speech found, no text yet.
     * Runs on its own loop, whether or not a model is loaded or busy, so a slow
     * recogniser is visible instead of looking like a quiet room.
     */
    private fun publishBacklog(s: LiveSession) {
        val now = s.end ?: recorder.sampleCount
        val behind = Backlog.behindSeconds(now, s.pending.firstOrNull()?.end, AudioRecorder.SAMPLE_RATE)
        if (behind != _state.value.behindSeconds) _state.update { it.copy(behindSeconds = behind) }
    }

    /** Transcribes and commits every pending utterance of [s], chunk by chunk. */
    private suspend fun commit(s: LiveSession, audioEnd: Int) {
        val chunks = ChunkPlanner.plan(s.pending, audioEnd, MAX_CHUNK, PAD, grouping) { from, to ->
            quietestPoint(recorder.samples(from, to), from)
        }
        for (chunk in chunks) {
            // Padding never reaches into the previous note's audio.
            val audio = join(chunk.map { recorder.samples(maxOf(it.start, s.origin), it.end) })
            val result = transcribe(audio)
            val speakers = s.speakers
            s.committedText = if (speakers != null) {
                speakers.add(result.text, if (result.text.isNotBlank()) embedSpeaker(audio) else null, result.language)
            } else {
                join(s.committedText, result.text)
            }
            result.language?.let { s.languages += it }
            result.engine?.let { s.engines += it }
            if (result.text.isNotBlank()) {
                val segment = LiveSegment(result.text, result.language)
                s.segments += segment
                translateSegment(s, segment)
            }
            val end = chunk.last().end
            s.pending.removeAll { it.end <= end }
            // A hard cut inside one long utterance: keep its unsent remainder.
            s.pending.replaceAll { if (it.start < end) Span(end, it.end) else it }
            s.committedUpTo = maxOf(s.committedUpTo, end)
            if (s === session) {
                _state.update { it.copy(liveText = s.committedText) }
                publishLiveTranslation(s)
            }
            // The live editor follows its note even after Stop, until its last words are in.
            if (s.noteId == _state.value.liveEditNoteId) {
                _state.update { it.copy(liveEditCommitted = s.committedText, liveEditTail = if (s === session) it.liveEditTail else "") }
            }
            // Keep committed text on disk in case the app dies.
            store.update(s.noteId) { it.copy(partialText = s.committedText.ifBlank { null }) }
            freeCommittedAudio()
        }
    }

    private fun markFinishing(s: LiveSession) {
        finishing += s
        _state.update { it.copy(finishingCount = finishing.size) }
    }

    private fun unmarkFinishing(s: LiveSession) {
        finishing -= s
        _state.update { it.copy(finishingCount = finishing.size) }
    }

    /** Drops audio from memory that no live or finishing note still needs. */
    private fun freeCommittedAudio() {
        // A record-only session keeps no text, so everything captured up to now
        // is free; the others still need what they haven't committed yet.
        val need = (finishing + listOfNotNull(session))
            .minOfOrNull {
                when {
                    it.recordOnly -> recorder.sampleCount
                    // An early final pass hears the note from its start.
                    it === session && it.speakers == null &&
                        finalPass.wantsAudio((recorder.sampleCount - it.origin).toDouble() / AudioRecorder.SAMPLE_RATE) -> it.origin
                    else -> it.committedUpTo
                }
            } ?: return
        recorder.discardBefore(need - PAD)
    }

    // Live translation: each committed utterance is translated once, as soon as
    // its pause is detected; the utterance still being spoken is re-translated
    // whenever its preview text changes.

    private fun translateSegment(s: LiveSession, segment: LiveSegment) {
        if (!_state.value.autoTranslate) return
        scope.launch {
            liveTranslateMutex.withLock { translateInto(segment) }
            if (s === session) publishLiveTranslation(s)
        }
    }

    private fun translateTail(s: LiveSession) {
        if (!_state.value.autoTranslate) return
        val tail = s.tail
        tailTranslateJob?.cancel()
        if (tail.text.isBlank()) return
        tailTranslateJob = scope.launch {
            delay(300) // let a burst of preview updates settle
            liveTranslateMutex.withLock { translateInto(tail) }
            if (s === session && s.tail === tail) publishLiveTranslation(s)
        }
    }

    private suspend fun translateInto(segment: LiveSegment) {
        if (segment.translated) return
        try {
            val result = translator.translate(segment.text, segment.language)
            segment.english = result.english ?: segment.text.takeIf { LanguageTags.isEnglish(result.language) }
            segment.romanization = result.romanization
            if (result.language != null) segment.detectedLanguage = result.language
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Live translation is best effort; the saved note is translated (and retried) afterwards.
        } finally {
            segment.translated = true
        }
    }

    /** Pushes the combined live translation of [s] to the UI. */
    private fun publishLiveTranslation(s: LiveSession) {
        if (!_state.value.autoTranslate) return
        val parts = s.segments + listOfNotNull(s.tail.takeIf { it.text.isNotBlank() })
        val translation = combine(parts, revisionId = "live")
        _state.update { it.copy(liveTranslation = translation) }
    }

    /** The finished live translation for a saved revision, or null to translate it afresh. */
    private fun liveTranslationFor(segments: List<LiveSegment>, revisionId: String): NoteTranslation? {
        if (!_state.value.autoTranslate || segments.isEmpty() || segments.any { !it.translated }) return null
        return combine(segments, revisionId)?.takeIf { it.status != TranslationStatus.PENDING }
    }

    private fun combine(parts: List<LiveSegment>, revisionId: String): NoteTranslation? =
        TranslationJoin.combine(
            parts.map {
                TranslationJoin.Part(it.text, it.detectedLanguage ?: it.language, it.english, it.romanization, it.translated)
            },
            revisionId,
        )

    /** Position (in the recording) of the quietest 100 ms in [window], which starts at [start]. */
    private fun quietestPoint(window: FloatArray, start: Int): Int {
        val frame = AudioRecorder.SAMPLE_RATE / 10
        if (window.size < frame) return start + window.size
        var best = start + window.size
        var bestEnergy = Float.MAX_VALUE
        var offset = 0
        while (offset + frame <= window.size) {
            var energy = 0f
            for (i in offset until offset + frame) energy += window[i] * window[i]
            if (energy < bestEnergy) {
                bestEnergy = energy
                best = start + offset + frame / 2
            }
            offset += frame
        }
        return best
    }

    private fun join(parts: List<FloatArray>): FloatArray {
        if (parts.size == 1) return parts[0]
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) { System.arraycopy(p, 0, out, at, p.size); at += p.size }
        return out
    }

    /** "Parakeet v3", or "Parakeet v3 + SenseVoice" when Auto used both. */
    private fun engineLabel(engines: List<String>): String =
        engines.distinct().joinToString(" + ").ifBlank { _state.value.activeEngine.shortName }

    private fun join(a: String, b: String) = listOf(a, b).filter { it.isNotEmpty() }.joinToString(" ")

    private fun mostCommon(languages: List<String>): String? =
        languages.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

    // endregion

    // region Conversation mode

    /** True while conversation mode has the microphone and the model; notes don't record meanwhile. */
    private var conversationActive = false
    private var resumeAfterConversation = false

    /**
     * The live conversation turn, for the floating widget: the original speech
     * and its translation (null while it's being made). Pushed by the
     * conversation controller; the bubble loop reads it while [conversationActive].
     */
    fun setConversationLive(text: String, translation: String?) {
        _state.update { it.copy(conversationLiveText = text, conversationLiveTranslation = translation) }
    }

    /** Hands the microphone and the model to conversation mode, saving any note being recorded. */
    fun enterConversation(myLanguage: String? = null, theirLanguage: String? = null) {
        if (conversationActive) {
            if (myLanguage != null && theirLanguage != null) fitConversationEngine(myLanguage, theirLanguage)
            return
        }
        resumeAfterConversation = _state.value.isRecording
        if (_state.value.isRecording) stop()
        // Conversation mode loads its own model: a step-down question about the note model waits.
        hideStepDown()
        conversationActive = true
        if (myLanguage != null && theirLanguage != null) fitConversationEngine(myLanguage, theirLanguage)
        // The widget stays up while conversation mode runs (no note is recording).
        if (widgetWanted()) showTypingBubble()
        if (engine == null && loadJob?.isActive != true) loadEngine()
    }

    /**
     * Conversation mode runs on the model that suits the pair, not on the one picked
     * for notes: Whisper turbo misses too much Mandarin and Cantonese to hold a
     * live conversation, so an East Asian pair goes to SenseVoice while it's open.
     * The note model loads again in [leaveConversation].
     */
    private fun fitConversationEngine(a: String, b: String) {
        val selected = _state.value.engineChoice
        // Ask the disk: installedEngines is only filled in once a model has loaded.
        val installed = EngineChoice.entries.filter(models::isInstalled).toSet()
        _state.update { it.copy(installedEngines = installed) }
        val chosen = EngineChoice.conversationFor(a, b, selected, installed)
        val wanted = chosen.takeIf { it != selected }
        if (wanted == _state.value.conversationEngine) return
        _state.update { it.copy(conversationEngine = wanted) }
        loadEngine()
    }

    /** Back to notes: recording resumes if it was on before conversation mode. */
    fun leaveConversation() {
        if (!conversationActive) return
        conversationActive = false
        // The pair's model was only for the conversation; the note model comes back.
        if (_state.value.conversationEngine != null) {
            _state.update { it.copy(conversationEngine = null) }
            loadEngine()
        }
        setConversationLive("", null)
        if (resumeAfterConversation) start()
        processQueue()
        if (!widgetWanted()) hideTypingBubble()
    }

    val isEngineReady: Boolean get() = engineReady

    /**
     * One model call for conversation mode (shares the loaded model with notes).
     * Conversation mode may still be swapping to the pair's model when the first
     * phrase ends (see fitConversationEngine), so wait for it rather than failing
     * the phrase: an absent engine means a load in progress here, not an error.
     */
    suspend fun transcribeForConversation(samples: FloatArray): Transcript {
        val deadline = android.os.SystemClock.elapsedRealtime() + 30_000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (engineMutex.withLock { engine != null }) break
            delay(50)
        }
        return transcribe(samples, normalize = false)
    }

    /** The chosen microphone for conversation mode (null = phone's default), with a Bluetooth headset switched on. */
    fun beginConversationInput(): android.media.AudioDeviceInfo? = inputs.beginRecording(_state.value.selectedInputKey)

    fun endConversationInput() = inputs.endRecording()

    /** Channels the chosen microphone (or the built-in one) can record. */
    fun conversationMicChannels(): Int {
        val s = _state.value
        val device = s.inputDevices.firstOrNull { it.key == s.selectedInputKey }
            ?: s.inputDevices.firstOrNull { it.kind == "Built-in microphone" }
        return device?.maxChannels ?: 2
    }

    // endregion

    // region Saved-audio transcription and retries

    /** Re-runs the current model over a note's audio (manual retry or re-transcribe). */
    fun retranscribe(noteId: String) {
        scope.launch { transcribeSaved(noteId, userRequested = true) }
    }

    /** Retries every recording that still needs text, ignoring the auto-retry limit. */
    fun retryAll() {
        scope.launch {
            for (note in store.notes.value.filter { it.needsTranscription }) transcribeSaved(note.id, userRequested = true)
        }
    }

    /**
     * Works through notes that still need text, oldest first. Skips ones that
     * already failed [MAX_AUTO_ATTEMPTS] times; those wait for a manual retry.
     * Runs while recording too: VoicePad records from the moment it opens, so
     * waiting for the microphone to stop left recordings without text for as
     * long as the app stayed open. Model calls take turns with the live text
     * ([engineMutex]).
     */
    private fun processQueue() {
        if (queueJob?.isActive == true) return
        val ready = engineReady
        val recording = _state.value.isRecording
        val conversing = conversationActive
        DebugLog.i(TAG, "processQueue: engineReady=$ready isRecording=$recording conversation=$conversing pending=${store.notes.value.count { it.needsTranscription }}")
        queueJob = scope.launch {
            // Each note gets at most one attempt per pass; the next pass comes
            // with the next app launch, model load or finished recording.
            val tried = mutableSetOf<String>()
            while (engineReady && !conversationActive) {
                val next = store.notes.value.firstOrNull {
                    it.needsTranscription && it.attempts < MAX_AUTO_ATTEMPTS &&
                        it.id != _state.value.recordingNoteId && it.id !in tried
                } ?: break
                tried += next.id
                DebugLog.i(TAG, "processQueue: transcribing ${next.id} (attempt ${next.attempts + 1})")
                transcribeSaved(next.id)
            }
            DebugLog.i(TAG, "processQueue: done (engineReady=${engineReady} isRecording=${_state.value.isRecording} conversation=$conversationActive)")
            // Notes left at "No speech detected" get their second opinion while the
            // app is idle: a few per pass, never while anything is being recorded.
            sweepEmptyNotes()
        }
    }

    /**
     * A note the detector heard nothing in gets the loudest parts of its audio sent
     * straight to the model, without the detector in the way. If words come back the
     * note gets them; if they don't, nothing in the audio was worth keeping and the
     * note goes, audio included. Two independent opinions, then gone.
     */
    private suspend fun settleEmptyNote(note: Note): Boolean {
        val file = store.audioFile(note)?.takeIf { it.exists() } ?: return false
        val total = withContext(Dispatchers.IO) { runCatching { WavFile.sampleCount(file) }.getOrDefault(0) }
        if (total <= 0) return false
        val block = 20 * AudioRecorder.SAMPLE_RATE
        val blocks = (total + block - 1) / block
        // Loudest few blocks: a bang at the start shouldn't hide speech later on.
        val loudest = withContext(Dispatchers.Default) {
            (0 until blocks).map { i ->
                val from = i * block
                val s = runCatching { WavFile.readRange(file, from, minOf(total, from + block)) }.getOrDefault(FloatArray(0))
                val energy = if (s.isEmpty()) 0.0 else s.sumOf { (it * it).toDouble() } / s.size
                i to energy
            }.sortedByDescending { it.second }.take(3).map { it.first to it.second }
        }
        // Below this the microphone was hearing the room, not a voice: measured on this
        // phone, clean speech stops being detected around -46 dBFS peak, and the model
        // asked to transcribe silence answers with "." or "Yeah." rather than nothing.
        val loudestPeak = withContext(Dispatchers.Default) {
            loudest.maxOfOrNull { (i, _) ->
                val from = i * block
                val s = runCatching { WavFile.readRange(file, from, minOf(total, from + block)) }.getOrDefault(FloatArray(0))
                s.maxOfOrNull { kotlin.math.abs(it) } ?: 0f
            } ?: 0f
        }
        if (loudestPeak < SILENT_PEAK) return false
        var text = ""
        for ((i, _) in loudest) {
            val from = i * block
            val samples = withContext(Dispatchers.Default) {
                runCatching { WavFile.readRange(file, from, minOf(total, from + block)) }.getOrDefault(FloatArray(0))
            }
            if (samples.isEmpty()) continue
            val result = runCatching { transcribe(samples) }.getOrNull() ?: continue
            text = join(text, result.text)
        }
        // Silence makes the model answer with fillers; only words count as proof.
        if (!NoSpeechText.isSubstantive(text)) return false
        store.update(note.id) { it.withTranscription(text, RevisionSource.TRANSCRIPTION, engineLabel(emptyList()), null) }
        DebugLog.i(TAG, "settleEmptyNote: \"no speech\" was wrong for ${note.id}; kept \"${text.take(40)}\"")
        return true
    }

    /** Notes already given their second opinion in this process, so idle passes don't repeat it. */
    private val settledEmpty = mutableSetOf<String>()

    /** Settles "No speech detected" notes while the app is idle, all of them, one batch at a time. */
    private suspend fun sweepEmptyNotes(limit: Int = 6) {
        var kept = 0
        var dropped = 0
        val tried = mutableSetOf<String>()
        val first = store.notes.value.count { note ->
            note.id !in settledEmpty && !note.pinned && note.audioFileName != null &&
                (NoteCleanup.isEmpty(note) || !NoSpeechText.isSubstantive(note.currentText))
        }
        DebugLog.i(TAG, "sweepEmptyNotes: $first to settle (engineReady=$engineReady recording=${_state.value.isRecording})")
        while (true) {
            val candidates = store.notes.value
                .filter { note ->
                    note.id !in tried && note.id !in settledEmpty && !note.pinned && note.audioFileName != null &&
                        note.status == TranscriptionStatus.DONE &&
                        (NoteCleanup.isEmpty(note) || note.currentText.none { it.isLetter() })
                }
                .take(limit)
            if (candidates.isEmpty()) break
            for (note in candidates) {
                if (!engineReady || _state.value.isRecording || conversationActive) return
                if (engineMutex.isLocked) return // a live pass is using the model
                tried += note.id
                settledEmpty += note.id
                if (settleEmptyNote(note)) kept++ else { delete(listOf(note.id)); dropped++ }
            }
        }
        if (kept + dropped > 0) DebugLog.i(TAG, "sweepEmptyNotes: kept $kept, deleted $dropped")
    }

    private suspend fun transcribeSaved(noteId: String, userRequested: Boolean = false) {
        val note = store.note(noteId) ?: return
        if (note.status == TranscriptionStatus.IN_PROGRESS || note.status == TranscriptionStatus.RECORDING) return
        val stored = store.audioFile(note)
        if (stored == null || !stored.exists()) {
            store.update(noteId) { it.copy(status = TranscriptionStatus.FAILED, lastError = "The audio file is missing.") }
            return
        }
        if (!engineReady) {
            store.update(noteId) { if (it.needsTranscription) it.copy(status = TranscriptionStatus.PENDING) else it }
            showError("The model isn't ready yet — the recording will be transcribed when it is.")
            return
        }
        val hadText = note.status == TranscriptionStatus.DONE && note.revisions.isNotEmpty()
        val source = if (note.revisions.isEmpty()) RevisionSource.TRANSCRIPTION else RevisionSource.RETRANSCRIPTION

        store.update(noteId) { it.copy(status = TranscriptionStatus.IN_PROGRESS, attempts = it.attempts + 1) }
        // Archived notes are compressed: decode to a temporary WAV first.
        val decoded = if (stored.extension == "wav") null else File(context.cacheDir, "${note.id}.decoded.wav")
        try {
            val file = if (decoded == null) stored else withContext(Dispatchers.IO) {
                AudioArchive.decodeToWav(stored, decoded)
                decoded
            }
            val total = withContext(Dispatchers.IO) { WavFile.sampleCount(file) }
            // Find the speech by streaming the file through the detector in
            // 10 s blocks, so memory stays small however long it is.
            val speech = withContext(Dispatchers.Default) {
                val vad = newDetector()
                if (vad == null) {
                    listOf(Span(0, total))
                } else {
                    try {
                        val found = mutableListOf<Span>()
                        val block = AudioRecorder.SAMPLE_RATE * 10
                        var at = 0
                        while (at < total) {
                            found += vad.feed(WavFile.readRange(file, at, at + block))
                            at += block
                        }
                        found += vad.flush()
                        found
                    } finally {
                        vad.release()
                    }
                }
            }
            val chunks = ChunkPlanner.plan(speech, total, MAX_CHUNK, PAD, grouping) { from, to ->
                quietestPoint(WavFile.readRange(file, from, to), from)
            }
            var text = ""
            val languages = mutableListOf<String>()
            val engines = mutableListOf<String>()
            // Saved audio can wait for the voice model, so the note comes out labelled.
            val speakers = if (_state.value.separateSpeakers) {
                ensureSpeakerModel()
                speakerJob?.join()
                SpeakerTranscript()
            } else {
                null
            }
            for (chunk in chunks) {
                val audio = withContext(Dispatchers.IO) { join(chunk.map { WavFile.readRange(file, it.start, it.end) }) }
                val result = transcribe(audio, normalize = note.backgroundVoices)
                text = if (speakers != null) {
                    speakers.add(result.text, if (result.text.isNotBlank()) embedSpeaker(audio) else null, result.language)
                } else {
                    join(text, result.text)
                }
                result.language?.let { languages += it }
                result.engine?.let { engines += it }
            }
            val engineName = engineLabel(engines)
            if (text.isBlank() && store.note(noteId)?.currentText?.isNotBlank() == true) {
                showError("No speech found on re-transcription — the existing text was kept.")
            }
            store.update(noteId) {
                it.withTranscription(text, source, engineName, mostCommon(languages), userRequested).copy(
                    status = TranscriptionStatus.DONE,
                    lastError = null,
                    partialText = null,
                    durationSeconds = if (it.durationSeconds > 0) it.durationSeconds else total / WavFile.SAMPLE_RATE.toDouble(),
                )
            }
            dropAudioIfImmediate(noteId)
        } catch (e: Throwable) {
            val message = if (e is CancellationException) "Transcription was interrupted." else e.message ?: e.toString()
            // A failed re-transcription keeps the existing text as current.
            store.update(noteId) {
                it.copy(status = if (hadText) TranscriptionStatus.DONE else TranscriptionStatus.FAILED, lastError = message)
            }
            if (hadText) showError("Re-transcription failed: $message")
            if (e is CancellationException) throw e
        } finally {
            decoded?.delete()
        }
    }

    // endregion

    // region Speakers

    private var speakerEmbedder: SpeakerEmbedder? = null
    private var speakerJob: Job? = null
    /** The embedder isn't thread-safe: one fingerprint at a time. */
    private val speakerMutex = Mutex()

    /** Downloads (once) and loads the voice model for separating speakers. */
    private fun ensureSpeakerModel() {
        if (speakerEmbedder != null || speakerJob?.isActive == true) return
        // It crashed the app last time and the user hasn't said to keep it: don't load it unasked.
        if (CrashGuard.Risky.VOICE_ID in CrashGuard.crashedDuring) {
            _state.update { it.copy(speakerModelStatus = "Held back: the app closed while telling voices apart last time.") }
            return
        }
        speakerJob = scope.launch {
            val downloading = !SpeakerEmbedder.isInstalled(context)
            _state.update { it.copy(speakerModelStatus = if (downloading) "Downloading the voice model…" else "Loading the voice model…") }
            try {
                var lastPercent = -1
                val loaded = SpeakerEmbedder.load(context, ::speakerModelDamaged) { p ->
                    val percent = (p * 100).toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        scope.launch { _state.update { it.copy(speakerModelStatus = "Downloading the voice model… $percent%") } }
                    }
                }
                if (_state.value.separateSpeakers) {
                    speakerEmbedder = loaded
                    _state.update { it.copy(speakerModelStatus = null) }
                } else {
                    loaded.release() // turned off while it loaded
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: DamagedModelException) {
                speakerModelDamaged()
            } catch (e: Throwable) {
                _state.update { it.copy(speakerModelStatus = "Couldn't load the voice model: ${e.message ?: e}") }
            }
        }
    }

    private var speakerModelWasDamaged = false

    /** Its file is damaged and already deleted: stop using it and download it again, once. */
    private fun speakerModelDamaged() {
        scope.launch {
            speakerJob?.join()
            val old = speakerEmbedder
            speakerEmbedder = null
            if (old != null) launch { speakerMutex.withLock { old.release() } }
            if (!_state.value.separateSpeakers) return@launch
            if (speakerModelWasDamaged) {
                speakerModelWasDamaged = false
                _state.update { it.copy(speakerModelStatus = "The voice model's file was damaged again. Try again later.") }
            } else {
                speakerModelWasDamaged = true
                toast("The voice model's file was damaged. Downloading it again.", long = true)
                ensureSpeakerModel()
            }
        }
    }

    /** The voice fingerprint of [audio], or null without the model or when it's too short to tell. */
    private suspend fun embedSpeaker(audio: FloatArray): FloatArray? {
        val model = speakerEmbedder ?: return null
        return runCatching {
            speakerMutex.withLock {
                // Released while waiting for the lock: the option was turned off.
                if (speakerEmbedder !== model) return@withLock null
                withContext(Dispatchers.Default) { CrashGuard.during(CrashGuard.Risky.VOICE_ID) { model.embed(audio) } }
            }
        }.getOrNull()
    }

    // endregion

    // region Export

    /** Notes an export would include. */
    fun exportCandidates(includeArchived: Boolean): List<Note> =
        store.notes.value.filter { it.id != _state.value.recordingNoteId && (includeArchived || !it.archived) }

    /** Bytes of audio an export with recordings would hold. */
    fun exportAudioBytes(includeArchived: Boolean): Long =
        exportCandidates(includeArchived).sumOf { store.audioFile(it)?.takeIf { f -> f.isFile }?.length() ?: 0L }

    /**
     * Writes every note (see [com.voicepad.app.data.NoteExport]) as a ZIP to
     * [uri], a file the user picked. Calls [onDone] with a message for them.
     */
    fun exportNotes(uri: android.net.Uri, includeAudio: Boolean, includeArchived: Boolean, onDone: (String) -> Unit) {
        val notes = exportCandidates(includeArchived)
        scope.launch {
            val message = try {
                val count = withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: error("Couldn't open the file.")
                    out.use { com.voicepad.app.data.NoteExport.writeZip(it, notes, includeAudio) { n -> store.audioFile(n) } }
                }
                "Exported $count note${if (count == 1) "" else "s"}."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                "Export failed: ${e.message ?: e}"
            }
            onDone(message)
        }
    }

    // endregion

    // region Archive and clean-up

    /** Notes that must not be archived or deleted right now. */
    private fun busyIds(): Set<String> =
        (finishing.map { it.noteId } + listOfNotNull(session?.noteId)).toSet()

    /**
     * Archives notes: compresses each one's audio to AAC (about a tenth of the
     * size) and moves it out of the main list. The WAV is only deleted once
     * the compressed copy has been checked and the note saved; if compression
     * fails the note stays as it was and you're told why.
     */
    fun archive(ids: Collection<String>) = runOnNotes(ids) { note ->
        if (note.archived) return@runOnNotes true
        val ok = compressAudio(note.id)
        if (ok) store.update(note.id) { it.copy(archived = true, archivedAt = System.currentTimeMillis()) }
        ok
    }

    /** Compresses notes' audio to AAC (about a tenth of the size) but keeps them in the list. */
    fun compress(ids: Collection<String>) = runOnNotes(ids) { note -> compressAudio(note.id) }

    /** Runs [work] on each idle note in turn and reports any that couldn't be compressed. */
    private fun runOnNotes(ids: Collection<String>, work: suspend (Note) -> Boolean) {
        scope.launch {
            var failed = 0
            for (id in ids) {
                val note = store.note(id) ?: continue
                if (id in busyIds() || note.status == TranscriptionStatus.IN_PROGRESS) continue
                if (!work(note)) failed++
            }
            if (failed > 0) {
                showError(
                    if (failed == 1) "1 note couldn't be compressed, so it was left as it was."
                    else "$failed notes couldn't be compressed, so they were left as they were."
                )
            }
        }
    }

    /**
     * WAV → AAC for one note. The WAV is only deleted once the compressed copy
     * has been checked and the note saved. True if done (or nothing to do).
     */
    private suspend fun compressAudio(id: String): Boolean {
        val note = store.note(id) ?: return true
        val wav = store.audioFile(note)
        if (wav == null || !wav.exists() || wav.extension != "wav") return true
        return try {
            val m4aName = wav.nameWithoutExtension + ".m4a"
            withContext(Dispatchers.IO) { AudioArchive.compress(wav, File(store.recordingsDir, m4aName)) }
            store.update(id) { it.copy(audioFileName = m4aName) }
            wav.delete()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            false
        }
    }

    // region Merge with previous note

    private val mergeMutex = Mutex()

    /** Notes that can't be merged right now: recording, finishing, or being polished. */
    private fun mergeBusy(): Set<String> = busyIds() + finalPass.state.value.polishing

    /**
     * "Merge with previous note": joins [noteId] onto the note above it, for when
     * auto-split cut one thought in two. The text becomes one revision (the old
     * texts stay in the history), the recordings are joined into one WAV, and the
     * two notes are kept on the merged one so [undoMerge] can split them back.
     */
    fun mergeWithPrevious(noteId: String) {
        scope.launch {
            mergeMutex.withLock {
                val notes = store.notes.value
                val second = notes.firstOrNull { it.id == noteId } ?: return@withLock
                val busy = mergeBusy()
                val first = NoteMerge.previousOf(notes, noteId, skip = listOfNotNull(session?.noteId).toSet())
                    ?: return@withLock toast("There's no earlier note to merge with.")
                if (first.id in busy || second.id in busy) {
                    return@withLock toast("Wait until both notes have their text.")
                }
                NoteMerge.blocker(first, second)?.let { return@withLock toast(it) }

                val a = store.audioFile(first)?.takeIf { it.exists() }
                val b = store.audioFile(second)?.takeIf { it.exists() }
                val joinedName = "merged-${first.id.take(8)}-${System.currentTimeMillis()}.wav"
                val joined = if (a != null && b != null) {
                    try {
                        withContext(Dispatchers.IO) { joinRecordings(a, b, File(store.recordingsDir, joinedName)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        DebugLog.e(TAG, "mergeWithPrevious: couldn't join audio", e)
                        File(store.recordingsDir, joinedName).delete()
                        return@withLock toast("Couldn't join the recordings, so the notes were left as they were.")
                    }
                } else null
                val merged = NoteMerge.merged(
                    first, second,
                    audioFileName = if (joined != null) joinedName else (a ?: b)?.name,
                    joinedAudio = joined != null,
                    splitAtSample = joined,
                )
                // Notes before audio: if saving fails the originals are untouched.
                store.replace(listOf(first.id, second.id), listOf(merged))
                if (joined != null) {
                    a?.delete()
                    b?.delete()
                }
                toast("Merged. Hold the note and choose Undo merge to split it again.")
            }
        }
    }

    /**
     * Joins two recordings into [out]; returns where the second one starts, in
     * samples. Compressed (.m4a) recordings are decoded first.
     */
    private fun joinRecordings(a: File, b: File, out: File): Int {
        val temps = mutableListOf<File>()
        fun asWav(f: File): File =
            if (f.extension == "wav") f
            else File(context.cacheDir, "${f.nameWithoutExtension}.merge.wav").also {
                temps += it
                AudioArchive.decodeToWav(f, it)
            }
        try {
            return WavFile.concat(listOf(asWav(a), asWav(b)), out).first()
        } finally {
            temps.forEach { it.delete() }
        }
    }

    fun canUndoMerge(note: Note): Boolean = NoteMerge.canUndo(note)

    /** Splits a merged note back into the two notes it was made from, audio included. */
    fun undoMerge(noteId: String) {
        scope.launch {
            mergeMutex.withLock {
                val note = store.note(noteId) ?: return@withLock
                if (!NoteMerge.canUndo(note) || noteId in mergeBusy()) {
                    return@withLock toast("This merge can't be undone any more.")
                }
                val record = note.merge ?: return@withLock
                var (first, second) = NoteMerge.undone(note)
                val joined = record.audioFileName?.let { File(store.recordingsDir, it) }?.takeIf {
                    it.exists() && note.audioFileName == record.audioFileName
                }
                val written = mutableListOf<File>()
                if (joined != null && record.splitAtSample != null) {
                    // Each half goes back under its old name, as WAV (an .m4a original is re-saved uncompressed).
                    fun wavName(n: Note) = (n.audioFileName?.substringBeforeLast('.') ?: "split-${n.id.take(8)}") + ".wav"
                    val nameA = wavName(first)
                    val nameB = wavName(second)
                    try {
                        withContext(Dispatchers.IO) {
                            val at = record.splitAtSample
                            WavFile.copyRange(joined, 0, at, File(store.recordingsDir, nameA).also { written += it })
                            WavFile.copyRange(joined, at, Int.MAX_VALUE, File(store.recordingsDir, nameB).also { written += it })
                        }
                    } catch (e: CancellationException) {
                        written.forEach { it.delete() }
                        throw e
                    } catch (e: Throwable) {
                        DebugLog.e(TAG, "undoMerge: couldn't split audio", e)
                        written.forEach { it.delete() }
                        return@withLock toast("Couldn't split the recording, so the note was left merged.")
                    }
                    first = first.copy(audioFileName = nameA)
                    second = second.copy(audioFileName = nameB)
                } else if (record.audioFileName != null || note.audioFileName == null) {
                    // The joined recording was deleted since: the notes come back without audio.
                    first = first.copy(audioFileName = null)
                    second = second.copy(audioFileName = null)
                }
                store.replace(listOf(note.id), listOf(first, second))
                if (written.isNotEmpty()) joined?.delete()
                toast("Split back into two notes.")
            }
        }
    }

    // endregion

    /** Back to the main list (the audio stays compressed). */
    fun unarchive(id: String) = store.update(id) { it.copy(archived = false, archivedAt = null) }

    fun delete(ids: Collection<String>) = store.deleteMany(ids.filterNot { it in busyIds() })

    /** Unpinned notes older than [days] that [cleanUp] would touch. */
    fun cleanupCandidates(action: NoteCleanup.Action, days: Int): List<Note> =
        NoteCleanup.select(store.notes.value, action, days, System.currentTimeMillis(), busyIds())

    fun cleanUp(action: NoteCleanup.Action, days: Int) {
        val ids = cleanupCandidates(action, days).map { it.id }
        when (action) {
            NoteCleanup.Action.ARCHIVE -> archive(ids)
            NoteCleanup.Action.COMPRESS -> compress(ids)
            NoteCleanup.Action.DELETE_AUDIO -> deleteAudio(ids)
            NoteCleanup.Action.DELETE_EMPTY, NoteCleanup.Action.DELETE -> delete(ids)
        }
    }

    fun setAutoDeleteEmpty(age: NoteCleanup.AutoAge) {
        prefs.edit { putString("autoDeleteEmpty", age.name) }
        _state.update { it.copy(autoDeleteEmpty = age) }
        scope.launch { runAutoCleanup() }
    }

    fun setAutoCompress(age: NoteCleanup.AutoAge) {
        prefs.edit { putString("autoCompress", age.name) }
        _state.update { it.copy(autoCompress = age) }
        scope.launch { runAutoCleanup() }
    }

    fun setAutoDeleteAudio(age: NoteCleanup.AutoAge) {
        prefs.edit { putString("autoDeleteAudio", age.name) }
        _state.update { it.copy(autoDeleteAudio = age) }
        scope.launch { runAutoCleanup() }
    }

    /** Deletes the audio of [ids], keeping the notes and their text. Pinned notes are never touched here. */
    fun deleteAudio(ids: Collection<String>) {
        val keep = ids.filterNot { it in busyIds() }
        if (keep.isNotEmpty()) store.deleteAudio(keep)
    }

    /**
     * "Delete audio: immediately" — a note that just got its text loses its recording now,
     * rather than at the next 15-minute clean-up. Pinned notes keep their audio.
     */
    private fun dropAudioIfImmediate(noteId: String) {
        val setting = _state.value.autoDeleteAudio
        if (setting != NoteCleanup.AutoAge.NOW) return
        val note = store.note(noteId) ?: return
        // Only once there are words to keep. A note with no text keeps its audio so the
        // second opinion can still be given, and so "no speech" stays explainable.
        if (note.pinned || note.status != TranscriptionStatus.DONE) {
            DebugLog.i(TAG, "dropAudioIfImmediate: skipped ${note.id} (status ${note.status})")
            return
        }
        if (note.audioFileName == null || note.currentText.isBlank()) return
        DebugLog.i(TAG, "dropAudioIfImmediate: deleting audio of ${note.id}")
        store.deleteAudio(listOf(noteId))
    }

    /**
     * Deletes empty notes and compresses audio older than the chosen ages.
     * Runs quietly: a note that can't be compressed is left as it was and
     * skipped from then on, without an error each time. Compression waits
     * while recording so it never competes with the live transcription.
     */
    private fun runAutoCleanup() {
        if (autoCleanupJob?.isActive == true) return
        val s = _state.value
        if (s.autoDeleteEmpty == NoteCleanup.AutoAge.OFF && s.autoCompress == NoteCleanup.AutoAge.OFF &&
            s.autoDeleteAudio == NoteCleanup.AutoAge.OFF
        ) return
        autoCleanupJob = scope.launch {
            val now = System.currentTimeMillis()
            val empty = NoteCleanup.autoSelect(store.notes.value, NoteCleanup.Action.DELETE_EMPTY, s.autoDeleteEmpty, now, busyIds())
            if (empty.isNotEmpty()) delete(empty.map { it.id })
            // Audio of notes that already have their text. Age-based only: "Immediately"
            // is handled the moment a note gets its text, so turning it on doesn't wipe
            // the audio of the whole library in one sweep.
            if (s.autoDeleteAudio != NoteCleanup.AutoAge.OFF && s.autoDeleteAudio != NoteCleanup.AutoAge.NOW) {
                val silent = NoteCleanup.autoSelect(store.notes.value, NoteCleanup.Action.DELETE_AUDIO, s.autoDeleteAudio, now, busyIds())
                if (silent.isNotEmpty()) deleteAudio(silent.map { it.id })
            }
            if (_state.value.isRecording) return@launch
            val toCompress = NoteCleanup.autoSelect(store.notes.value, NoteCleanup.Action.COMPRESS, s.autoCompress, now, busyIds())
                .filterNot { it.id in autoCompressFailed }
            for (note in toCompress) {
                if (_state.value.isRecording) break
                // Re-check: it may have been deleted, re-transcribed or started finishing meanwhile.
                val current = store.note(note.id) ?: continue
                if (current.id in busyIds() || current.status != TranscriptionStatus.DONE) continue
                if (!compressAudio(current.id)) autoCompressFailed += current.id
            }
        }
    }

    /** Current audio size of [notes] and roughly what it would be compressed (bytes). */
    fun audioSizes(notes: List<Note>): Pair<Long, Long> {
        var now = 0L
        var after = 0L
        for (note in notes) {
            val size = store.audioFile(note)?.takeIf { it.exists() }?.length() ?: continue
            now += size
            // 16 kHz 16-bit WAV is 256 kbit/s; the archive format is 24 kbit/s.
            after += if (note.audioFileName?.endsWith(".wav") == true) size * 24 / 256 else size
        }
        return now to after
    }

    // endregion

    // region Translation

    fun setAutoTranslate(enabled: Boolean) {
        prefs.edit { putBoolean("autoTranslate", enabled) }
        _state.update { it.copy(autoTranslate = enabled) }
        if (enabled) processTranslations()
    }

    /** Translates one note now, even if automatic translation is off or gave up. */
    fun translateNow(noteId: String) {
        scope.launch { translateNote(noteId) }
    }

    /**
     * Translates the note into [target] (an ISO code) because the user asked, and
     * keeps that translation even if it isn't English: automatic translation to
     * English leaves notes that were translated by hand alone.
     */
    fun translateNoteTo(noteId: String, target: String) {
        scope.launch {
            val note = store.note(noteId) ?: return@launch
            val revision = note.revisions.lastOrNull()?.takeIf { it.text.isNotBlank() } ?: return@launch
            store.update(noteId) {
                it.copy(translation = NoteTranslation(revision.id, TranslationStatus.PENDING, target = target))
            }
            val outcome = try {
                val from = revision.language?.takeIf { it.isNotBlank() }
                    ?: translator.languageCandidates(revision.text).firstOrNull()?.first
                    ?: "en"
                val text = translator.translate(revision.text, from, target)
                NoteTranslation(
                    revisionId = revision.id,
                    status = TranslationStatus.DONE,
                    language = from,
                    english = text,
                    target = target,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                NoteTranslation(
                    revision.id, TranslationStatus.FAILED,
                    target = target,
                    error = e.message ?: "Translation failed.",
                )
            }
            store.update(noteId) { if (it.revisions.lastOrNull()?.id == revision.id) it.copy(translation = outcome) else it }
        }
    }

    /** Works through notes whose current text has no translation yet, one at a time. */
    private fun processTranslations() {
        if (!_state.value.autoTranslate || translateJob?.isActive == true) return
        translateJob = scope.launch {
            while (_state.value.autoTranslate) {
                val next = store.notes.value.firstOrNull {
                    val key = it.id + ":" + it.revisions.lastOrNull()?.id
                    // A translation the user asked for, into some other language, stays.
                    val byHand = it.translation?.revisionId == it.revisions.lastOrNull()?.id &&
                        it.translation?.target != "en"
                    key !in translationTried && !byHand && it.status == TranscriptionStatus.DONE &&
                        it.needsTranslation(MAX_AUTO_ATTEMPTS)
                } ?: break
                translationTried += next.id + ":" + next.revisions.lastOrNull()?.id
                translateNote(next.id)
            }
        }
    }

    private suspend fun translateNote(noteId: String) {
        val note = store.note(noteId) ?: return
        val revision = note.revisions.lastOrNull()?.takeIf { it.text.isNotBlank() } ?: return
        val previousAttempts = note.translation?.takeIf { it.revisionId == revision.id }?.attempts ?: 0
        store.update(noteId) {
            it.copy(translation = NoteTranslation(revision.id, TranslationStatus.PENDING, attempts = previousAttempts + 1))
        }
        val outcome = try {
            val result = translator.translate(revision.text, revision.language)
            // A translation that repeats the original (misdetected English) isn't one.
            val same = TextSimilarity.nearlySame(result.english, revision.text)
            NoteTranslation(
                revisionId = revision.id,
                status = if (result.english == null || same) TranslationStatus.NOT_NEEDED else TranslationStatus.DONE,
                language = result.language,
                english = result.english,
                romanization = result.romanization,
                attempts = previousAttempts + 1,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            NoteTranslation(
                revision.id, TranslationStatus.FAILED,
                attempts = previousAttempts + 1,
                error = e.message ?: "Translation failed.",
            )
        }
        // Only store it if the text didn't change while translating.
        store.update(noteId) { if (it.revisions.lastOrNull()?.id == revision.id) it.copy(translation = outcome) else it }
    }

    // endregion

    // region Transmit (type as keyboard)

    /** Starts or stops advertising as a Bluetooth keyboard. */
    fun toggleKeyboard() {
        when (keyboard.state.value.status) {
            SinkStatus.REGISTERING, SinkStatus.ADVERTISING, SinkStatus.CONNECTED -> stopKeyboard()
            else -> keyboard.start()
        }
    }

    /** Paired devices the keyboard can connect to from the phone side. */
    fun keyboardHosts(): List<KeyboardHost> = keyboard.hosts()

    /** Connects the (registered) keyboard to an already-paired host. */
    fun connectKeyboard(address: String): Boolean = keyboard.connect(address)

    /** Nearby computers found by [startKeyboardScan]. */
    val keyboardScan: StateFlow<ScanState> get() = keyboard.scan

    fun startKeyboardScan(): Boolean = keyboard.startScan()

    fun stopKeyboardScan() = keyboard.stopScan()

    /** Pairs with a newly found computer, then connects to it as a keyboard. */
    fun pairKeyboardHost(address: String): Boolean = keyboard.pair(address)

    /** Removes a computer from the remembered list (it stays paired with the phone). */
    fun forgetKeyboardHost(address: String) = keyboard.forget(address)

    fun stopKeyboard() {
        typingJob?.cancel()
        keyboard.stop()
    }

    /**
     * Types [text] on the connected computer (double-tap, "Type latest note",
     * "Type on paired device"). With auto-send "after LLM" it's rewritten with
     * prompt 1 first. Ignored while a previous text is still being typed; use
     * [stopTyping] to abandon that one.
     */
    fun typeText(text: String) {
        if (_state.value.transmitStatus != SinkStatus.CONNECTED) return
        beginKeyboardSend(
            text,
            noteId = null,
            prompt = if (_state.value.keyboardSend == KeyboardSend.TRANSFORMED && _state.value.rewriteEnabled) _state.value.typePrompt else null,
        )
    }

    /**
     * The laptop-mode Send buttons: types [text] (or, with [prompt], the
     * model's rewrite of it) on the connected computer, or copies it when no
     * computer is connected.
     */
    fun sendText(text: String, prompt: String?) = send(text, prompt, copyIfDisconnected = true)

    private fun send(text: String, prompt: String?, copyIfDisconnected: Boolean, noteId: String? = null): Boolean {
        if (text.isBlank()) return false
        // Rewriting off, the model is only used for finding tasks: a prompt
        // here sends the note as dictated instead of rewriting it.
        val ask = prompt?.takeIf { _state.value.rewriteEnabled }
        val connected = _state.value.transmitStatus == SinkStatus.CONNECTED
        if (!connected && !copyIfDisconnected) return false
        if (typingJob?.isActive == true) {
            toast("Still typing the previous text.")
            return false
        }
        if (ask != null && interpretationCache[ask to text] == null && llm == null) {
            ensureLlm()
            toast("Loading the LLM model; try again when it's ready.")
            return false
        }
        typingJob = scope.launch {
            _state.update { it.copy(isTyping = true) }
            try {
                val final = if (ask != null) interpret(text, ask) ?: text else text
                if (noteId != null && ask != null && final != text) saveRewrite(noteId, final, ask)
                if (connected) {
                    typeOnKeyboard(final, noteId)
                } else {
                    copyToClipboard(final)
                    toast(if (ask != null) "Rewritten and copied (no keyboard connected)" else "Copied (no keyboard connected)")
                }
            } finally {
                _state.update { it.copy(isTyping = false) }
            }
        }
        return true
    }

    private fun copyToClipboard(text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("VoicePad", text))
    }

    /**
     * Types [text] on the connected computer and says what happened.
     *
     * A Bluetooth keyboard can only press the keys of a US layout, so a note
     * dictated in Chinese, Japanese or Korean has nothing to press. That is
     * never allowed to pass in silence: the note's romanization is typed when
     * there is one, and otherwise the text goes to the clipboard with an
     * explanation of why nothing appeared on the computer.
     */
    private suspend fun typeOnKeyboard(text: String, noteId: String?): TypeResult {
        val result = keyboard.type(text)
        when (result.outcome) {
            TypeOutcome.TYPED -> Unit

            TypeOutcome.PARTLY_TYPEABLE -> toast(
                "Typed ${result.typed} characters \u2014 ${result.dropped} have no US keyboard key and were left out.",
                long = true,
            )

            TypeOutcome.NOTHING_TYPEABLE -> {
                val romanized = noteId
                    ?.let { store.note(it)?.currentTranslation?.romanization }
                    ?.takeIf { it.isNotBlank() && it != text }
                val second = romanized?.let { keyboard.type(it) }
                if (second != null && second.typed > 0) {
                    toast("Typed the romanized text: these characters have no US keyboard key.", long = true)
                } else {
                    copyToClipboard(text)
                    toast(
                        "This text uses characters a US keyboard can't type (Chinese, Japanese, emoji). " +
                            "Copied it instead \u2014 paste it, or switch the computer's input method.",
                        long = true,
                    )
                }
            }

            TypeOutcome.BUSY -> toast("Still typing the previous text.")

            TypeOutcome.INTERRUPTED -> {
                copyToClipboard(text)
                toast(
                    "Typing stopped after ${result.typed} characters: the keyboard disconnected. " +
                        "The whole text is on the clipboard.",
                    long = true,
                )
            }

            TypeOutcome.UNAVAILABLE -> {
                copyToClipboard(text)
                toast("The keyboard isn't connected any more. The text is on the clipboard.")
            }
        }
        return result
    }

    /** A short message over the app. Silenced in caption view and OLED captions: there
     *  the words are the whole screen, and a toast across them is a distraction. */
    private fun toast(message: String, long: Boolean = false) {
        Quiet.toast(context, message, long)
    }

    /**
     * Keyboard mode's note actions: types the note again on the computer, as dictated
     * ([prompt] null) or rewritten with [prompt]. Says so when no computer is connected yet.
     */
    fun typeNoteWith(noteId: String, prompt: String?): Boolean {
        if (_state.value.transmitStatus != SinkStatus.CONNECTED) {
            toast("No computer connected yet \u2014 drag the keyboard icon down to pick one.")
            return false
        }
        val note = store.note(noteId) ?: return false
        beginKeyboardSend(note.currentText, noteId, prompt)
        return true
    }

    /** Keyboard mode's tap on a note: types it the way the toggle prefers (prompt 1 with "Transformed", while rewriting is on). */
    fun retypeNote(noteId: String): Boolean =
        typeNoteWith(noteId, if (_state.value.keyboardSend == KeyboardSend.TRANSFORMED && _state.value.rewriteEnabled) _state.value.typePrompt else null)

    /** Types the newest note that has text on the connected computer; says so when there's none. */
    fun typeLatestNote() {
        val latest = latestNote()
        if (latest == null) toast("No note to type yet.") else typeNote(latest.id)
    }

    // Live audio for the microphone panel. Positions are in samples since the recording began.
    val micSampleCount: Int get() = recorder.sampleCount
    val micChannelCount: Int get() = recorder.channelCount
    fun micAudio(from: Int, to: Int): FloatArray = recorder.samples(from, to)
    fun micChannelAudio(channel: Int, from: Int, to: Int): FloatArray = recorder.channelSamples(channel, from, to)
    fun micDetails(): AudioRecorder.CaptureDetails? = recorder.details()

    /** The newest note that has text, if any. */
    fun latestNote(): Note? =
        store.notes.value.filter { !it.archived && it.currentText.isNotBlank() }.maxByOrNull { it.createdAt }

    fun typeNote(noteId: String): Boolean {
        val note = store.note(noteId) ?: return false
        if (_state.value.transmitStatus != SinkStatus.CONNECTED) return false
        beginKeyboardSend(
            note.currentText,
            noteId,
            if (_state.value.keyboardSend == KeyboardSend.TRANSFORMED && _state.value.rewriteEnabled) _state.value.typePrompt else null,
        )
        return true
    }

    private fun saveRewrite(noteId: String, text: String, instruction: String) {
        val prompt = LlmPrompt.presetFor(instruction)?.label
        store.update(noteId) { note ->
            val revisionId = note.revisions.lastOrNull()?.id ?: return@update note
            note.copy(rewrite = NoteRewrite(revisionId, text, prompt))
        }
    }

    /**
     * Called wherever the app copies text (Copy, copy translation, history,
     * auto-copy when a recording finishes). Per the auto-send mode it also
     * types the original or prompt 1's rewrite. Returns whether typing started.
     */
    fun sendToKeyboardIfConnected(text: String, noteId: String? = null): Boolean {
        if (_state.value.transmitStatus != SinkStatus.CONNECTED || text.isBlank()) return false
        if (typingJob?.isActive == true) return false
        return when (_state.value.autoSend) {
            AutoSend.OFF -> false
            AutoSend.ON_COPY -> send(text, prompt = null, copyIfDisconnected = false, noteId = noteId)
            AutoSend.AFTER_LLM -> send(text, _state.value.typePrompt, copyIfDisconnected = false, noteId = noteId)
        }
    }

    fun setAutoSend(mode: AutoSend) {
        prefs.edit { putString("autoSend", mode.name) }
        _state.update { it.copy(autoSend = mode) }
    }

    /** Turns the vocal confirmation gate on or off (off by default). */
    fun setConfirmSendsByVoice(enabled: Boolean) {
        prefs.edit { putBoolean("confirmSendsByVoice", enabled) }
        _state.update { it.copy(confirmSendsByVoice = enabled) }
        if (!enabled) cancelConfirmation()
    }

    /** Turns the mid-recording hum-to-snip on or off (off by default). */
    fun setDetectDuringSpeech(enabled: Boolean) {
        prefs.edit { putBoolean("detectDuringSpeech", enabled) }
        _state.update { it.copy(detectDuringSpeech = enabled) }
    }

                    // region Vocal confirmation gate

    /**
     * Arms the confirm gate for [noteId]: for up to [CONFIRM_TIMEOUT_MS], a hum
     * sends the note (exactly what [copyWhenDone] would have), and silence leaves
     * it alone. One gate at a time; arming a new one replaces the old.
     */
    private fun armConfirmation(noteId: String) {
        cancelConfirmation()
        humDetector.reset()
        humCarry = ShortArray(0)
        humFeedUpTo = recorder.sampleCount
        confirmArmPos = recorder.sampleCount
        confirmNoteId = noteId
        _state.update {
            it.copy(
                confirmingText = store.note(noteId)?.currentText?.takeIf { t -> t.isNotBlank() },
                confirmDeadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS,
            )
        }
        DebugLog.i(TAG, "vocalConfirm: armed for $noteId")
        toast("Say \u201cmm hmm\u201d or tap to send")
        confirmJob = scope.launch {
            val deadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS
            while (isActive && System.currentTimeMillis() < deadline) {
                                if (feedHumFromRecorder()) {
                    confirmNoteId = null
                    clearConfirmingState()
                    discardGateAudio(confirmArmPos)
                    DebugLog.i(TAG, "vocalConfirm: hum heard -> send $noteId")
                    copyWhenDone(noteId)
                    return@launch
                }
                delay(CONFIRM_POLL_MS)
            }
            confirmNoteId = null
            clearConfirmingState()
            discardGateAudio(confirmArmPos)
            DebugLog.i(TAG, "vocalConfirm: timed out for $noteId (no hum)")
        }
    }

    /**
     * A tap on the waiting bubble: sends the held note exactly as a hum would.
     * Does nothing once the gate has resolved (sent, timed out or cancelled).
     */
    fun confirmByTap() {
        val noteId = confirmNoteId ?: return
        if (confirmJob?.isActive != true) return
        confirmJob?.cancel()
        confirmJob = null
        confirmNoteId = null
        clearConfirmingState()
        discardGateAudio(confirmArmPos)
        DebugLog.i(TAG, "vocalConfirm: tapped -> send $noteId")
        copyWhenDone(noteId)
    }

    /** Stops the gate without sending or editing. */
    private fun cancelConfirmation() {
        confirmJob?.cancel()
        confirmJob = null
        confirmNoteId = null
        clearConfirmingState()
    }

    /** Clears the "waiting for a hum" state the bubble shows. */
    private fun clearConfirmingState() {
        _state.update { it.copy(confirmingText = null, confirmDeadline = null) }
    }

    /** Drops the confirm gate's audio (the hum) so it isn't transcribed into the next note. */
    private fun discardGateAudio(from: Int) {
        val s = session ?: return
        val to = recorder.sampleCount
        s.pending.removeAll { it.start >= from }
        s.pending.replaceAll { if (it.start < from && it.end > from) Span(it.start, from) else it }
        // Reset the speech detector so the gate audio never becomes text, and
        // resume detection from after the gate.
        s.detector = newDetector()
        s.detectedUpTo = to
        s.quietAt = to
        s.lastQuietAt = to
        s.lastVoiceAt = to
        s.tail = LiveSegment("", s.tail.language)
        _state.update { it.copy(liveText = s.committedText) }
    }

    /** Feeds the newest audio to the live hum detector; snips the note when a hum lands. */
    private fun maybeSnipOnHum() {
        // Only listen for a mid-recording hum while this toggle is on.
        if (!_state.value.detectDuringSpeech) {
            liveHumFeedUpTo = recorder.sampleCount
            liveHumCarry = ShortArray(0)
            liveHumDetector.reset()
            return
        }
        // The confirm gate's hum is a confirmation, not a snip: skip it.
        if (_state.value.confirmingText != null) {
            liveHumFeedUpTo = recorder.sampleCount
            liveHumCarry = ShortArray(0)
            liveHumDetector.reset()
            return
        }
        val now = recorder.sampleCount
        if (now <= liveHumFeedUpTo) return
        val samples = recorder.samples(liveHumFeedUpTo, now)
        liveHumFeedUpTo = now
        if (samples.isEmpty()) return
        val shorts = ShortArray(samples.size) { i -> (samples[i].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort() }
        val combined = if (liveHumCarry.isEmpty()) shorts else {
            val out = ShortArray(liveHumCarry.size + shorts.size)
            System.arraycopy(liveHumCarry, 0, out, 0, liveHumCarry.size)
            System.arraycopy(shorts, 0, out, liveHumCarry.size, shorts.size)
            out
        }
        val frame = liveHumDetector.frameSamples()
        var index = 0
        var fired = false
        while (index + frame <= combined.size) {
            if (liveHumDetector.feed(combined.copyOfRange(index, index + frame))) fired = true
            index += frame
        }
        liveHumCarry = combined.copyOfRange(index, combined.size)
        if (fired) {
            liveHumDetector.reset()
            liveHumCarry = ShortArray(0)
            snipOnHum()
        }
    }

    private fun snipOnHum() {
        val s = session ?: return
        if (!_state.value.isRecording) return
        // The hum both cuts and confirms: this note is sent the moment it
        // finishes transcribing, skipping the confirm gate.
        s.snipConfirmed = true
        // The hum is the tail of the current note: drop it from the transcription,
        // then cut the note here instead of waiting for the silence auto-split.
        val humStart = maxOf(s.origin, recorder.sampleCount - AudioRecorder.SAMPLE_RATE * 3 / 2)
        discardGateAudio(humStart)
        split()
    }

                    /**
     * Reads the mic's newest 16 kHz mono samples, converts them to the short PCM
     * [HumDetector] expects, and feeds them in 20 ms frames. True when a hum has
     * just completed.
     */
    private fun feedHumFromRecorder(): Boolean {
        val now = recorder.sampleCount
        if (now <= humFeedUpTo) return false
        val samples = recorder.samples(humFeedUpTo, now)
        humFeedUpTo = now
        if (samples.isEmpty()) return false
        val shorts = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
        }
        val combined = if (humCarry.isEmpty()) shorts else {
            val out = ShortArray(humCarry.size + shorts.size)
            System.arraycopy(humCarry, 0, out, 0, humCarry.size)
            System.arraycopy(shorts, 0, out, humCarry.size, shorts.size)
            out
        }
        val frame = humDetector.frameSamples()
        var index = 0
        var fired = false
        while (index + frame <= combined.size) {
            if (humDetector.feed(combined.copyOfRange(index, index + frame))) fired = true
            index += frame
        }
        humCarry = combined.copyOfRange(index, combined.size)
        return fired
    }

    // endregion

    /**
     * Starts the keyboard-send interstitial: shows the raw transcription and the
     * model's rewrite side by side, then sends the toggle's default when the
     * timer runs out (or immediately when the user taps a button). No-op unless a
     * computer is connected and [text] is not blank.
     */
    private fun beginKeyboardSend(text: String, noteId: String?, prompt: String?) {
        if (text.isBlank() || _state.value.transmitStatus != SinkStatus.CONNECTED) return
        clearPendingSendJobs()
        _state.update {
            it.copy(
                pendingSend = PendingKeyboardSend(text, noteId, prompt),
                pendingRewrite = null,
                pendingRewriteFailed = false,
            )
        }
        // Compute the rewrite eagerly (in parallel with the countdown) so it is ready
        // to show. It is its own job, not a child of the countdown: choosing a version
        // cancels the countdown, and a "Transformed" choice must still get the rewrite.
        // With rewriting off there is nothing to prepare: the send goes as dictated.
        if (prompt != null && _state.value.rewriteEnabled) {
            pendingRewriteJob = scope.async {
                val rewrite = interpretationCache[prompt to text] ?: run {
                    // Load the model if it isn't loaded yet rather than giving up at once.
                    if (awaitLlm() == null) null else interpret(text, prompt)
                }
                _state.update {
                    if (it.pendingSend?.original != text) it
                    else if (rewrite == null) it.copy(pendingRewriteFailed = true)
                    else it.copy(pendingRewrite = rewrite)
                }
                rewrite
            }
        }
        val seconds = _state.value.keyboardSendTimerSeconds
        pendingSendJob = scope.launch {
            delay(seconds * 1000L)
            if (_state.value.pendingSend != null) startCommit(_state.value.keyboardSend)
        }
    }

    /** The buttons: send [choice] now, cancelling the countdown. */
    fun chooseKeyboardSend(choice: KeyboardSend) {
        pendingSendJob?.cancel()
        pendingSendJob = null
        startCommit(choice)
    }

    /** The sheet's dismiss: stop waiting and clear the interstitial. */
    fun cancelKeyboardSend() {
        clearPendingSendJobs()
        _state.update { it.copy(pendingSend = null, pendingRewrite = null, pendingRewriteFailed = false) }
    }

    private fun clearPendingSendJobs() {
        pendingSendJob?.cancel()
        pendingSendJob = null
        pendingRewriteJob?.cancel()
        pendingRewriteJob = null
    }

    /**
     * Commits [choice], replacing a commit that is still waiting for the rewrite
     * (so tapping "Transcription" while "Transformed" is preparing sends the
     * transcription instead).
     */
    private fun startCommit(choice: KeyboardSend) {
        if (commitSendJob?.isActive == true) {
            if (commitSendTyping) return
            commitSendJob?.cancel()
        }
        commitSendTyping = false
        commitSendJob = scope.launch { commitKeyboardSend(choice) }
    }

    /**
     * Copies and types [choice]'s version, then clears the interstitial. For
     * "Transformed" it waits for the rewrite to finish (the sheet keeps showing
     * "Preparing…") instead of sending the transcription in its place; it falls
     * back to the transcription only when the rewrite is unavailable, and says so.
     */
    private suspend fun commitKeyboardSend(choice: KeyboardSend) {
        val pending = _state.value.pendingSend ?: return
        val rewrite = if (choice == KeyboardSend.TRANSFORMED && pending.prompt != null) {
            _state.value.pendingRewrite ?: pendingRewriteJob?.await()
        } else {
            null
        }
        // The interstitial may have been dismissed or replaced while we waited.
        if (_state.value.pendingSend !== pending) return
        val text = KeyboardSend.textToSend(choice, pending.original, rewrite)
        commitSendTyping = true
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("VoicePad", text))
        val result = if (_state.value.transmitStatus == SinkStatus.CONNECTED) {
            typeOnKeyboard(text, pending.noteId)
        } else {
            null
        }
        if (choice == KeyboardSend.TRANSFORMED && rewrite != null && rewrite != pending.original && pending.noteId != null) {
            pending.prompt?.let { saveRewrite(pending.noteId, rewrite, it) }
        }
        when {
            // Nothing reached the computer's text field: say the honest thing.
            result == null -> toast("Copied \u2014 no computer is connected.")
            // Partial, empty, busy and interrupted sends were already explained by
            // typeOnKeyboard, from the type result rather than a guess.
            result.outcome != TypeOutcome.TYPED -> Unit
            else -> toast(
                when {
                    choice == KeyboardSend.TRANSCRIBED -> "Sent the transcription"
                    rewrite != null -> "Sent the transformed version"
                    else -> "Transform unavailable \u2014 sent the transcription"
                },
            )
        }
        pendingRewriteJob = null
        commitSendTyping = false
        _state.update { it.copy(pendingSend = null, pendingRewrite = null, pendingRewriteFailed = false) }
    }

    /** Which version a keyboard send types by default (the interstitial's countdown default). */
    fun setKeyboardSend(mode: KeyboardSend) {
        prefs.edit { putString("keyboardSend", mode.name) }
        _state.update { it.copy(keyboardSend = mode) }
    }

    /** How long the keyboard-send interstitial waits before sending, clamped to the valid range. */
    fun setKeyboardSendTimerSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(KeyboardSendTimer.RANGE)
        prefs.edit { putInt("keyboardSendTimerSeconds", clamped) }
        _state.update { it.copy(keyboardSendTimerSeconds = clamped) }
    }

    fun stopTyping() {
        typingJob?.cancel()
    }

    // endregion

    // region Residency: which models sit in memory

    /**
     * The pinned-notes page opened or closed. It is the one place the note model stays hot:
     * there it loads and the speech models step aside; leaving releases it and loads them
     * back, so the next recording starts on a warm model (see [Residency]).
     */
    fun setPinnedPageVisible(visible: Boolean) {
        if (visible == pinnedPageVisible) return
        pinnedPageVisible = visible
        // The page being open is itself the reason to stay loaded: an idle release would undo it.
        if (visible) llmIdleJob?.cancel()
        reconcileResidency()
        // Going hot is also when the notes that were waiting for the model get read.
        if (visible && Residency.allowsAutomaticWork(residencyWhere())) processExtractions()
    }

    /** The app came to the front, or left it: nothing stays hot behind another app. */
    fun setAppInFront(front: Boolean) {
        if (front == appInFront) return
        appInFront = front
        reconcileResidency()
    }

    /** Where the user is, as far as the models are concerned. */
    private fun residencyWhere() = Residency.Where(
        pinnedPage = pinnedPageVisible,
        appInFront = appInFront,
        llmEnabled = _state.value.llmEnabled,
        micBusy = _state.value.isRecording || conversationActive,
    )

    /**
     * Loads and releases models to match where the user is, and does nothing when they already
     * match. Idempotent: safe to call from every place that changes what is on screen.
     */
    private fun reconcileResidency() {
        val where = residencyWhere()
        val loaded = Residency.Loaded(
            llm = llm != null,
            llmLoading = llmLoadJob?.isActive == true,
            speech = engine != null,
            speechLoading = loadJob?.isActive == true,
            finalPass = finalPass.state.value.status is FinalPass.Status.Ready,
            finalPassBusy = finalPass.state.value.polishing.isNotEmpty(),
        )
        val move = Residency.move(where, loaded)
        if (move.nothing) return
        DebugLog.i(TAG, "residency: pinned=${where.pinnedPage} enabled=${where.llmEnabled} busy=${where.micBusy} $move")
        if (move.releaseLlm) releaseLlm()
        if (move.loadLlm) loadLlm()
        if (move.unloadFinalPass) finalPass.stepAside()
        if (move.unloadSpeech) unloadSpeechForLlm()
        if (move.loadSpeech) loadEngine()
        if (move.loadFinalPass) finalPass.resume()
    }

    /**
     * Frees the live speech models while the note model has the memory. Never while the
     * microphone is busy: a recording keeps its model until it is done with it.
     *
     * Notes still waiting for transcription keep waiting: the queue runs only while a model is
     * ready, so it steps out at its next turn and starts again when the model is back.
     */
    private fun unloadSpeechForLlm() {
        if (_state.value.isRecording || conversationActive) return
        val job = loadJob
        loadJob?.cancel()
        loadJob = null
        scope.launch {
            // A load in flight finishes (or gives up) first: whatever it leaves behind is
            // released below rather than stranded.
            job?.join()
            // And a call in flight is waited for: freeing a model under a running decode
            // crashes natively.
            val old = engineMutex.withLock { engine.also { engine = null } }
            setStatus(EngineStatus.Idle)
            if (old != null) releaseOffMain(old::release)
        }
    }

    /**
     * Nothing keeps an on-demand load: once the rewrite the user asked for has been idle for
     * [LLM_IDLE_MS], the model goes again — unless the pinned page is open, which asks for it.
     */
    private fun llmMayGoIdle() {
        llmIdleJob?.cancel()
        llmIdleJob = scope.launch {
            // A model still loading (a download can take minutes) is not idle: the ask is
            // answered first, and the model goes a full window after that.
            while (llmLoadJob?.isActive == true) delay(LLM_IDLE_MS)
            delay(LLM_IDLE_MS)
            llmIdleJob = null
            reconcileResidency()
        }
    }

    // endregion

    // region LLM transformer

    fun setLlmEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("llmEnabled", enabled) }
        _state.update { it.copy(llmEnabled = enabled) }
        // Loads only where it may be hot; off, it goes wherever the user is.
        reconcileResidency()
        if (enabled) processExtractions()
    }

    /**
     * Turns the rewrite on or off; the model itself stays governed by [setLlmEnabled].
     * Turning it off stops the live rewrite mid-recording and clears the strip, the
     * same way ending a recording does, so no half-written rewrite lingers on screen.
     */
    fun setRewriteEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("rewriteEnabled", enabled) }
        if (!enabled) {
            // Stop the live rewrite and clear its strip, the way ending a recording does.
            rewriteJob?.cancel()
            _state.update { it.copy(rewriteEnabled = false, liveTransform = null) }
        } else {
            _state.update { it.copy(rewriteEnabled = true) }
        }
    }

    /**
     * Turns the wider task scan on or off. On, every finished note is read for tasks,
     * not just pinned ones; turning it on with the model already on starts the scan
     * at once.
     */
    fun setScanAllNotes(enabled: Boolean) {
        prefs.edit { putBoolean("scanAllNotes", enabled) }
        _state.update { it.copy(scanAllNotes = enabled) }
        if (enabled && _state.value.llmEnabled) processExtractions()
    }

    fun setLlmChoice(choice: LlmChoice) {
        if (choice == _state.value.llmChoice) return
        prefs.edit { putString("llmChoice", choice.name) }
        _state.update { it.copy(llmChoice = choice) }
        // A model in memory is the old one: hot where it may be, gone otherwise.
        if (Residency.wantsLlm(residencyWhere())) loadLlm()
        else if (llm != null || llmLoadJob?.isActive == true) releaseLlm()
    }

    /**
     * Allows or forbids the phone's NPU for the note model — the crash prompt's answer when the
     * app closed while it ran there. The backend is chosen at load, so a loaded model is
     * replaced; the model itself is untouched.
     */
    fun setLlmNpu(allowed: Boolean) {
        if (prefs.getBoolean(LLM_NPU_KEY, true) == allowed) return
        prefs.edit { putBoolean(LLM_NPU_KEY, allowed) }
        if (Residency.wantsLlm(residencyWhere())) loadLlm()
        else if (llm != null || llmLoadJob?.isActive == true) releaseLlm()
    }

    /** Uses [instruction] for the LLM rewrite and remembers it if it's the user's own. */
    /** Sets prompt [slot] (0 = prompt 1, 1 = prompt 2) and remembers it if it's the user's own. */
    fun setTypePrompt(instruction: String, slot: Int = 0) {
        val trimmed = instruction.trim()
        if (trimmed.isEmpty()) return
        val recent = LlmPrompt.remember(_state.value.recentPrompts, trimmed)
        prefs.edit {
            putString(if (slot == 0) "typePrompt" else "typePrompt2", trimmed)
            putString("recentPrompts", JSONArray(recent).toString())
        }
        _state.update {
            if (slot == 0) it.copy(typePrompt = trimmed, recentPrompts = recent)
            else it.copy(typePrompt2 = trimmed, recentPrompts = recent)
        }
    }

    fun forgetPrompt(instruction: String) {
        val recent = _state.value.recentPrompts - instruction
        prefs.edit { putString("recentPrompts", JSONArray(recent).toString()) }
        _state.update { it.copy(recentPrompts = recent) }
    }

    fun llmAdvice(choice: LlmChoice): LlmAdvice {
        val advice = LlmGuidance.advice(deviceSpecs, _state.value.engineChoice, choice)
        return if (_state.value.capabilityTier == CapabilityTier.LITE && !CapabilityDetector.llmFitsLite(choice)) {
            LlmAdvice(Guidance.NOT_RECOMMENDED, "Too heavy for Lite mode.")
        } else {
            advice
        }
    }

    fun setCellularDownloads(policy: MobileData) {
        prefs.edit { putString("cellularDownloads", policy.name) }
        _state.update { it.copy(cellularDownloads = policy) }
    }

    /** Sets Lite or Full by hand; setting it to what the hardware check found clears the override. */
    fun setCapabilityTier(tier: CapabilityTier) {
        // Choosing a tier by hand is the way out of a speed step down: the next model gets
        // measured on its own turns, not on the ones that pushed the last one down.
        rtfWindow.reset()
        prefs.edit { if (tier == detectedTier) remove("capabilityTier") else putString("capabilityTier", tier.name) }
        _state.update { it.copy(capabilityTier = tier) }
    }

    /**
     * After the app died running a large speech model: switch to a lighter one
     * (and to Lite mode, so the heavy ones stop being suggested).
     *
     * A lighter model only counts if it still understands what the user speaks; when there is
     * none, the model stays and Lite mode is the whole change — better a model that might
     * crash again than one that transcribes in the wrong language.
     */
    fun downgradeSpeechModel() {
        setCapabilityTier(CapabilityTier.LITE)
        if (_state.value.captureTuning.roomCapture) {
            // Background voices is what forces Whisper Turbo: turning it off is the lighter model.
            setCaptureTuning(CaptureTuning.NEAR_FIELD)
        } else {
            CapabilityDetector.lighterEngine(_state.value.engineChoice, spokenLanguages())?.let(::setEngineChoice)
        }
    }

    /**
     * What the crash dialog offers for [downgradeSpeechModel], or null when nothing is lighter.
     *
     * The model named is the one the step down will really pick, languages included; when no
     * lighter model keeps the language, the offer is Lite mode rather than a switch that would
     * stop transcribing it.
     */
    fun lighterSpeechOffer(): String? {
        val s = _state.value
        if (s.captureTuning.roomCapture) return "Turn off background voices"
        CapabilityDetector.lighterEngine(s.engineChoice, spokenLanguages())?.let { return "Use ${it.shortName} instead" }
        return if (CapabilityDetector.hasLighterRung(s.engineChoice)) "Use Lite mode" else null
    }

    /**
     * After the app died running the LLM: a smaller model if there is one,
     * otherwise turn the LLM off.
     */
    fun downgradeLlm() {
        val smaller = CapabilityDetector.smallerLlm(_state.value.llmChoice)
        if (smaller != null) setLlmChoice(smaller) else setLlmEnabled(false)
    }

    /** Loads the chosen model; [force] loads it for one-off rewrites even with the toggle off. */
    fun loadLlm(force: Boolean = false) {
        if (!_state.value.llmEnabled && !force) return
        val choice = _state.value.llmChoice
        val previous = llmLoadJob
        previous?.cancel()
        llmLoadJob = scope.launch {
            // A cancelled load may still be inside native code; let it finish
            // so two models are never loading (and resident) at once.
            previous?.join()
            llmMutex.withLock { llm?.let { releaseOffMain(it::release) }; llm = null }
            setLlmStatus(LlmStatus.Loading(0.0, !llmModels.isInstalled(choice)))
            try {
                llmModels.install(choice, { downloads.clear(choice.displayName, choice.downloadSizeMb) }) { p ->
                    setLlmStatus(LlmStatus.Loading(p, true))
                }
                setLlmStatus(LlmStatus.Loading(1.0, false))
                // Which backend can take it is decided before the load: the NPU is a different
                // session and a different set of library calls, and it never falls back on its own.
                val phone = npuPhone(choice)
                val onNpu = LlmNpu.plan(choice, phone).onNpu
                val engine = withContext(Dispatchers.Default) {
                    modelDownloads.load(choice.model, onDamaged = { llmDamaged(choice) }) {
                        // An NPU that won't take the model still leaves the note model working:
                        // the same file loads on the CPU straight after.
                        if (onNpu) loadLlmOnNpu(choice) ?: run {
                            DebugLog.w(TAG, "${choice.shortName} wouldn't load on the NPU — loading it on the CPU instead")
                            cpuLlmEngine(choice)
                        } else cpuLlmEngine(choice)
                    }
                }
                llmMutex.withLock {
                    if (isActive) {
                        llm = engine
                    } else {
                        releaseOffMain(engine::release)
                    }
                }
                ensureActive()
                setLlmStatus(LlmStatus.Ready)
            } catch (e: CancellationException) {
                throw e
            } catch (_: DamagedModelException) {
                llmDamaged(choice)
            } catch (e: Throwable) {
                setLlmStatus(LlmStatus.Failed(e.message ?: e.toString()))
            }
        }
    }

    /** Models whose file was damaged once since the app started, so a bad server isn't asked forever. */
    private val llmsDamaged = mutableSetOf<LlmChoice>()

    /**
     * The note model on the CPU: the portable path, and what an NPU failure falls back to.
     * Call from a background thread.
     */
    private fun cpuLlmEngine(choice: LlmChoice): LlmEngine =
        createLlmEngine(llmModels.file(choice), context.applicationInfo.nativeLibraryDir, noThinking = choice.noThinking)

    /**
     * The note model on the Hexagon NPU, or null with everything put back.
     *
     * The engine keeps the process-wide [NpuSession] slot for as long as it is loaded (the HTP
     * holds one session, and the memory is the thing that's exclusive), so the slot is taken
     * here — waiting [SLOT_WAIT_MS] for another model to let go — and every way out of this
     * method that doesn't return an engine frees it first: the CPU load that follows must not
     * queue behind a leak. Call from a background thread.
     */
    private suspend fun loadLlmOnNpu(choice: LlmChoice): LlmEngine? {
        if (npuLlmStalled) {
            // One stalled load per run: the CPU is a fine place for the note model.
            DebugLog.i(TAG, "the NPU stalled on a load earlier — ${choice.shortName} loads on the CPU")
            return null
        }
        // Opening the pinned page frees the final pass's model in the same breath, so a slot
        // that is busy this instant is usually free a moment later: wait, don't give up on it.
        if (!NpuSession.acquire(SLOT_WAIT_MS)) {
            DebugLog.i(TAG, "the NPU is still in use — ${choice.shortName} loads on the CPU")
            return null
        }
        // The kernel comes out of the engine's assets; it can fail on a phone whose NPU the
        // probe liked, and that failure is exactly as fatal as a failed load.
        val kernel = runCatching {
            CrashGuard.during(CrashGuard.Risky.NPU_LLM) { Npu.unpackKernel(context) }
        }.getOrElse { e ->
            DebugLog.w(TAG, "couldn't unpack the NPU kernel for ${choice.shortName}", e)
            NpuSession.release()
            return null
        }
        // A load that follows the final pass's HTP session can stop dead inside llama_context
        // (measured on the Find N6), and a hang is not an error the engine can report: the call
        // only ends when it ends. So it gets a thread of its own and a deadline — a pool worker
        // is no use here, as a stalled load also starves the coroutine that would time it out.
        val engine = loadOnOwnThread(choice, kernel)
        if (engine == null) return null
        DebugLog.i(TAG, "${choice.shortName} loaded on the NPU from ${kernel.absolutePath} (onNpu=${engine.onNpu})")
        return engine
    }

    /**
     * [loadLlmOnNpu]'s native call, bounded by [NPU_LOAD_TIMEOUT_MS]. A model that lands after
     * that is freed on arrival: it holds the DSP memory the next NPU load would need.
     */
    private suspend fun loadOnOwnThread(choice: LlmChoice, kernel: File): LlmEngine? {
        val landed = AtomicReference<LlmEngine?>()
        val failed = AtomicReference<Throwable?>()
        val abandoned = AtomicBoolean(false)
        npuLoader.submit {
            val engine = try {
                createLlmEngine(
                    llmModels.file(choice),
                    context.applicationInfo.nativeLibraryDir,
                    noThinking = choice.noThinking,
                    npuKernelDir = kernel.absolutePath,
                )
            } catch (e: Throwable) {
                failed.set(e)
                null
            } ?: return@submit
            if (abandoned.get()) runCatching { engine.release() } else landed.set(engine)
        }
        // Bounded wait, on a thread that is not the one that would resume a coroutine: the
        // deadline has to hold even when the load has taken the dispatcher down with it.
        val engine = withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + NPU_LOAD_TIMEOUT_MS
            while (landed.get() == null && failed.get() == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            landed.get()
        }
        if (engine != null) return engine
        abandoned.set(true)
        // The load may have landed between the wait and now: that one is ours to free.
        landed.getAndSet(null)?.let { late -> NpuSession.release(); runCatching { late.release() }; return null }
        failed.get()?.let { e ->
            DebugLog.w(TAG, "${choice.shortName} wouldn't load on the NPU (${LlamaModel.lastError().ifBlank { "no reason" }}): ${e.message}")
            NpuSession.release()
            return null
        }
        npuLlmStalled = true
        DebugLog.w(TAG, "the NPU didn't load ${choice.shortName} in ${NPU_LOAD_TIMEOUT_MS / 1000} s — the CPU takes it for this run")
        NpuSession.release()
        return null
    }

    /** Set when an NPU load stopped dead: the rest of this run's note model work is the CPU's. */
    private var npuLlmStalled = false

    /** One thread for NPU loads, so a stalled one can be left behind without taking a pool worker. */
    private val npuLoader = Executors.newCachedThreadPool { r ->
        Thread(r, "voicepad-npu-load").apply { isDaemon = true }
    }

    /**
     * What the phone can do with the NPU for this model, logged as it is decided. Only looked
     * at here: [loadLlmOnNpu] taking the slot is what really decides.
     */
    private suspend fun npuPhone(choice: LlmChoice): LlmNpu.Phone {
        // The chip gate is the final pass's, unchanged: the tested list first, so a phone nobody
        // measured never loads the NPU library, and the arch probe inside the crash mark.
        val gate = if (choice.runsOnNpu) {
            withContext(Dispatchers.Default) { runCatching { NpuGate.isSupported(context) }.getOrNull() }
        } else null
        val phone = LlmNpu.Phone(
            npuSupported = gate,
            allowed = prefs.getBoolean(LLM_NPU_KEY, true),
            free = NpuSession.isFree,
        )
        DebugLog.i(TAG, "note model backend: ${LlmNpu.describe(choice, phone, LlmNpu.plan(choice, phone))}")
        return phone
    }

    /** [choice]'s file is damaged and already deleted: stop using the model and download it again, once. */
    private fun llmDamaged(choice: LlmChoice) {
        scope.launch {
            llmLoadJob?.join()
            // Turned off or switched meanwhile: it downloads again when it's next wanted.
            if (_state.value.llmChoice != choice || _state.value.llmStatus == LlmStatus.Idle) return@launch
            interpretationCache.clear()
            if (llmsDamaged.add(choice)) {
                toast("${choice.shortName}'s file was damaged. Downloading it again.", long = true)
                loadLlm(force = true)
            } else {
                llmsDamaged -= choice
                releaseLlm()
                setLlmStatus(LlmStatus.Failed("The model's file was damaged again. Try again later."))
            }
        }
    }

    private fun releaseLlm() {
        llmIdleJob?.cancel()
        llmIdleJob = null
        val job = llmLoadJob
        job?.cancel()
        llmLoadJob = null
        setLlmStatus(LlmStatus.Idle)
        scope.launch {
            job?.join()
            llmMutex.withLock { llm?.let { releaseOffMain(it::release) }; llm = null }
        }
    }

    /**
     * Frees a model on a worker thread: unmapping a large one can take long enough
     * to freeze the screen. Finishes even if the caller is cancelled meanwhile.
     */
    private suspend fun releaseOffMain(release: () -> Unit) =
        withContext(NonCancellable + Dispatchers.Default) { release() }

    private fun setLlmStatus(status: LlmStatus) = _state.update { it.copy(llmStatus = status) }

    /** Recent rewrites keyed by (prompt, text), so showing an interpretation and then sending it runs the model once. */
    private val interpretationCache = object : LinkedHashMap<Pair<String, String>, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, String>?) = size > 16
    }

    /** Whether a model is loaded and can rewrite right now. */
    val llmReady: Boolean get() = llm != null

    /** Starts loading the model if it isn't loaded or loading (for one-off rewrites). */
    fun ensureLlm() {
        if (llm == null && _state.value.llmStatus !is LlmStatus.Loading) loadLlm(force = true)
        // Loaded for a one-off, not to stay: it is let go once the asking stops.
        llmMayGoIdle()
    }

    /**
     * The model's rewrite of [text] with [prompt], or null if it failed. Cached. Loads the
     * model when it isn't loaded — a rewrite the user asked for works wherever they are, and
     * the model is let go again once they stop asking (see [llmMayGoIdle]). Holds [llmMutex]
     * for the whole call so the engine can't be released underneath it.
     */
    suspend fun interpret(text: String, prompt: String): String? {
        if (text.isBlank()) return null
        interpretationCache[prompt to text]?.let { return it }
        if (awaitLlm() == null) return null
        try {
            val result = llmMutex.withLock {
                val engine = llm ?: return null
                try {
                    // The user's dictionary words, so the rewrite spells them their way.
                    val instruction = LlmPrompt.withVocabulary(prompt, dictionaries.activeWords())
                    withContext(Dispatchers.Default) {
                        val first = engine.transform(text, instruction)
                        // The worked example came back instead of an edit: ask once more without it.
                        if (LlmPrompt.isExampleEcho(first)) {
                            engine.transformStream(text, instruction, withExample = false) { }
                        } else {
                            first
                        }
                    }.takeIf { it.isNotBlank() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            } ?: return null
            interpretationCache[prompt to text] = result
            return result
        } finally {
            llmMayGoIdle()
        }
    }

    /** The instruction the live rewrite follows. */
    private fun rewriteInstruction(): String =
        _state.value.typePrompt.ifBlank { LlmPrompt.DICTATION.instruction }

    /** The name of the instruction, shown above the rewrite. */
    private fun rewriteLabel(): String = LlmPrompt.presetFor(rewriteInstruction())?.label ?: "Rewrite"

    /**
     * Rewrites the live transcript one finished utterance at a time: each is done
     * once and then left alone, so words already written are never thrown away. Only
     * the utterance still being spoken is redone — one run at a time — and it is
     * shown as it arrives.
     */
    private fun rewriteLive(s: LiveSession) {
        if (!_state.value.llmEnabled || !_state.value.rewriteEnabled) return
        // One run at a time: a newer request is picked up by the loop when the run in
        // hand finishes, rather than cancelling it and starting over.
        if (rewriteJob?.isActive == true) return
        rewriteJob = scope.launch {
            try {
                liveRewrite(s)
            } finally {
                // A rewrite is not a reason to keep the model: it goes once the asking stops.
                llmMayGoIdle()
            }
        }
    }

    /** The loop behind [rewriteLive]: finished utterances first, then the one being spoken. */
    private suspend fun liveRewrite(s: LiveSession) {
        while (true) {
            delay(LIVE_TRANSFORM_DEBOUNCE_MS)
            // Rewriting was turned off mid-recording: stop where we are.
            if (!_state.value.rewriteEnabled) return
            if (awaitLlm() == null) return
            val instruction = rewriteInstruction()
            // One quiet pass for each finished utterance that doesn't have one yet.
            for (segment in s.segments) {
                if (segment.rewritten != null || !NoSpeechText.isSubstantive(segment.text)) continue
                val made = try {
                    rewrite(segment.text, instruction)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    DebugLog.w(TAG, "rewrite of a finished utterance failed", e)
                    return
                }
                segment.rewritten = made
                publishLiveRewrite(s, LiveTransform.Status.DONE)
            }
            if (s !== session) return
            publishLiveRewrite(s)
            val tail = s.tail
            if (tail.text.isBlank()) return
            var first = true
            val made = try {
                rewrite(
                    tail.text,
                    instruction,
                    onChunk = { chunk ->
                    _state.update { state ->
                        val running = state.liveTransform
                            ?: LiveTransform(settled = settledRewrite(s), label = rewriteLabel())
                        state.copy(
                            liveTransform = running.copy(
                                settled = settledRewrite(s),
                                tail = if (first) {
                                    first = false
                                    chunk
                                } else {
                                    running.tail + chunk
                                },
                                status = LiveTransform.Status.WRITING,
                            ),
                        )
                    }
                    },
                    onReset = {
                        // The reply shown was the example, not an edit: start over.
                        first = true
                        _state.update { state ->
                            state.copy(
                                liveTransform = (state.liveTransform ?: LiveTransform(settled = settledRewrite(s), label = rewriteLabel()))
                                    .copy(tail = "", status = LiveTransform.Status.WAITING),
                            )
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.w(TAG, "rewrite of the spoken tail failed", e)
                return
            }
            // The words moved on while this was being written: leave it on screen
            // (still writing) and go round again for the newer ones.
            if (s.tail === tail) {
                tail.rewritten = made
                publishLiveRewrite(s, LiveTransform.Status.DONE)
                return
            }
            if (s !== session) return
        }
    }

    /** The settled part of [s]'s rewrite: every finished utterance that has one. */
    private fun settledRewrite(s: LiveSession): String = s.segments.mapNotNull { it.rewritten }.joinToString(" ")

    /** Pushes [s]'s rewrite to the UI: finished utterances, then the one being spoken. */
    private fun publishLiveRewrite(s: LiveSession, status: LiveTransform.Status = LiveTransform.Status.WAITING) {
        if (!_state.value.llmEnabled || !_state.value.rewriteEnabled) return
        val settled = settledRewrite(s)
        val tail = s.tail.rewritten.orEmpty()
        if (settled.isEmpty() && tail.isEmpty()) return
        _state.update {
            it.copy(liveTransform = LiveTransform(settled = settled, tail = tail, status = status, label = rewriteLabel()))
        }
    }

    /** The rewrite of every live segment, when there is one for all of them. */
    private fun liveRewriteFor(segments: List<LiveSegment>, revisionId: String): NoteRewrite? {
        if (!_state.value.llmEnabled || !_state.value.rewriteEnabled || segments.isEmpty() || segments.any { it.rewritten == null }) return null
        val text = segments.mapNotNull { it.rewritten }.joinToString(" ")
        if (text.isBlank()) return null
        return NoteRewrite(revisionId = revisionId, text = text, prompt = rewriteLabel())
    }

    /**
     * One pass through the model, holding the engine so two rewrites never overlap.
     * A reply that is the worked example come back is not an edit, so it is asked
     * again once without the example ([onReset] clears whatever was shown).
     */
    private suspend fun rewrite(
        text: String,
        instruction: String,
        onChunk: (String) -> Unit = {},
        onReset: () -> Unit = {},
    ): String = llmMutex.withLock {
        val current = llm ?: throw IllegalStateException("The model isn't loaded.")
        // The user's dictionary words, so the rewrite spells them their way.
        val ask = LlmPrompt.withVocabulary(instruction, dictionaries.activeWords())
        val first = current.transformStream(text, ask, onChunk = onChunk)
        if (!LlmPrompt.isExampleEcho(first)) return@withLock first
        DebugLog.i(TAG, "reply was the worked example; asking again without it")
        onReset()
        current.transformStream(text, ask, withExample = false, onChunk = onChunk)
    }

    // Tasks in notes

    /**
     * Reads notes for to-dos, reminders and events, one at a time, and only while the pinned
     * page is open: that page is where the model is hot and where tasks are shown, and the
     * backlog scan anywhere else is what made the phone hang (see [Residency]). Pinned notes
     * always, and with [UiState.scanAllNotes] on, every finished note. Newest first, and notes
     * that sound like commands ("remind me to", 提醒) go to the front of the queue (see
     * [TaskSignals]). Never while recording or in a conversation: the model and the speech
     * model share the phone's memory, and the microphone comes first.
     */
    private fun processExtractions() {
        if (!_state.value.llmEnabled) {
            if (_state.value.taskScan.manual) updateScan { it.copy(manual = false, paused = "The on-device model is off.") }
            return
        }
        if (!Residency.allowsAutomaticWork(residencyWhere())) {
            // Leaving the page mid-scan stops it; what was read stays read.
            if (_state.value.taskScan.manual || _state.value.taskScan.running) {
                updateScan { it.copy(paused = "Paused: reading happens on the pinned page.") }
            }
            return
        }
        if (extractJob?.isActive == true) return
        extractJob = scope.launch {
            updateScan { it.copy(paused = null, readThisRun = 0) }
            while (true) {
                val s = _state.value
                val held = when {
                    !s.llmEnabled -> "The on-device model is off."
                    !Residency.allowsAutomaticWork(residencyWhere()) -> "Paused: reading happens on the pinned page."
                    s.isRecording -> "Paused while you record: the microphone comes first."
                    conversationActive -> "Paused during a conversation: listening comes first."
                    else -> null
                }
                if (held != null) {
                    // Only worth saying when there's something left to read.
                    val left = TaskSignals.nextToScan(store.notes.value, extractionTried, MAX_AUTO_ATTEMPTS, s.scanAllNotes || s.taskScan.manual) != null
                    updateScan { it.copy(paused = if (left) held else null) }
                    break
                }
                // A manual "scan all" walks the same queue as the automatic reader,
                // with unpinned notes in it too.
                val next = TaskSignals.nextToScan(
                    store.notes.value, extractionTried, MAX_AUTO_ATTEMPTS, s.scanAllNotes || s.taskScan.manual,
                )
                if (next == null) {
                    updateScan { it.copy(manual = false, paused = null) }
                    break
                }
                val reason = TaskSignals.reason(next.currentText)
                if (TaskSignals.hasCommandPhrase(next.currentText)) {
                    DebugLog.i(TAG, "tasks: prioritized note ${next.id} (${TaskSignals.signalsIn(next.currentText).joinToString()})")
                }
                extractionTried += next.id + ":" + next.revisions.lastOrNull()?.id
                val title = com.voicepad.app.data.PinBoard.title(next, maxWords = 8)
                val started = System.currentTimeMillis()
                updateScan { it.copy(currentNoteId = next.id, currentTitle = title, currentReason = reason, startedAt = started) }
                try {
                    extractTasks(next.id)
                } finally {
                    val done = store.note(next.id)?.extraction
                    updateScan {
                        it.withRead(
                            com.voicepad.app.tasks.TaskRead(
                                noteId = next.id,
                                title = title,
                                reason = reason,
                                millis = System.currentTimeMillis() - started,
                                found = done?.items?.count { t -> !t.dismissed } ?: 0,
                                failed = done?.status == ExtractionStatus.FAILED,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun updateScan(change: (com.voicepad.app.tasks.TaskScanState) -> com.voicepad.app.tasks.TaskScanState) =
        _state.update { it.copy(taskScan = change(it.taskScan)) }

    /**
     * Reads every note for tasks once, pinned or not, in the same order the
     * automatic reader uses: notes that sound like commands first, then ones
     * with an action or a day in them, then newest first.
     */
    fun scanAllNow() {
        if (!_state.value.llmEnabled) {
            showError("Turn on the on-device model in Settings to find tasks in notes.")
            return
        }
        // Notes skipped this session (the model failed once) get another go.
        extractionTried.clear()
        updateScan { it.copy(manual = true, paused = null) }
        processExtractions()
    }

    /**
     * Stops a manual scan after the note being read now; the automatic reader
     * carries on with pinned notes (or every note, with the scan-all setting).
     */
    fun stopScan() = updateScan { it.copy(manual = false) }

    /**
     * Reads [noteId] for tasks now (a card's "Find tasks"), loading the model
     * if it isn't loaded. Reports why not when the model is off.
     */
    fun findTasks(noteId: String) {
        if (!_state.value.llmEnabled) {
            showError("Turn on the on-device model in Settings to find tasks in notes.")
            return
        }
        // A tap is the user asking, wherever they are: the model loads for it, and is let go
        // once it has been idle (see [llmMayGoIdle]).
        scope.launch {
            try {
                extractTasks(noteId, force = true)
            } finally {
                llmMayGoIdle()
            }
        }
    }

    private suspend fun extractTasks(noteId: String, force: Boolean = false) {
        val note = store.note(noteId) ?: return
        val revision = note.revisions.lastOrNull()?.takeIf { it.text.isNotBlank() } ?: return
        val previous = note.extraction
        val attempts = previous?.takeIf { it.revisionId == revision.id && !force }?.attempts ?: 0
        store.update(noteId) {
            it.copy(extraction = NoteExtraction(revision.id, ExtractionStatus.PENDING, previous?.items.orEmpty(), attempts + 1))
        }
        val outcome = try {
            if (awaitLlm() == null) throw IllegalStateException("The model couldn't load.")
            val reply = llmMutex.withLock {
                val engine = llm ?: throw IllegalStateException("The model isn't loaded.")
                val wantsExampleTurn = _state.value.llmChoice.usesNegativeExampleTurn
                engine.complete(
                    TaskPrompt.systemFor(wantsExampleTurn),
                    TaskPrompt.EXAMPLE_IN,
                    TaskPrompt.EXAMPLE_OUT,
                    TaskPrompt.user(revision.text),
                    TaskPrompt.maxTokens(revision.text),
                    TaskPrompt.GRAMMAR,
                    example2In = if (wantsExampleTurn) TaskPrompt.EXAMPLE_NONE_IN else "",
                    example2Out = if (wantsExampleTurn) TaskPrompt.EXAMPLE_NONE_OUT else "",
                )
            }
            val found = NoteTasks.fromReply(reply, revision.text, note.createdAt)
            DebugLog.i(TAG, "tasks: ${found.size} kept of ${TaskPrompt.parse(reply).size} found")
            NoteExtraction(
                revision.id, ExtractionStatus.DONE,
                NoteTasks.merge(previous?.items.orEmpty(), found),
                attempts + 1,
                model = _state.value.llmChoice.shortName,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            NoteExtraction(
                revision.id, ExtractionStatus.FAILED, previous?.items.orEmpty(), attempts + 1,
                error = e.message ?: "Couldn't read this note for tasks.",
            )
        }
        // Only store it if the text didn't change while the model read it.
        store.update(noteId) { if (it.revisions.lastOrNull()?.id == revision.id) it.copy(extraction = outcome) else it }
    }

    private fun updateTask(noteId: String, taskId: String, change: (NoteTask) -> NoteTask) = store.update(noteId) { note ->
        val e = note.extraction ?: return@update note
        note.copy(extraction = e.copy(items = e.items.map { if (it.id == taskId) change(it) else it }))
    }

    fun setTaskDone(noteId: String, taskId: String, done: Boolean) {
        if (done) TaskReminders.cancel(context, noteId, taskId)
        updateTask(noteId, taskId) { it.copy(done = done, reminderAt = if (done) null else it.reminderAt) }
    }

    fun dismissTask(noteId: String, taskId: String) {
        TaskReminders.cancel(context, noteId, taskId)
        updateTask(noteId, taskId) { it.copy(dismissed = true, reminderAt = null) }
    }

    /** Sets (or with null, clears) a reminder notification for a task at [at]. */
    fun setTaskReminder(noteId: String, task: NoteTask, at: Long?) {
        if (at == null) {
            TaskReminders.cancel(context, noteId, task.id)
        } else {
            TaskReminders.schedule(context, noteId, task.id, task.text, at)
        }
        updateTask(noteId, task.id) { it.copy(reminderAt = at) }
    }

    /**
     * Settings' prompt tester: the model's rewrite of [text] with [prompt], streamed
     * to [onChunk] and never cached, loading the model first if it isn't loaded.
     */
    suspend fun tryPrompt(text: String, prompt: String, onChunk: (String) -> Unit, onReset: () -> Unit): String {
        if (awaitLlm() == null) {
            throw IllegalStateException((_state.value.llmStatus as? LlmStatus.Failed)?.message ?: "The model couldn't load.")
        }
        return try {
            rewrite(text, prompt, onChunk, onReset)
        } finally {
            // Trying a prompt is not a reason to keep the model: it is let go once idle.
            llmMayGoIdle()
        }
    }

    /** The loaded engine, waiting for the chosen model to load first (null if it can't). */
    private suspend fun awaitLlm(): LlmEngine? {
        llm?.let { return it }
        if (llmLoadJob?.isActive != true) loadLlm(force = true)
        llmLoadJob?.join()
        return llm
    }

    // endregion

    private fun showError(message: String) = _state.update { it.copy(errorMessage = message) }

    fun dismissError() = _state.update { it.copy(errorMessage = null) }
}
