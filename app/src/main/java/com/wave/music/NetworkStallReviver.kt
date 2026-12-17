package com.wave.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player

/**
 * Monitors active Android [Network] transitions (Wi-Fi <-> Cellular) and playback stalls.
 * - On network handoff, evicts stale OkHttp sockets and starts a 3s stall watchdog.
 * - If playback stays stuck in buffering/ready-not-advancing after 3s, revives the stream cleanly.
 * - If an error occurs while offline, waits for network restoration and auto-resumes.
 */
internal class NetworkStallReviver(
    context: Context,
    private val player: Player,
    private val evictMediaConnectionPools: () -> Unit,
    private val isOfflineUri: () -> Boolean,
    private val onRecoveryRequested: (Int) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var activeNetwork: Network? = null
    @Volatile private var hasNetwork: Boolean = true
    @Volatile private var waitingForNetwork: Boolean = false
    @Volatile private var released: Boolean = false
    private var generation: Long = 0L
    private var pendingWatchdog: Runnable? = null
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainHandler.post {
                if (released) return@post
                val switched = activeNetwork != null && activeNetwork != network
                activeNetwork = network
                val wasOffline = !hasNetwork
                hasNetwork = true
                if (waitingForNetwork) {
                    waitingForNetwork = false
                    evictMediaConnectionPools()
                    // The transport/engine owns the retry budget and the pending seek target.
                    onRecoveryRequested(0)
                    return@post
                }
                if (switched || wasOffline) {
                    evictMediaConnectionPools()
                    scheduleStallWatchdog()
                }
            }
        }

        override fun onLost(network: Network) {
            mainHandler.post {
                if (released) return@post
                if (activeNetwork == network) {
                    val stillOnline = isNetworkCurrentlyAvailable()
                    hasNetwork = stillOnline
                    if (!stillOnline) {
                        activeNetwork = null
                    }
                }
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            mainHandler.post {
                if (released) return@post
                val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                if (validated && waitingForNetwork) {
                    waitingForNetwork = false
                    hasNetwork = true
                    activeNetwork = network
                    evictMediaConnectionPools()
                    onRecoveryRequested(0)
                }
            }
        }
    }

    fun start() {
        if (registered || released) return
        val cm = connectivityManager ?: return
        hasNetwork = isNetworkCurrentlyAvailable()
        activeNetwork = cm.activeNetwork
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            registered = true
        }
    }

    /** Called when ExoPlayer reports a playback error. Returns true if reviver took ownership (offline wait). */
    fun onPlaybackError(httpStatus: Int): Boolean {
        if (released || isOfflineUri()) return false
        if (httpStatus in 400..499) return false
        if (!isNetworkCurrentlyAvailable()) {
            hasNetwork = false
            waitingForNetwork = true
            cancelWatchdog()
            debugLog { "NetworkStallReviver: offline error, waiting for network to auto-resume" }
            return true
        }
        return false
    }

    fun onMediaLoaded() {
        waitingForNetwork = false
        cancelWatchdog()
    }

    private fun scheduleStallWatchdog() {
        if (released || isOfflineUri()) return
        if (!player.playWhenReady) return
        val state = player.playbackState
        if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) return
        cancelWatchdog()
        val token = ++generation
        val initialPos = player.currentPosition.coerceAtLeast(0L)
        val task = Runnable {
            if (released || token != generation) return@Runnable
            if (isOfflineUri() || !player.playWhenReady) return@Runnable
            if (!isNetworkCurrentlyAvailable()) {
                hasNetwork = false
                waitingForNetwork = true
                return@Runnable
            }
            val nowState = player.playbackState
            val nowPos = player.currentPosition.coerceAtLeast(0L)
            val stalled = nowState == Player.STATE_BUFFERING ||
                (nowState == Player.STATE_READY && nowPos <= initialPos && !player.isPlaying)
            if (stalled) {
                debugLog { "NetworkStallReviver: stalled after network switch (state=$nowState pos=$nowPos), reviving" }
                evictMediaConnectionPools()
                onRecoveryRequested(0)
            }
        }
        pendingWatchdog = task
        mainHandler.postDelayed(task, NETWORK_STALL_WINDOW_MS)
    }

    private fun cancelWatchdog() {
        pendingWatchdog?.let(mainHandler::removeCallbacks)
        pendingWatchdog = null
    }

    private fun isNetworkCurrentlyAvailable(): Boolean {
        val cm = connectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun release() {
        released = true
        waitingForNetwork = false
        cancelWatchdog()
        if (registered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
            registered = false
        }
    }

    private companion object {
        const val NETWORK_STALL_WINDOW_MS = 3_000L
    }
}
