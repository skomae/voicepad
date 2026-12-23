package com.voicepad.app.glasses

import android.content.Context
import com.voicepad.app.conversation.ConversationController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How long the last caption words stay on the glasses after the text goes blank. */
private const val CAPTION_LINGER_MS = 5_000L

/** How long the display may sit on one page before it offers to turn itself off. */
private const val POWER_SAVE_IDLE_MS = 60_000L

/** How long the power-save notice stays up before the display blanks. */
private const val POWER_SAVE_NOTICE_MS = 4_000L

/**
 * Keeps a pair of Even Realities G1 glasses showing the conversation.
 *
 * Conversation mode does the listening, transcribing and translating; this
 * turns its stage into pages of five 40-column lines ([GlassesScreen]) and
 * writes each page once, only when it changes. The newest words win: a page
 * still on its way is dropped rather than queued behind a newer one.
 *
 * The glasses outlive conversation mode: leaving it blanks the display but
 * keeps the link (and its heartbeat) up, and a minute with nothing new to show
 * ends with a power-save notice and then a blank display. Only [stop] — the
 * glasses setting turned off — clears the display and disconnects.
 */
class GlassesController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val link: GlassesLink = BasisGlassesLink(context, scope)

    val status: StateFlow<GlassesStatus> = link.status

    /** The display brightness level the glasses are believed to be at; null while unknown or not connected. */
    val brightness: StateFlow<Int?> = link.brightness

    /** Collecting the conversation and writing pages; null while the glasses are off. */
    private var session: Job? = null
    /** Clearing the display and letting the glasses go, before the next session starts. */
    private var closing: Job? = null
    /** The page already on the glasses, so the same one isn't written twice. */
    private var sent: List<String>? = null
    /** A pending clear held back so the last caption words linger a moment. */
    private var linger: Job? = null
    /** The idle countdown to the power-save notice, while nothing new is shown. */
    private var powerSave: Job? = null
    /** Pages go out one at a time, so a power-save step can't land after a newer page. */
    private val writes = Mutex()
    /** Bumped for every new page, so a power-save step knows something newer took over. */
    private var stamp = 0

    /** Whether the app still needs permission to use Bluetooth. */
    fun needsPermission(): Boolean = !BasisGlassesLink.hasPermission(context)

    /** The permissions to ask for (an empty array on Android 11 and older). */
    fun permissions(): Array<String> = BasisGlassesLink.permissions()

    /** Starts showing [conversation] on the glasses, connecting them if need be. */
    fun follow(conversation: StateFlow<ConversationController.UiState>) {
        if (session?.isActive == true) {
            // Already showing: still worth reconnecting (permission just granted, or asked to look again).
            link.connect()
            return
        }
        sent = null
        quiet()
        val previousClose = closing
        session = scope.launch {
            // A stop still finishing would otherwise disconnect the link just
            // after this session connected it.
            previousClose?.join()
            link.connect()
            combine(
                conversation.map { page(it) }.distinctUntilChanged(),
                link.status,
            ) { page, status -> page to (status is GlassesStatus.Connected) }
                .conflate()
                .collect { (page, connected) ->
                    if (!connected) {
                        // Whatever was on the glasses is gone with the link.
                        sent = null
                        powerSave?.cancel()
                        powerSave = null
                        return@collect
                    }
                    if (page == null || page == sent) return@collect
                    if (show(page)) {
                        // Something new is on the display: the idle countdown starts again.
                        armPowerSave()
                    }
                }
        }
    }

    /** Shows the newest caption words on the glasses, connecting them if need be. */
    fun followCaptions(live: Flow<String>) {
        if (session?.isActive == true) {
            // Already showing: still worth reconnecting (permission just granted, or asked to look again).
            link.connect()
            return
        }
        sent = null
        quiet()
        val previousClose = closing
        session = scope.launch {
            previousClose?.join()
            link.connect()
            combine(
                live.map { GlassesScreen.captions(it) }.distinctUntilChanged(),
                link.status,
            ) { page, status -> page to (status is GlassesStatus.Connected) }
                .conflate()
                .collect { (page, connected) ->
                    if (!connected) {
                        // Whatever was on the glasses is gone with the link.
                        sent = null
                        linger?.cancel()
                        linger = null
                        return@collect
                    }
                    if (page == sent) return@collect
                    if (page.all { it.isEmpty() }) {
                        // Hold the last words a moment instead of wiping them the
                        // instant the text goes blank (a stop, or a pause between notes).
                        linger?.cancel()
                        linger = scope.launch {
                            delay(CAPTION_LINGER_MS)
                            show(page)
                        }
                    } else {
                        linger?.cancel()
                        linger = null
                        show(page)
                    }
                }
        }
    }

    /** Looks for the glasses again after they weren't found, were turned off, or were refused. */
    fun retry() {
        link.connect()
    }

    /** Sets the display brightness; false if the glasses aren't connected right now. */
    suspend fun setBrightness(level: Int): Boolean = link.setBrightness(level)

    /**
     * Leaves conversation mode without letting the glasses go: the page session
     * stops and the display blanks, but the link and its heartbeat stay up, so
     * the next conversation finds them already connected. Glasses that aren't
     * connected are left alone — leaving never starts a scan.
     */
    fun leave() {
        session?.cancel()
        session = null
        quiet()
        scope.launch {
            if (link.status.value !is GlassesStatus.Connected) return@launch
            show(GlassesScreen.blank)
        }
    }

    /** Stops showing anything and lets the glasses go. */
    fun stop() {
        session?.cancel()
        session = null
        sent = null
        quiet()
        closing = scope.launch {
            link.clear()
            link.close()
        }
    }

    /**
     * Puts [page] on the glasses; true if they took it. Bumping the stamp inside
     * the lock means a power-save step already under way can't overwrite it.
     */
    private suspend fun show(page: List<String>): Boolean = writes.withLock {
        if (!link.show(page)) return@withLock false
        sent = page
        stamp++
        true
    }

    /** As [show], but only if nothing newer has been shown since [at]. */
    private suspend fun showIfCurrent(at: Int, page: List<String>): Boolean = writes.withLock {
        if (stamp != at) return@withLock false
        if (!link.show(page)) return@withLock false
        sent = page
        true
    }

    /**
     * Starts the idle countdown: after a minute on the same page the glasses say
     * they're turning the display off, then go blank — connected all the while.
     * Any new page cancels it and arms a fresh one.
     */
    private fun armPowerSave() {
        val at = stamp
        powerSave?.cancel()
        powerSave = scope.launch {
            delay(POWER_SAVE_IDLE_MS)
            if (!showIfCurrent(at, GlassesScreen.powerSave())) return@launch
            delay(POWER_SAVE_NOTICE_MS)
            showIfCurrent(at, GlassesScreen.blank)
        }
    }

    /** Drops the idle countdown and any lingering clear: a new session starts fresh. */
    private fun quiet() {
        powerSave?.cancel()
        powerSave = null
        linger?.cancel()
        linger = null
        stamp++
    }

    private fun page(state: ConversationController.UiState): List<String>? {
        if (!state.visible) return null
        val settings = state.settings
        return GlassesScreen.of(
            stage = state.stage,
            myLanguage = settings.myLanguage,
            theirLanguage = settings.theirLanguage,
            scope = settings.glassesScope,
            listening = state.listening,
        )
    }

}
