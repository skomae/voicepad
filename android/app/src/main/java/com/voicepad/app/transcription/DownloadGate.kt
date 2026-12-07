package com.voicepad.app.transcription

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.resume

/** What to do about a model download on mobile data. */
enum class CellularDownloads(val label: String) {
    ASK("Ask first"),
    ALWAYS("Always download"),
    WIFI_ONLY("Wait for Wi-Fi"),
}

/**
 * Holds big model downloads back on metered connections. Called right before
 * a download touches the network (a copy in the model folder never asks):
 * on Wi-Fi it returns at once; on mobile data it asks, showing the size, and
 * either goes ahead or waits until the phone is on an unmetered network.
 */
class DownloadGate(context: Context, private val policy: () -> CellularDownloads) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** A download waiting for the user's answer, for the dialog. */
    data class Request(val name: String, val sizeMb: Int)

    /** A download waiting for an unmetered network, for status lines. */
    data class Waiting(val name: String)

    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()
    private val _waiting = MutableStateFlow<Waiting?>(null)
    val waiting: StateFlow<Waiting?> = _waiting.asStateFlow()

    /** The question on screen, if any. Downloads run on IO threads, so it's volatile. */
    @Volatile private var answer: CompletableDeferred<Boolean>? = null
    /** One question at a time. */
    private val asking = Mutex()
    /** Names the user said yes to on mobile data, until the app restarts. */
    private val approved: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    fun isMetered(): Boolean {
        val caps = connectivity?.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Returns when [name] (about [sizeMb] MB) may be downloaded. */
    suspend fun clear(name: String, sizeMb: Int) {
        when (decide(isMetered(), policy(), name in approved)) {
            Decision.GO -> return
            Decision.WAIT -> return awaitUnmetered(name)
            Decision.ASK -> Unit
        }
        // A second download waits behind the first question. If the waiting download is
        // cancelled (a model switch), the finally block clears the question, so nothing hangs.
        val now = asking.withLock {
            if (name in approved || !isMetered()) return@withLock true
            val deferred = CompletableDeferred<Boolean>()
            answer = deferred
            _request.value = Request(name, sizeMb)
            try {
                deferred.await()
            } finally {
                _request.value = null
                answer = null
                deferred.cancel()
            }
        }
        if (now) approved += name else awaitUnmetered(name)
    }

    /** The user's answer: true downloads now on mobile data, false waits for Wi-Fi. */
    fun answer(downloadNow: Boolean) {
        answer?.complete(downloadNow)
    }

    private suspend fun awaitUnmetered(name: String) {
        if (!isMetered()) return
        val cm = connectivity ?: return
        _waiting.value = Waiting(name)
        try {
            suspendCancellableCoroutine { cont ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && cont.isActive
                        ) {
                            runCatching { cm.unregisterNetworkCallback(this) }
                            cont.resume(Unit)
                        }
                    }
                }
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    .build()
                cm.registerNetworkCallback(request, callback)
                cont.invokeOnCancellation { runCatching { cm.unregisterNetworkCallback(callback) } }
            }
        } finally {
            _waiting.value = null
        }
    }

    enum class Decision { GO, ASK, WAIT }

    companion object {
        /** Pure: what to do for one download. */
        fun decide(metered: Boolean, policy: CellularDownloads, alreadyApproved: Boolean): Decision = when {
            !metered -> Decision.GO
            policy == CellularDownloads.ALWAYS || alreadyApproved -> Decision.GO
            policy == CellularDownloads.WIFI_ONLY -> Decision.WAIT
            else -> Decision.ASK
        }
    }
}
