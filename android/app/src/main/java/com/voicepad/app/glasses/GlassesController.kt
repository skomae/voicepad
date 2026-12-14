package com.voicepad.app.glasses

import android.content.Context
import com.voicepad.app.conversation.ConversationController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/** How long the last caption words stay on the glasses after the text goes blank. */
private const val CAPTION_LINGER_MS = 5_000L

/** How long the display may sit on one page before it offers to turn itself off. */
private const val POWER_SAVE_IDLE_MS = 60_000L

/** How long the power-save notice stays up before the display blanks. */
private const val POWER_SAVE_NOTICE_MS = 4_000L

/** First wait before retrying a page that failed to reach both arms. */
private const val RETRY_MIN_MS = 400L

/** Cap on the retry backoff; the latest page is still retried while the link is up. */
private const val RETRY_MAX_MS = 2_000L

/**
 * Keeps a pair of Even Realities G1 glasses showing the conversation.
 *
 * Conversation mode does the listening, transcribing and translating; this
 * turns its stage into pages of five 40-column lines ([GlassesScreen]) and
 * writes each page once, only when it changes. A single writer coroutine owns
 * the display: every new page atomically replaces a single "newest page" slot,
 * so obsolete queued pages are dropped, and after a write finishes the writer
 * immediately picks up the newest page. A page in flight is never cancelled
 * mid-packet (that could leave the two lenses showing different fragments);
 * if a write fails or times out, the latest page is retried after a short
 * backoff, and a newer page or [leave]/[stop] wins over the retry.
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

    /** A page queued for the writer. */
    private data class Slot(
        val page: List<String>,
        /** [stamp] when queued: a newer page (or a quiet/leave) invalidates a failed slot. */
        val at: Int,
        /** Session pages restart the idle countdown when written; blanks don't. */
        val armPowerSave: Boolean,
    )

    /** The page the writer is writing right now, if any (never cancelled mid-packet). */
    private var writing: List<String>? = null
    /** The newest page waiting to be written; replacing it drops the obsolete queued one. */
    private val latest = AtomicReference<Slot?>(null)
    /** Wakes the writer whenever [latest] changes; conflated, since the slot holds the newest. */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** The only coroutine that writes pages, so an in-flight write is never cancelled midway. */
    private val writer = scope.launch { writeLoop() }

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
                .collect { (page, connected) ->
                    if (!connected) {
                        // Whatever was on the glasses is gone with the link.
                        sent = null
                        powerSave?.cancel()
                        powerSave = null
                        latest.set(null)
                        return@collect
                    }
                    if (page == null) return@collect
                    submit(page, armPowerSave = true)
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
                .collect { (page, connected) ->
                    if (!connected) {
                        // Whatever was on the glasses is gone with the link.
                        sent = null
                        linger?.cancel()
                        linger = null
                        latest.set(null)
                        return@collect
                    }
                    if (page == sent) {
                        // Back to what is already shown: drop anything queued behind it
                        // (submit keeps it only if a different page is mid-write).
                        submit(page)
                        return@collect
                    }
                    if (page.all { it.isEmpty() }) {
                        // Hold the last words a moment instead of wiping them the
                        // instant the text goes blank (a stop, or a pause between notes).
                        linger?.cancel()
                        linger = scope.launch {
                            delay(CAPTION_LINGER_MS)
                            submit(page)
                        }
                    } else {
                        linger?.cancel()
                        linger = null
                        submit(page)
                    }
                }
        }
    }

    /** Looks for the glasses again after they weren't found, were turned off, or were refused. */
    fun retry() {
        link.connect()
    }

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
        if (link.status.value !is GlassesStatus.Connected) return
        submit(GlassesScreen.blank)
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

    /** The single writer: takes the newest page, writes it, then rechecks the slot. */
    private suspend fun writeLoop() {
        var retryDelay = RETRY_MIN_MS
        for (ignored in wake) {
            while (true) {
                val slot = latest.get() ?: break
                if (!latest.compareAndSet(slot, null)) continue
                if (slot.page == sent) continue
                // A newer page or quiet() already took over: this write may finish, but
                // it must not restart the idle countdown over newer state.
                val current = stamp == slot.at
                writing = slot.page
                val ok = try {
                    show(slot.page)
                } finally {
                    writing = null
                }
                if (ok) {
                    retryDelay = RETRY_MIN_MS
                    if (slot.armPowerSave && current) armPowerSave()
                    continue
                }
                // Failed (including the link's 5s outer timeout): retry the latest page
                // after a short backoff unless a newer page or leave/stop took over.
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(RETRY_MAX_MS)
                if (stamp == slot.at && latest.get() == null &&
                    link.status.value is GlassesStatus.Connected
                ) {
                    latest.compareAndSet(null, slot)
                }
            }
        }
    }

    /**
     * Offers [page] to the writer. Only the newest page is kept; it is written
     * immediately if the writer is idle, or right after the page in flight.
     */
    private fun submit(page: List<String>, armPowerSave: Boolean = false) {
        // Already being written: don't duplicate it (a status/battery update re-emits the page).
        if (writing == page) return
        if (page == sent) {
            // Back to what is already on the glasses. Keep it queued only when a
            // different page is mid-write (it will replace that page); otherwise drop.
            if (writing != null) {
                stamp++
                latest.set(Slot(page, stamp, armPowerSave))
                wake.trySend(Unit)
            } else {
                latest.set(null)
            }
            return
        }
        val queued = latest.get()
        if (queued != null && queued.page == page) {
            if (armPowerSave && !queued.armPowerSave) latest.set(queued.copy(armPowerSave = true))
            return
        }
        stamp++
        latest.set(Slot(page, stamp, armPowerSave))
        wake.trySend(Unit)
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

    /** Drops the idle countdown, any lingering clear and any queued page: a new session starts fresh. */
    private fun quiet() {
        powerSave?.cancel()
        powerSave = null
        linger?.cancel()
        linger = null
        stamp++
        latest.set(null)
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
