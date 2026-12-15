package com.voicepad.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voicepad.app.ui.isDark
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.voicepad.app.conversation.ConversationController
import com.voicepad.app.ui.ConversationScreen
import com.voicepad.app.ui.CrashReportDialog
import com.voicepad.app.ui.CrashGuardDialog
import com.voicepad.app.ui.CellularDownloadDialog
import com.voicepad.app.transcription.CapabilityDetector
import com.voicepad.app.ui.DemoCaption
import com.voicepad.app.ui.VoicePadScreen
import com.voicepad.app.ui.VoicePadTheme
import kotlinx.coroutines.launch
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import com.voicepad.app.transmit.SinkStatus
import com.voicepad.app.ui.LocalTypeOnKeyboard
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.voicepad.app.ui.TabletopHinge
import com.voicepad.app.ui.TabletopScreen
import android.content.pm.ActivityInfo
import android.content.res.Configuration

class MainActivity : ComponentActivity() {
    private val app get() = application as VoicePadApplication
    private val controller get() = app.controller
    private val conversation get() = app.conversation
    private var askedForPermission = false

    /** Set while half-folded with a horizontal hinge (tabletop / flex mode). */
    private var tabletopHinge by mutableStateOf<TabletopHinge?>(null)

    /**
     * A text tap on the floating bubble asked to land in the live editor (see
     * [TypingBubble.openApp]). Consumed once by the content, then cleared, so a
     * resume or rotation can't reopen the editor.
     */
    private var openLiveEditPending by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // If the mic was denied, this surfaces an explanation in the UI.
        controller.appBecameActive()
        conversation.onAppStarted()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Debug builds only: `am start --es voicepad.demoCaption "…"` shows the caption
        // view with that text, so screenshots need no speech. See [DemoCaption].
        if (BuildConfig.DEBUG) {
            intent.getStringExtra("voicepad.demoCaption")?.takeIf { it.isNotBlank() }?.let {
                DemoCaption.text = it
                controller.setCaptionView(true)
            }
        }
        // A text tap on the floating bubble asks to land in the live editor.
        // Only on a fresh launch: a rotation recreates with the same intent and
        // must not reopen it. The extra is stripped either way, and a warm start
        // arrives through onNewIntent instead.
        if (savedInstanceState == null &&
            intent?.getBooleanExtra(TypingBubble.EXTRA_OPEN_LIVE_EDIT, false) == true
        ) {
            openLiveEditPending = true
        }
        intent?.removeExtra(TypingBubble.EXTRA_OPEN_LIVE_EDIT)
        enableEdgeToEdge()
        setContent {
            val state by controller.state.collectAsStateWithLifecycle()
            // The bubble asked for the live editor: open it once the controller
            // is composed and its recording state is current. beginLiveEdit
            // returns false when nothing is recording — then the app just opens
            // as usual. The flag is cleared first so this runs exactly once.
            LaunchedEffect(openLiveEditPending) {
                if (openLiveEditPending) {
                    openLiveEditPending = false
                    controller.beginLiveEdit()
                }
            }
            val dark = state.themeMode.isDark()
            // OLED captions are black whatever the theme, so their bars need light icons too.
            val blackField = dark || (state.captionView && state.captionOled &&
                (state.isRecording || state.recordingNoteId != null))
            // Status/navigation bar icons follow the app's theme, not the phone's.
            LaunchedEffect(blackField) {
                enableEdgeToEdge(
                    statusBarStyle = if (blackField) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                    navigationBarStyle = if (blackField) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                )
            }
            // The walkthrough was skipped or finished without the mic: ask now, or recording can't start.
            LaunchedEffect(state.showSetup) {
                if (!state.showSetup && !askedForPermission && !hasPermission(Manifest.permission.RECORD_AUDIO)) askPermissions()
            }
            VoicePadTheme(state.themeMode) {
                val conversationState by conversation.state.collectAsStateWithLifecycle()
                val crashedDuring = conversationState.crashedDuring.firstOrNull()
                if (crashedDuring != null) {
                    // The LLM steps down to a smaller model before it's turned off.
                    val smallerLlm = CapabilityDetector.smallerLlm(state.llmChoice)
                    val offer = if (crashedDuring == CrashGuard.Risky.LOCAL_LLM && smallerLlm != null) {
                        "Use ${smallerLlm.shortName} instead"
                    } else if (crashedDuring == CrashGuard.Risky.HEAVY_ASR) {
                        controller.lighterSpeechOffer()
                    } else {
                        null
                    }
                    CrashGuardDialog(crashedDuring, offer = offer, onAnswer = { off ->
                        if (off) when (crashedDuring) {
                            CrashGuard.Risky.LOCAL_LLM -> controller.downgradeLlm()
                            CrashGuard.Risky.HEAVY_ASR -> controller.downgradeSpeechModel()
                            CrashGuard.Risky.NPU_ASR -> controller.finalPass.setUseNpu(false)
                            CrashGuard.Risky.NPU_LLM -> controller.setLlmNpu(false)
                            else -> Unit
                        }
                        conversation.answerCrashPrompt(crashedDuring, off)
                        // The held-back model loads now: the lighter one, or the same one if kept.
                        if (crashedDuring == CrashGuard.Risky.HEAVY_ASR) controller.loadEngine()
                        if (crashedDuring == CrashGuard.Risky.NPU_ASR) controller.finalPass.prepare()
                        if (crashedDuring == CrashGuard.Risky.NPU_LLM) controller.loadLlm()
                    })
                } else {
                    CrashReportDialog()
                }
                val pendingDownload by controller.downloads.request.collectAsStateWithLifecycle()
                pendingDownload?.let { CellularDownloadDialog(it, controller.downloads::answer) }
                val connected = state.transmitStatus == SinkStatus.CONNECTED
                val typeOnKeyboard: ((String) -> Unit)? =
                    remember(connected) { if (connected) controller::typeText else null }
                CompositionLocalProvider(LocalTypeOnKeyboard provides typeOnKeyboard) {
                    val hinge = tabletopHinge
                    when {
                        conversationState.visible -> ConversationScreen(conversation, controller, app.glasses)
                        hinge != null && state.tabletopLayout -> TabletopScreen(controller, hinge)
                        else -> VoicePadScreen(controller, conversation)
                    }
                }
            }
        }
        // A foldable reports a hinge (a folding feature) only while unfolded.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WindowInfoTracker.getOrCreate(this@MainActivity).windowLayoutInfo(this@MainActivity).collect { info ->
                    val hinge = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                    // Standing half open with the hinge across the screen: like a laptop / tabletop posture.
                    val tabletop = hinge?.takeIf {
                        it.state == FoldingFeature.State.HALF_OPENED && it.orientation == FoldingFeature.Orientation.HORIZONTAL
                    }
                    conversation.onFoldStateChanged(
                        unfolded = hinge != null,
                        fold = tabletop?.let { ConversationController.FoldLine(it.bounds.top, it.bounds.bottom) },
                    )
                    // Separately: half-open with the hinge across the screen is tabletop posture.
                    tabletopHinge = tabletop?.let { TabletopHinge(top = it.bounds.top, bottom = it.bounds.bottom) }
                    rotateForLaptop(hinge)
                }
            }
        }
        cover = CoverScreen(this, conversation, controller).also { it.start() }
    }

    private var cover: CoverScreen? = null

    /**
     * Half-folded with the hinge running up the screen (book posture) means
     * the screen is sideways for laptop use: rotate so the hinge runs across
     * it. The SENSOR_ variants let gravity pick which way up, and override a
     * rotation lock. Unfolding or closing hands orientation back to the
     * system. Only while the laptop layout is on in Settings.
     */
    private fun rotateForLaptop(hinge: FoldingFeature?) {
        val halfOpen = hinge?.state == FoldingFeature.State.HALF_OPENED
        val ours = requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        when {
            halfOpen && hinge?.orientation == FoldingFeature.Orientation.VERTICAL &&
                controller.state.value.tabletopLayout && !conversation.state.value.visible -> {
                val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                requestedOrientation = if (portrait) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                }
            }
            // Keep our rotation while still half-open (the hinge is now horizontal).
            halfOpen && ours -> {}
            ours -> requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    override fun onDestroy() {
        cover?.stop()
        cover = null
        super.onDestroy()
    }


    override fun onStart() {
        super.onStart()
        conversation.onAppStarted()
    }

    /**
     * The activity is singleTask, so a bubble text tap while it's alive lands
     * here rather than in onCreate. Take the live-editor request from the new
     * intent and strip it so it can't fire twice.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(TypingBubble.EXTRA_OPEN_LIVE_EDIT, false)) {
            openLiveEditPending = true
        }
        intent.removeExtra(TypingBubble.EXTRA_OPEN_LIVE_EDIT)
    }

    override fun onStop() {
        super.onStop()
        // Folding or unfolding recreates the activity; that's not leaving the app.
        if (!isChangingConfigurations) {
            // Nothing stays hot behind another app: the note model goes with the pinned page.
            controller.setAppInFront(false)
            conversation.onAppStopped()
        }
    }

    override fun onResume() {
        super.onResume()
        // Back in front: a page that was open is open again, and the models follow it.
        controller.setAppInFront(true)
        // Start recording the moment the app is opened.
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            controller.appBecameActive()
        } else if (!askedForPermission && !controller.state.value.showSetup) {
            // (On first run the walkthrough asks, with the reason on screen.)
            // Ask once per launch; the permission dialog itself pauses and
            // resumes the activity.
            askPermissions()
        }
    }

    private fun askPermissions() {
        askedForPermission = true
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(wanted.toTypedArray())
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
