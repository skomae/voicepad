package com.voicepad.app.conversation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.voicepad.app.CrashGuard
import com.voicepad.app.RecordingController
import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteStore
import com.voicepad.app.data.NoteTranslation
import com.voicepad.app.data.RevisionSource
import com.voicepad.app.data.TranscriptionStatus
import com.voicepad.app.data.TranslationStatus
import com.voicepad.app.data.withTranscription
import com.voicepad.app.glasses.GlassesController
import com.voicepad.app.glasses.GlassesScope
import com.voicepad.app.transcription.ChunkPlanner.Span
import com.voicepad.app.transcription.EnglishTranslator
import com.voicepad.app.transcription.SpeechDetector
import com.voicepad.app.speech.LocalVoice
import com.voicepad.speechoutput.SpeechOutput
import com.voicepad.models.DamagedModelException
import com.voicepad.recorder.AudioRecorder
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/**
 * Conversation mode: live two-way translation between two languages, shown
 * in big text, with each turn labelled by who said it.
 *
 * - Each finished utterance (found by the voice detector at its pause) is
 *   transcribed with the model notes use, assigned to one of the two
 *   languages, and translated into the other; the utterance still being
 *   spoken is previewed every [TICK_MS].
 * - **Several microphone channels** (a stereo wireless kit with one
 *   transmitter per person, a multi-channel USB interface, or the phone's
 *   own pair of mics) each get their own voice detector; each channel is one
 *   speaker, and speech leaking into the other mics is dropped where it is
 *   quieter ([ChannelAttribution]).
 * - **One channel**: voices are told apart by their sound ([SpeakerEmbedder]
 *   + [SpeakerClustering]), or, without the voice model, by language.
 *
 * Every listening session is also saved as a note (audio plus a speaker-
 * labelled transcript with translations), so nothing is lost.
 */
class ConversationController(
    private val context: Context,
    private val notes: RecordingController,
    val speech: SpeechOutput<LocalVoice>,
    val glasses: GlassesController,
) {
    data class Settings(
        val myLanguage: String = "en",
        val theirLanguage: String = "zh",
        /** Microphone channels to record; 1 tells voices apart by sound. */
        val channels: Int = 1,
        val layout: ConversationLayout = ConversationLayout.FACE_TO_FACE,
        /** Main text size in sp. */
        val textSize: Int = 34,
        /** With one channel, tell speakers apart by voice (downloads a small model). */
        val identifyVoices: Boolean = true,
        /** Open conversation mode when a foldable phone is unfolded. */
        val openOnUnfold: Boolean = false,
        /** Read each translation aloud once its turn is finished. */
        val autoSpeak: Boolean = false,
        /**
         * Seconds a turn that sounds unfinished is held open before it's
         * translated anyway, so a pause to think doesn't cut it in two; 0 turns holding off.
         */
        val thinkingPause: Int = 5,
        /** On a foldable, show their side on the cover screen when the phone offers it. */
        val coverScreen: Boolean = true,
        /** Quarter turns to rotate the cover screen's picture by, if the phone shows it sideways. */
        val coverRotation: Int = 0,
        /** Animate the stage even when the phone's own animations are off (e.g. by power saving). */
        val forceAnimations: Boolean = false,
        /** Show the conversation on Even Realities G1 glasses. */
        val glasses: Boolean = false,
        /** What the glasses show: the other person only, or both sides. */
        val glassesScope: GlassesScope = GlassesScope.THEM,
    ) {
        val pair: Pair<String, String> get() = myLanguage to theirLanguage
    }

    sealed interface Readiness {
        data object Off : Readiness
        /** [progress] 0..1 while downloading, null while loading. */
        data class Preparing(val progress: Double? = null) : Readiness
        data object Ready : Readiness
        data class Failed(val message: String) : Readiness
    }

    /** A turn held open: [endsAtMs] (uptime) is when it's translated unless speech resumes. */
    data class Hold(val turnId: Long, val endsAtMs: Long, val totalMs: Long)

    /** Where a half-open foldable bends, in window pixels from the top. */
    data class FoldLine(val top: Int, val bottom: Int)

    /** Whether their side can be shown on a foldable's cover screen. */
    enum class Cover(val label: String) {
        UNKNOWN("Not checked yet"),
        UNSUPPORTED("This phone doesn't offer its cover screen to apps"),
        UNAVAILABLE("Offered by this phone, but not available right now"),
        AVAILABLE("Available"),
        ACTIVE("Showing their side"),
    }

    data class UiState(
        val visible: Boolean = false,
        val listening: Boolean = false,
        val settings: Settings = Settings(),
        val turns: List<Turn> = emptyList(),
        /** Speech in progress: not final, may still change. */
        val live: Turn? = null,
        /** A voice is being heard right now. */
        val hearing: Boolean = false,
        /** A finished utterance is being transcribed. */
        val working: Boolean = false,
        val hold: Hold? = null,
        /** A foldable is open (flat or half open). */
        val unfolded: Boolean = false,
        /** Set while a foldable stands half open like a laptop. */
        val fold: FoldLine? = null,
        val cover: Cover = Cover.UNKNOWN,
        /** Channels actually being recorded. */
        val recordingChannels: Int = 1,
        /** The channels carry the same sound, so voices are told apart by sound instead. */
        val channelsIdentical: Boolean = false,
        val translation: Readiness = Readiness.Off,
        val voiceModel: Readiness = Readiness.Off,
        val message: String? = null,
        /**
         * Features that were running when the app last closed unexpectedly
         * (a native crash, most likely): each is held back until the user
         * says whether to turn it off. See [CrashGuard].
         */
        val crashedDuring: List<CrashGuard.Risky> = emptyList(),
    ) {
        val layout: ConversationLayout get() = settings.layout

        /** How speakers are being told apart right now. */
        val speakerSource: SpeakerSource
            get() = when {
                recordingChannels > 1 && !channelsIdentical -> SpeakerSource.CHANNEL
                settings.identifyVoices && voiceModel == Readiness.Ready -> SpeakerSource.VOICE
                else -> SpeakerSource.LANGUAGE
            }

        val stage: Stage get() = Stage.of(turns, live, working)
    }

    companion object {
        private const val TICK_MS = 500L
        /** How many times a turn's read-aloud is tried before it's given up on. */
        private const val MAX_SPEAK_ATTEMPTS = 3
        private const val SR = AudioRecorder.SAMPLE_RATE
        /** Context kept either side of detected speech. */
        private const val PAD = SR / 4
        /** Longest preview of speech in progress. */
        private const val MAX_LIVE = SR * 20
        /** Average dB between the loudest and next channel below which channels count as identical. */
        private const val IDENTICAL_DB = 1.5f

        /** Identifies a turn read out in one language, for the speaker icons. */
        fun speechId(turnId: Long, language: String) = "$turnId:$language"

        /**
         * Whether a read-aloud that didn't play should be tried again: a genuine failure does
         * (up to MAX_SPEAK_ATTEMPTS), but a line dropped by stop() or a replacing say() is
         * cancelled by the shared player and must not come back.
         */
        fun shouldRetrySpeech(cause: Throwable?): Boolean = cause != null && cause !is CancellationException

        /** Who said [turn], for labels and the saved transcript. */
        fun speakerLabel(turn: Turn): String = speakerLabel(turn.speaker, turn.language)

        fun speakerLabel(speaker: SpeakerRef?, language: String): String = when (speaker?.source) {
            null -> LanguageNames.native(language)
            SpeakerSource.CHANNEL -> "Mic ${speaker.index + 1}"
            SpeakerSource.VOICE -> "Speaker ${speaker.index + 1}"
            SpeakerSource.LANGUAGE -> LanguageNames.native(language)
        }
    }

    private val prefs = context.getSharedPreferences("conversation", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder = AudioRecorder(context)
    private val translator by lazy { EnglishTranslator(context) }
    private val store: NoteStore get() = notes.store

    private val _state = MutableStateFlow(
        UiState(
            settings = loadSettings(),
            crashedDuring = CrashGuard.crashedDuring,
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val settings get() = _state.value.settings

    /** Live level 0..1 of each recorded channel, polled by the UI. */
    val channelLevels: FloatArray get() = recorder.channelLevels

    // region Settings

    private fun loadSettings() = Settings(
        myLanguage = prefs.getString("myLanguage", null) ?: "en",
        theirLanguage = prefs.getString("theirLanguage", null) ?: "zh",
        channels = prefs.getInt("channels", 1),
        layout = prefs.getString("layout", null)?.let { runCatching { ConversationLayout.valueOf(it) }.getOrNull() }
            ?: ConversationLayout.FACE_TO_FACE,
        textSize = prefs.getInt("textSize", 34),
        identifyVoices = prefs.getBoolean("identifyVoices", true),
        openOnUnfold = prefs.getBoolean("openOnUnfold", false),
        autoSpeak = prefs.getBoolean("autoSpeak", false),
        thinkingPause = prefs.getInt("thinkingPause", 5),
        coverScreen = prefs.getBoolean("coverScreen", true),
        coverRotation = prefs.getInt("coverRotation", 0),
        forceAnimations = prefs.getBoolean("forceAnimations", false),
        glasses = prefs.getBoolean("glasses", false),
        glassesScope = prefs.getString("glassesScope", null)?.let { runCatching { GlassesScope.valueOf(it) }.getOrNull() }
            ?: GlassesScope.THEM,
    )

    private fun saveSettings(s: Settings) = prefs.edit {
        putString("myLanguage", s.myLanguage)
        putString("theirLanguage", s.theirLanguage)
        putInt("channels", s.channels)
        putString("layout", s.layout.name)
        putInt("textSize", s.textSize)
        putBoolean("identifyVoices", s.identifyVoices)
        putBoolean("openOnUnfold", s.openOnUnfold)
        putBoolean("autoSpeak", s.autoSpeak)
        putInt("thinkingPause", s.thinkingPause)
        putBoolean("coverScreen", s.coverScreen)
        putInt("coverRotation", s.coverRotation)
        putBoolean("forceAnimations", s.forceAnimations)
        putBoolean("glasses", s.glasses)
        putString("glassesScope", s.glassesScope.name)
    }

    private fun changeSettings(transform: (Settings) -> Settings): Settings {
        val updated = transform(settings)
        saveSettings(updated)
        _state.update { it.copy(settings = updated) }
        return updated
    }

    /** Sets the two languages; picking the other side's language swaps them. */
    fun setLanguages(mine: String, theirs: String) {
        val (a, b) = if (mine == theirs) settings.theirLanguage to settings.myLanguage else mine to theirs
        changeSettings { it.copy(myLanguage = a, theirLanguage = b) }
        if (_state.value.visible) {
            // A new pair may need the other pipeline (Whisper turbo -> SenseVoice).
            notes.enterConversation(a, b)
            prepareTranslation()
        }
    }

    fun swapLanguages() = setLanguages(settings.theirLanguage, settings.myLanguage)

    /** Records [channels] mic channels from now on (restarts listening if it's on). */
    fun setChannels(channels: Int) {
        if (channels == settings.channels) return
        changeSettings { it.copy(channels = channels) }
        if (_state.value.listening) {
            stopListening()
            startListening()
        }
    }

    /** Switches to the next layout (the control strip's layout button); returns it. */
    fun cycleLayout(): ConversationLayout {
        val next = _state.value.layout.next()
        setLayout(next)
        return next
    }

    fun setLayout(layout: ConversationLayout) { changeSettings { it.copy(layout = layout) } }

    fun setTextSize(size: Int) { changeSettings { it.copy(textSize = size.coerceIn(18, 96)) } }

    fun setIdentifyVoices(enabled: Boolean) {
        changeSettings { it.copy(identifyVoices = enabled) }
        if (enabled && _state.value.visible) ensureVoiceModel()
    }

    fun setOpenOnUnfold(enabled: Boolean) { changeSettings { it.copy(openOnUnfold = enabled) } }

    fun setAutoSpeak(enabled: Boolean) {
        // Only what's said from now on is read out, not the conversation so far.
        if (enabled) spokenTurns += _state.value.turns.map { it.id }
        changeSettings { it.copy(autoSpeak = enabled) }
        if (!enabled) speech.stop()
    }

    /** Says [turn] in [language] (its original or its translation); tapping again stops it. */
    fun speak(turn: Turn, language: String) {
        val text = turn.textIn(language) ?: return
        speech.say(speechId(turn.id, language), text, language)
    }
    fun setThinkingPause(seconds: Int) { changeSettings { it.copy(thinkingPause = seconds.coerceIn(0, 15)) } }

    fun setCoverScreen(enabled: Boolean) { changeSettings { it.copy(coverScreen = enabled) } }

    fun setCoverRotation(quarterTurns: Int) { changeSettings { it.copy(coverRotation = quarterTurns.mod(4)) } }

    fun setForceAnimations(enabled: Boolean) { changeSettings { it.copy(forceAnimations = enabled) } }

    /** Shows the conversation on the glasses from now on (and connects them), or stops doing so. */
    fun setGlasses(enabled: Boolean) {
        changeSettings { it.copy(glasses = enabled) }
        applyGlasses()
    }

    fun setGlassesScope(scope: GlassesScope) { changeSettings { it.copy(glassesScope = scope) } }

    /** Starts or stops the glasses' view of the conversation; on, it connects them if they aren't yet. */
    private fun applyGlasses() {
        if (settings.glasses && _state.value.visible) glasses.follow(_state) else glasses.stop()
    }

    /** Reported by the activity as the phone's cover screen comes and goes. */
    fun setCover(cover: Cover) = _state.update { it.copy(cover = cover) }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    private fun showMessage(message: String) = _state.update { it.copy(message = message) }

    /** Clears the screen (everything is already saved as notes). */
    fun clearTurns() {
        heldTurnId = null
        _state.update { it.copy(turns = emptyList(), live = null, hold = null) }
        notes.setConversationLive("", null)
        // A cleared history means no translation to carry to the next turn.
        lastTranslation = null
        lastTranslationLanguage = null
    }

    // endregion

    // region Opening, closing, folding

    private var openedByUnfold = false
    private var pausedInBackground = false
    /** Last fold state seen; null until the first reading after launch. */
    private var lastUnfolded: Boolean? = null

    fun open(byUnfold: Boolean = false) {
        if (_state.value.visible) return
        openedByUnfold = byUnfold
        // Speakers are numbered afresh for each conversation (pausing keeps them).
        voices.reset()
        lastVoiceFor.clear()
        // The pair decides which speech model the conversation runs on.
        notes.enterConversation(settings.pair.first, settings.pair.second)
        _state.update { it.copy(visible = true) }
        prepareTranslation()
        if (settings.identifyVoices) ensureVoiceModel()
        applyGlasses()
        startListening()
    }

    fun close() {
        if (!_state.value.visible) return
        openedByUnfold = false
        pausedInBackground = false
        stopListening()
        _state.update { it.copy(visible = false, live = null, message = null) }
        notes.setConversationLive("", null)
        // Closing ends the conversation: nothing left to carry.
        lastTranslation = null
        lastTranslationLanguage = null
        speech.stop()
        releaseHeld()
        // The glasses stay connected; the display just goes blank until the next conversation.
        glasses.leave()
        notes.leaveConversation()
    }

    /**
     * Called with the window's fold state whenever it changes. Unfolding opens
     * conversation mode (if that's switched on); folding again closes it if
     * unfolding opened it.
     */
    fun onFoldStateChanged(unfolded: Boolean, fold: FoldLine? = null) {
        val previous = lastUnfolded
        lastUnfolded = unfolded
        if (_state.value.unfolded != unfolded || _state.value.fold != fold) _state.update { it.copy(unfolded = unfolded, fold = fold) }
        if (previous == null || previous == unfolded) return
        if (unfolded && settings.openOnUnfold && !_state.value.visible) open(byUnfold = true)
        if (!unfolded && openedByUnfold && _state.value.visible) close()
    }

    /**
     * The app went to the background. With [ConversationService] running, the
     * microphone keeps working (and so do the glasses) until the user pauses;
     * without it Android stops giving us audio, so pause as before.
     */
    fun onAppStopped() {
        if (!_state.value.visible || !_state.value.listening) return
        // The service may have been refused after it was asked for (Android won't
        // always let a microphone service start), so ask it rather than assume.
        if (backgroundService && ConversationService.isForeground) return
        pausedInBackground = true
        stopListening()
    }

    fun onAppStarted() {
        if (!_state.value.visible) return
        if (pausedInBackground) {
            pausedInBackground = false
            startListening()
            return
        }
        // Listening says on but nothing is recording (the system took the
        // service, or the microphone failed while away): start it again.
        if (_state.value.listening && session == null && finishingJob?.isActive != true) {
            startBackgroundService()
            val previous = finishingJob
            scope.launch {
                previous?.join()
                if (_state.value.listening && session == null) begin()
            }
        }
    }

    // endregion

    // region Listening

    /** One microphone channel with its own voice detector. */
    private inner class Lane(val channel: Int) {
        val detector: SpeechDetector? = runCatching { SpeechDetector(context.assets) }.getOrNull()
        var detectedUpTo = 0
        /** Last position the detector heard no speech; the current utterance began after it. */
        var quietAt = 0
        /** End of the last finished utterance. */
        var finishedUpTo = 0
        val pending = ArrayDeque<Span>()
    }

    /** One listening session: one recording, one saved note. */
    private inner class Session(val number: Int, val noteId: String, val lanes: List<Lane>) {
        val startedAt = System.currentTimeMillis()
        var silenceReported = false
    }

    private var session: Session? = null
    private var sessionCount = 0
    private var loopJob: Job? = null
    /** Previous session still finishing (its audio lives in [recorder] until then). */
    private var finishingJob: Job? = null
    private var nextTurnId = 1L
    private val translationJobs = mutableMapOf<Long, Job>()
    private var liveTranslateJob: Job? = null
    /** The latest translation completed this session, carried to new turns in the same language until a new one arrives. */
    private var lastTranslation: String? = null
    private var lastTranslationLanguage: String? = null
    /** The turn held open for a thinking pause, if any. */
    private var heldTurnId: Long? = null
    private var separationTotal = 0f
    private var separationCount = 0
    /** Turns already read aloud (or that shouldn't be). */
    private val spokenTurns = mutableSetOf<Long>()
    /** Read-aloud tries per turn: a line that didn't come out is retried a few times. */
    private val speakAttempts = mutableMapOf<Long, Int>()
    /**
     * Stretches of the recording during which the phone was talking. Speech
     * found there is the phone's own voice coming back through the mic.
     */
    private val muted = mutableListOf<IntRange>()
    private var mutedFrom: Int? = null

    init {
        // Another app has the microphone (a call, another recorder) or the system muted it:
        // conversation mode's own status line is where a capture problem belongs, so the
        // reason goes there. Listening simply goes quiet otherwise, with no error at all.
        recorder.onMicBusyChanged = { busy, reason ->
            if (busy && reason != null && _state.value.listening) showMessage(reason)
        }
        scope.launch {
            speech.state.map { it.playing }.distinctUntilChanged().collect { playing ->
                if (session == null) return@collect
                val now = recorder.sampleCount
                if (playing) {
                    mutedFrom = now
                } else {
                    // The room keeps echoing for a moment after the voice stops.
                    muted += (mutedFrom ?: now)..(now + SR * 3 / 10)
                    mutedFrom = null
                }
            }
        }
    }

    private fun isEcho(span: Span): Boolean {
        val from = mutedFrom
        if (from != null && span.end > from) return true
        return muted.any { span.start < it.last && span.end > it.first }
    }

    fun toggleListening() = if (_state.value.listening) stopListening() else startListening()

    /**
     * Answer to "VoicePad closed while [risky] — turn it off?". Either way
     * the feature is no longer held back.
     */
    fun answerCrashPrompt(risky: CrashGuard.Risky, turnOff: Boolean) {
        CrashGuard.resolved(risky)
        _state.update { it.copy(crashedDuring = it.crashedDuring - risky) }
        if (turnOff) when (risky) {
            CrashGuard.Risky.MULTI_CHANNEL -> changeSettings { it.copy(channels = 1) }
            CrashGuard.Risky.VOICE_ID -> changeSettings { it.copy(identifyVoices = false) }
            CrashGuard.Risky.OUTER_SCREEN -> changeSettings { it.copy(coverScreen = false) }
            CrashGuard.Risky.LOCAL_VOICE -> speech.setUseLocalVoices(false)
            CrashGuard.Risky.LOCAL_LLM -> Unit // the LLM lives in RecordingController; MainActivity turns it off
            CrashGuard.Risky.NPU_ASR -> Unit // the final pass has its own switch; MainActivity turns it off
            CrashGuard.Risky.NPU_LLM -> Unit // the note model lives in RecordingController; MainActivity switches it to the CPU
            CrashGuard.Risky.HEAVY_ASR -> Unit // the speech model lives in RecordingController; MainActivity switches it
        }
        if (!_state.value.visible) return
        if (risky == CrashGuard.Risky.VOICE_ID && settings.identifyVoices) ensureVoiceModel()
        startListening()
    }

    private fun heldBack(risky: CrashGuard.Risky) = risky in _state.value.crashedDuring


    private var multiChannelMarked = false

    fun startListening() {
        if (_state.value.listening || !_state.value.visible) return
        // Don't risk the same crash again before the user has decided.
        if (heldBack(CrashGuard.Risky.MULTI_CHANNEL) && settings.channels > 1) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            showMessage("Microphone access is needed for conversation mode.")
            return
        }
        _state.update { it.copy(listening = true) }
        startBackgroundService()
        val previous = finishingJob
        scope.launch {
            // The recorder still holds the previous session's audio until it's done.
            previous?.join()
            if (_state.value.listening && session == null) begin()
        }
    }

    /** Whether [ConversationService] is keeping the microphone alive while the app is away. */
    private var backgroundService = false

    private fun startBackgroundService() {
        backgroundService = try {
            ConversationService.start(context)
            true
        } catch (e: Throwable) {
            // Android 12+ refuses to start a foreground service from the background;
            // listening then pauses when the app goes away, as it used to.
            false
        }
    }

    private fun stopBackgroundService() {
        backgroundService = false
        ConversationService.stop(context)
    }

    private fun begin() {
        val wanted = settings.channels
        val fileName = "${UUID.randomUUID()}.wav"
        val file = File(store.recordingsDir, fileName)
        val device = notes.beginConversationInput()
        // Mark the risky step before it runs, so a native crash while the
        // recorder opens several channels is caught too — not only one while
        // recording. It's cleared below once we're sure we're on one channel.
        if (wanted > 1 && !multiChannelMarked) {
            multiChannelMarked = true
            CrashGuard.enter(CrashGuard.Risky.MULTI_CHANNEL)
        }
        try {
            try {
                recorder.start(file, device, sourceFor(wanted), wanted)
            } catch (e: Throwable) {
                if (wanted == 1) throw e
                showMessage("${e.message ?: "This microphone can't record $wanted channels."} Recording 1 channel.")
                recorder.start(file, device, sourceFor(1), 1)
            }
        } catch (e: Throwable) {
            if (multiChannelMarked) {
                multiChannelMarked = false
                CrashGuard.exit(CrashGuard.Risky.MULTI_CHANNEL)
            }
            notes.endConversationInput()
            _state.update { it.copy(listening = false) }
            stopBackgroundService()
            showMessage(e.message ?: "Could not start the microphone.")
            return
        }
        val got = recorder.channelCount
        if (got == 1 && multiChannelMarked) {
            // The mic (or the 1-channel fallback) gave one channel after all.
            multiChannelMarked = false
            CrashGuard.exit(CrashGuard.Risky.MULTI_CHANNEL)
        }
        if (got < wanted && _state.value.message == null) {
            showMessage("The microphone gave $got channel${if (got == 1) "" else "s"} instead of $wanted.")
        }
        separationTotal = 0f
        separationCount = 0
        if (got == 1 && settings.identifyVoices) ensureVoiceModel()

        val note = Note(audioFileName = fileName, status = TranscriptionStatus.RECORDING)
        store.add(note)
        val s = Session(++sessionCount, note.id, List(got) { Lane(it) })
        session = s
        muted.clear()
        mutedFrom = if (speech.state.value.playing) 0 else null
        _state.update { it.copy(recordingChannels = got, channelsIdentical = false, live = null) }
        notes.setConversationLive("", null)
        loopJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                try {
                    step(s, final = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // While the model is being switched, calls fail; that's not worth a message.
                    if (notes.isEngineReady) showMessage("Transcription failed: ${e.message ?: e}")
                }
                if (isActive && session === s && shouldCut(s)) {
                    cut()
                    return@launch
                }
            }
        }
    }

    /** Close talk for one channel; several channels need a source that keeps them apart. */
    private fun sourceFor(channels: Int) =
        if (channels == 1) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.CAMCORDER

    fun stopListening() {
        if (!_state.value.listening) return
        _state.update { it.copy(listening = false, live = null, hearing = false, working = false) }
        // The widget keeps its content across a pause; close() and a new session clear it.
        stopBackgroundService()
        liveTranslateJob?.cancel()
        val s = session
        if (s == null) {
            releaseHeld()
            return
        }
        session = null
        recorder.stop()
        if (multiChannelMarked) {
            multiChannelMarked = false
            CrashGuard.exit(CrashGuard.Risky.MULTI_CHANNEL) // stopped cleanly
        }
        notes.endConversationInput()
        val job = loopJob
        loopJob = null
        finishingJob = scope.launch {
            job?.cancelAndJoin()
            try {
                if (notes.isEngineReady) step(s, final = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                showMessage("Transcription failed: ${e.message ?: e}")
            }
            releaseHeld()
            // Give translations of the last turns a moment to land in the note.
            withTimeoutOrNull(15_000) { translationJobs.values.toList().joinAll() }
            // ... and read the last ones aloud too, if that's on: stopping the
            // conversation shouldn't swallow the final lines.
            if (settings.autoSpeak) speakSettled(s, recorder.sampleCount, ignoreGap = true)
            save(s)
            s.lanes.forEach { it.detector?.release() }
        }
    }

    /**
     * Whether this session has run long enough that its note should end here
     * (see [SessionCut]): a long pause, or audio filling memory.
     */
    private fun shouldCut(s: Session): Boolean {
        if (s !== session) return false
        val now = recorder.sampleCount
        val busy = s.lanes.any { it.pending.isNotEmpty() || it.detector?.inSpeech == true }
        return SessionCut.shouldCut(
            quietSeconds = (now - s.lanes.minOf { it.quietAt }).toDouble() / SR,
            sessionSeconds = (System.currentTimeMillis() - s.startedAt) / 1000.0,
            bufferedSeconds = recorder.bufferedSamples.toDouble() / SR,
            busy = busy,
            // A room that never spoke is not a long break in a conversation.
            hasSpeech = s.lanes.any { it.finishedUpTo > 0 },
        )
    }

    /**
     * Ends this note and begins another. Recording without end in one note is
     * what runs a phone out of memory (the audio still waiting for the
     * recogniser is held there), and a long pause is where a cut costs nothing:
     * the note is closed, its audio and text are saved, and listening carries on.
     */
    private fun cut() {
        showMessage("Long pause — new note.")
        stopListening()
        startListening()
    }

    /**
     * Finds newly finished utterances on every channel and turns them into
     * turns, oldest first; then previews speech still in progress.
     */
    private suspend fun step(s: Session, final: Boolean) {
        recorder.captureError?.let { error ->
            if (_state.value.message != error) showMessage(error)
        }
        val now = recorder.sampleCount
        // Some phones accept a stereo recording and then deliver nothing.
        if (!final && now == 0 && !s.silenceReported && System.currentTimeMillis() - s.startedAt > 3000) {
            s.silenceReported = true
            showMessage(
                if (_state.value.recordingChannels > 1) "No sound is coming from the microphone in ${_state.value.recordingChannels} channels — switch to 1 channel in settings."
                else "No sound is coming from the microphone."
            )
        }
        for (lane in s.lanes) feed(lane, now, final)
        val hearing = !final && s.lanes.any { it.detector?.inSpeech == true }
        if (_state.value.hearing != hearing) _state.update { it.copy(hearing = hearing) }
        if (!notes.isEngineReady) { // audio waits in memory (and on disk) until the model is ready
            releaseHeldIfDue(s, now, hearing)
            return
        }
        try {
            while (true) {
                val lane = s.lanes.filter { it.pending.isNotEmpty() }.minByOrNull { it.pending.first().start } ?: break
                val span = lane.pending.removeFirst()
                lane.finishedUpTo = maxOf(lane.finishedUpTo, span.end)
                if (!final) _state.update { it.copy(working = true) }
                finishUtterance(s, lane.channel, span, final)
            }
        } finally {
            if (_state.value.working) _state.update { it.copy(working = false) }
        }
        if (final) releaseHeld() else releaseHeldIfDue(s, recorder.sampleCount, hearing)
        if (!final && session === s) {
            if (!speech.state.value.playing) updateLive(s, now)
            if (settings.autoSpeak) speakSettled(s, now)
        }
        // Audio still needed: utterances waiting for the model, and speech in progress.
        // (A channel nobody speaks on needs nothing, so it doesn't hold memory.)
        val keep = s.lanes.minOf { lane ->
            lane.pending.firstOrNull()?.start
                // Speech in progress, but never more than the live preview reads: a noisy mic
                // can keep its detector "in speech" for good, which would hold all audio in memory.
                ?: if (lane.detector?.inSpeech == true) maxOf(lane.quietAt - SR, now - MAX_LIVE - SR) else lane.detectedUpTo
        }
        recorder.discardBefore(keep - PAD - SR)
    }

    private fun feed(lane: Lane, now: Int, final: Boolean) {
        val vad = lane.detector
        if (vad == null) {
            // No detector: fixed four-second pieces of the first channel.
            if (lane.channel == 0 && now > lane.detectedUpTo && (final || now - lane.detectedUpTo >= 4 * SR)) {
                lane.pending += Span(lane.detectedUpTo, now)
                lane.detectedUpTo = now
            }
            return
        }
        if (now > lane.detectedUpTo) {
            // The detector counts from the first sample it was given: the recording's start.
            lane.pending += vad.feed(recorder.channelSamples(lane.channel, lane.detectedUpTo, now))
            lane.detectedUpTo = now
            if (!vad.inSpeech) lane.quietAt = now
        }
        if (final) lane.pending += vad.flush().map { Span(it.start, minOf(it.end, now)) }
    }

    private val multiChannel get() = _state.value.recordingChannels > 1

    /** Levels per channel over [span], frame by frame. */
    private fun levels(span: Span) = (0 until _state.value.recordingChannels).map {
        ChannelAttribution.frameLevels(recorder.channelSamples(it, span.start, span.end))
    }

    /** Translates the held turn once its pause has outlasted the thinking window with nobody speaking. */
    private fun releaseHeldIfDue(s: Session, now: Int, hearing: Boolean) {
        val id = heldTurnId ?: return
        val turn = _state.value.turns.firstOrNull { it.id == id }
        if (turn == null || turn.session != s.number) return releaseHeld()
        if (hearing || s.lanes.any { it.pending.isNotEmpty() }) return
        if (now - turn.end >= settings.thinkingPause * SR) releaseHeld()
    }

    /** Stops holding the held turn open and translates it. */
    private fun releaseHeld() {
        val id = heldTurnId ?: return
        heldTurnId = null
        _state.update { st -> st.copy(hold = null, turns = st.turns.map { if (it.id == id) it.copy(held = false) else it }) }
        translate(id)
    }

    private suspend fun finishUtterance(s: Session, channel: Int, span: Span, final: Boolean) {
        if (isEcho(span)) return
        if (multiChannel) {
            val levels = levels(span)
            ChannelAttribution.separationDb(levels)?.let(::trackSeparation)
            // The same speech, heard louder on another mic: that one keeps it.
            if (!ChannelAttribution.owns(levels, channel)) return
        }
        val audio = recorder.channelSamples(channel, maxOf(0, span.start - PAD), span.end + PAD)
        val transcript = notes.transcribeForConversation(audio)
        val text = transcript.text.trim()
        if (text.isEmpty()) return

        val pair = settings.pair
        val previous = _state.value.turns.lastOrNull { it.session == s.number }
        val byChannel = multiChannel && !_state.value.channelsIdentical
        val channelSpeaker = SpeakerRef(SpeakerSource.CHANNEL, channel).takeIf { byChannel }
        // A channel's speaker usually keeps to one language; otherwise people take turns.
        val fallback = channelSpeaker?.let { ref -> _state.value.turns.lastOrNull { it.speaker == ref }?.language }
            ?: previous?.let { ConversationLanguages.target(pair, it.language) }
        var language = ConversationLanguages.spoken(pair, transcript.language, translator.languageCandidates(text), text, fallback)
        val speaker = channelSpeaker ?: voiceSpeaker(audio, language, pair)

        // The letters say for certain this is the other language, so the clip before may have
        // been cut on the wrong side of the switch: its last words were the start of this
        // phrase, heard as the old language. Join the two, cut at the quietest moment near
        // where the switch should be, and keep each half in its own language.
        var turnText = text
        var turnStart = span.start
        var wasSplit = false
        val certain = ConversationLanguages.scriptCandidates(text).filter { it == pair.first || it == pair.second } == listOf(language)
        if (previous != null && certain && previous === _state.value.turns.lastOrNull() &&
            previous.language != language && previous.id !in spokenTurns && !previous.held &&
            span.start - previous.end in 0..(SR * 5 / 2) && previous.text.length <= 40
        ) {
            val unionStart = maxOf(0, previous.start - PAD)
            val unionAudio = recorder.channelSamples(channel, unionStart, span.end + PAD)
            val recut = SwitchRecut(pair) { half ->
                runCatching { notes.transcribeForConversation(half) }.getOrNull()?.let { t ->
                    SwitchRecut.Hearing(t.text, t.language?.let { ConversationLanguages.spoken(pair, it, emptyList(), t.text) })
                }
            }
            val split = recut.split(
                unionAudio,
                join = previous.end - unionStart,
                previousLanguage = previous.language,
                newLanguage = language,
                syllables = LanguageCut.syllables(text),
                newDurationSeconds = (span.end - span.start) / SR.toFloat(),
            )
            if (split != null) {
                val left = previous.copy(
                    language = split.leftLanguage,
                    target = ConversationLanguages.target(pair, split.leftLanguage),
                    text = split.leftText,
                    end = unionStart + split.cut,
                    romanization = translator.romanize(split.leftLanguage, split.leftText),
                    translation = null,
                    translationFailed = false,
                    pending = true,
                    held = false,
                )
                _state.update { st -> st.copy(turns = st.turns.map { if (it.id == left.id) left else it }, live = null) }
                notes.setConversationLive("", null)
                translate(left.id)
                language = split.rightLanguage
                turnText = split.rightText
                turnStart = unionStart + split.cut
                wasSplit = true
            }
        }

        val window = settings.thinkingPause
        // A turn held open for a thinking pause can be picked up again for as long as it's held.
        val maxGap = if (previous?.held == true) maxOf(window.toDouble(), Turns.MAX_GAP_SECONDS) else Turns.MAX_GAP_SECONDS
        val joinedTurn = if (
            !wasSplit &&
            Turns.continues(previous, s.number, speaker, language, turnStart, SR, maxGap) && previous === _state.value.turns.lastOrNull() &&
            previous?.id !in spokenTurns // already read aloud: what follows is read as its own turn
        ) {
            val joined = Turns.join(previous!!.text, turnText)
            previous.copy(text = joined, end = span.end, romanization = translator.romanize(language, joined), pending = true)
        } else {
            Turn(
                id = nextTurnId++, session = s.number, speaker = speaker, language = language, text = turnText,
                target = ConversationLanguages.target(pair, language),
                // Until the real translation lands, the preview's is better than nothing.
                translation = _state.value.live?.takeIf { it.language == language }?.translation,
                pending = true,
                romanization = translator.romanize(language, turnText), start = turnStart, end = span.end,
            )
        }
        // Sounds unfinished: hold it open rather than translate a fragment.
        val hold = !final && window > 0 && Turns.looksUnfinished(joinedTurn.text) && joinedTurn.text.length < Turns.MAX_TURN_CHARS
        val turn = joinedTurn.copy(held = hold)
        if (heldTurnId != null && heldTurnId != turn.id) releaseHeld()
        heldTurnId = turn.id.takeIf { hold }
        val totalMs = window * 1000L
        val leftMs = (totalMs - (recorder.sampleCount - span.end) * 1000L / SR).coerceIn(0, totalMs)
        _state.update { st ->
            val turns = if (st.turns.lastOrNull()?.id == turn.id) st.turns.dropLast(1) + turn else st.turns + turn
            st.copy(turns = turns, live = null, hold = if (hold) Hold(turn.id, SystemClock.uptimeMillis() + leftMs, totalMs) else null)
        }
        // The widget keeps the finished turn; its translation lands via translate() below.
        notes.setConversationLive(turn.text, turn.translation)
        liveTranslateJob?.cancel()
        if (hold) translationJobs.remove(turn.id)?.cancel() else translate(turn.id)
        // Keep the transcript on disk in case the app dies.
        store.update(s.noteId) { it.copy(partialText = transcriptOf(s.number)) }
    }

    /** Most recent voice per language, for utterances too short to fingerprint. */
    private val lastVoiceFor = mutableMapOf<String, SpeakerRef>()
    private val voices = SpeakerClustering()
    private var embedder: SpeakerEmbedder? = null
    private var embedderJob: Job? = null
    private val embedMutex = Mutex()

    /** Who spoke [audio] when there's one channel (or the channels are identical). */
    private suspend fun voiceSpeaker(audio: FloatArray, language: String, pair: Pair<String, String>): SpeakerRef {
        val byLanguage = SpeakerRef(SpeakerSource.LANGUAGE, if (language == pair.first) 0 else 1)
        val model = embedder
        if (!settings.identifyVoices || model == null) return byLanguage
        val embedding = runCatching {
            embedMutex.withLock {
                // Released while waiting for the lock: its file was damaged.
                if (embedder !== model) return@withLock null
                withContext(Dispatchers.Default) { CrashGuard.during(CrashGuard.Risky.VOICE_ID) { model.embed(audio) } }
            }
        }.getOrNull()
        if (embedding == null) return lastVoiceFor[language] ?: byLanguage
        return SpeakerRef(SpeakerSource.VOICE, voices.assign(embedding, language)).also { lastVoiceFor[language] = it }
    }

    /**
     * Reads out translations of turns that are finished: translated, and no
     * longer able to continue (the speaker has been quiet long enough).
     * [ignoreGap] skips the quiet wait — used once the session has ended,
     * when no more words can come.
     */
    private fun speakSettled(s: Session, now: Int, ignoreGap: Boolean = false) {
        for (turn in _state.value.turns) {
            if (turn.session != s.number || turn.id in spokenTurns) continue
            val translation = turn.translation ?: continue
            // Held open for a thinking pause, or its translation is being redone: not finished yet.
            if (turn.held || turn.pending) continue
            if (turn.id in translationJobs || (!ignoreGap && now - turn.end < Turns.MAX_GAP_SECONDS * SR)) continue
            spokenTurns += turn.id
            val done = speech.enqueue(speechId(turn.id, turn.target), translation, turn.target)
            // A line that couldn't be spoken unmarks its turn so a later tick tries
            // again — a voice that was still downloading, a synthesis that hiccuped.
            // A phone that can never speak it is asked only a few times, not every tick.
            val attempt = (speakAttempts[turn.id] ?: 0) + 1
            speakAttempts[turn.id] = attempt
            if (attempt <= MAX_SPEAK_ATTEMPTS) {
                scope.launch { done.invokeOnCompletion { cause -> if (shouldRetrySpeech(cause)) spokenTurns -= turn.id } }
            }
        }
    }

    private fun trackSeparation(db: Float) {
        separationTotal += db
        separationCount++
        if (separationCount >= 3) {
            val identical = separationTotal / separationCount < IDENTICAL_DB
            if (identical != _state.value.channelsIdentical) {
                _state.update { it.copy(channelsIdentical = identical) }
                if (identical && settings.identifyVoices) ensureVoiceModel()
            }
        }
    }

    /** Previews what's being said right now on the channel that is speaking (the loudest, if several). */
    private suspend fun updateLive(s: Session, now: Int) {
        val levels = recorder.channelLevels
        val lane = s.lanes.filter { it.detector?.inSpeech == true }.maxByOrNull { levels.getOrElse(it.channel) { 0f } }
        if (lane == null) {
            if (_state.value.live != null) {
                // The conversation screen's preview goes away, but the widget keeps
                // the last turn through a pause between sentences.
                _state.update { it.copy(live = null) }
            }
            return
        }
        // The detector confirms speech ~0.25 s after it starts; back up a second.
        val from = maxOf(lane.quietAt - SR, lane.finishedUpTo, now - MAX_LIVE, 0)
        if (now - from < SR / 2) return
        val result = notes.transcribeForConversation(recorder.channelSamples(lane.channel, from, now))
        val text = result.text.trim()
        if (session !== s || !_state.value.listening) return
        if (text.isEmpty()) return
        val pair = settings.pair
        val speaker = SpeakerRef(SpeakerSource.CHANNEL, lane.channel).takeIf { multiChannel && !_state.value.channelsIdentical }
        val language = ConversationLanguages.spoken(
            pair, result.language, translator.languageCandidates(text), text,
            fallback = speaker?.let { ref -> _state.value.turns.lastOrNull { it.speaker == ref }?.language },
        )
        val old = _state.value.live
        val live = Turn(
            id = -1, session = s.number, speaker = speaker, language = language, text = text,
            target = ConversationLanguages.target(pair, language),
            // Keep showing the previous translation until the new one arrives —
            // the last turn's, else the latest completed one for this language.
            translation = old?.translation?.takeIf { old.language == language }
                ?: lastTranslation?.takeIf { lastTranslationLanguage == language },
            romanization = translator.romanize(language, text), start = from, end = now,
        )
        _state.update { it.copy(live = live) }
        notes.setConversationLive(live.text, live.translation)
        if (old?.text != text) {
            liveTranslateJob?.cancel()
            liveTranslateJob = scope.launch {
                delay(200) // let quick changes settle
                val translated = runCatching { translator.translate(text, live.language, live.target) }.getOrNull() ?: return@launch
                // Record the carryover before the text-change guard: even if newer
                // speech arrived, this translation is still the best for that language.
                lastTranslation = translated
                lastTranslationLanguage = live.language
                _state.update { st ->
                    val current = st.live
                    if (current?.text == text) st.copy(live = current.copy(translation = translated)) else st
                }
                if (_state.value.live?.text == text) notes.setConversationLive(text, translated)
            }
        }
    }

    /** Translates turn [id] (again, if its text grew) into the other language. */
    private fun translate(id: Long) {
        translationJobs.remove(id)?.cancel()
        val turn = _state.value.turns.firstOrNull { it.id == id } ?: return
        val source = turn.text
        val job = scope.launch {
            val outcome = try {
                Result.success(translator.translate(source, turn.language, turn.target))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
            _state.update { st ->
                st.copy(turns = st.turns.map { t ->
                    if (t.id != id || t.text != source) t
                    else outcome.fold(
                        onSuccess = { tr ->
                            t.copy(translation = tr, translationFailed = false, pending = false, translationRomanization = translator.romanize(t.target, tr))
                        },
                        onFailure = { t.copy(translationFailed = true, pending = false) },
                    )
                })
            }
            val tr = outcome.getOrNull()
            if (tr != null) {
                // Record the carryover so the next turn in this language starts with it.
                lastTranslation = tr
                lastTranslationLanguage = turn.language
                // Push to the widget only if this turn is still the latest and nothing is live,
                // so a stale translation doesn't overwrite newer content.
                if (_state.value.live == null && _state.value.turns.lastOrNull()?.id == id) {
                    notes.setConversationLive(source, tr)
                }
            }
            outcome.exceptionOrNull()?.let { showMessage("Translation failed: ${it.message ?: it}") }
        }
        translationJobs[id] = job
        job.invokeOnCompletion { if (translationJobs[id] === job) translationJobs.remove(id) }
    }

    private fun transcriptOf(sessionNumber: Int) =
        Turns.transcript(_state.value.turns.filter { it.session == sessionNumber }, ::speakerLabel)

    /** Saves the session as a note: the speaker-labelled transcript with translations, plus its audio. */
    private fun save(s: Session) {
        val turns = _state.value.turns.filter { it.session == s.number }
        val duration = recorder.sampleCount.toDouble() / SR
        recorder.writeError?.let { showMessage("Part of this recording couldn't be saved: $it") }
        if (turns.isEmpty()) {
            if (!notes.isEngineReady && duration >= NoteStore.MIN_SECONDS) {
                // The model never got ready: keep the audio, it's transcribed like any note.
                store.update(s.noteId) { it.copy(status = TranscriptionStatus.PENDING, durationSeconds = duration) }
            } else {
                store.delete(s.noteId)
            }
            return
        }
        val language = turns.groupingBy { it.language }.eachCount().maxByOrNull { it.value }?.key
        store.update(s.noteId) { note ->
            val done = note.withTranscription(
                transcriptOf(s.number), RevisionSource.TRANSCRIPTION,
                "Conversation · " + notes.state.value.activeEngine.shortName, language,
            ).copy(status = TranscriptionStatus.DONE, durationSeconds = duration, partialText = null, lastError = null)
            // The translations are already in the transcript.
            val revision = done.revisions.lastOrNull()
            if (revision != null) done.copy(translation = NoteTranslation(revision.id, TranslationStatus.NOT_NEEDED)) else done
        }
    }

    // endregion

    // region Models

    /** Downloads the two languages' translation packs in the background. */
    private var prepareJob: Job? = null

    private fun prepareTranslation() {
        prepareJob?.cancel()
        val (a, b) = settings.pair
        prepareJob = scope.launch {
            _state.update { it.copy(translation = Readiness.Preparing()) }
            try {
                translator.prepare(a, b)
                _state.update { it.copy(translation = Readiness.Ready) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(translation = Readiness.Failed(e.message ?: "Couldn't get the translation packs.")) }
            }
        }
    }

    fun retryModels() {
        prepareTranslation()
        if (settings.identifyVoices) ensureVoiceModel()
    }

    private fun ensureVoiceModel() {
        if (embedder != null || embedderJob?.isActive == true) return
        if (heldBack(CrashGuard.Risky.VOICE_ID)) return
        embedderJob = scope.launch {
            val downloading = !SpeakerEmbedder.isInstalled(context)
            _state.update { it.copy(voiceModel = Readiness.Preparing(if (downloading) 0.0 else null)) }
            try {
                var lastPercent = -1
                embedder = SpeakerEmbedder.load(context, ::voiceModelDamaged) { p ->
                    val percent = (p * 100).toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        scope.launch { _state.update { it.copy(voiceModel = Readiness.Preparing(p)) } }
                    }
                }
                _state.update { it.copy(voiceModel = Readiness.Ready) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: DamagedModelException) {
                voiceModelDamaged()
            } catch (e: Throwable) {
                _state.update { it.copy(voiceModel = Readiness.Failed(e.message ?: "Couldn't load the voice model.")) }
            }
        }
    }

    private var voiceModelWasDamaged = false

    /** Its file is damaged and already deleted: stop using it and download it again, once. */
    private fun voiceModelDamaged() {
        scope.launch {
            embedderJob?.join()
            val old = embedder
            embedder = null
            if (old != null) launch { embedMutex.withLock { old.release() } }
            if (voiceModelWasDamaged) {
                voiceModelWasDamaged = false
                _state.update { it.copy(voiceModel = Readiness.Failed("The voice model's file was damaged again. Try again later.")) }
            } else {
                voiceModelWasDamaged = true
                showMessage("The voice model's file was damaged. Downloading it again.")
                if (settings.identifyVoices) ensureVoiceModel()
            }
        }
    }

    // endregion
}
