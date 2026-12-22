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
    private val onRecoveryRequested: (Int) -> Unit = {},
    /** The start never advanced: re-resolve the same track without hunting for lossless. */
    private val onStallBypassLossless: () -> Unit = {},
    /** The bypass did not help either: report a real failure instead of pretending to play. */
    private val onStallExhausted: () -> Unit = {}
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
    private var startGeneration: Long = 0L
    private var pendingStartWatchdog: Runnable? = null
    private var bypassRequested = false
    /** The newest operation this watchdog belongs to; an older load must not reset it. */
    private var startOperation: Long = 0L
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

    /**
     * Arms the start watchdog for the track that is about to play, whatever the network did.
     *
     * The transition watchdog only arms on a handoff or on a return from offline, so on stable
     * Wi-Fi nothing ever watched a start: the observed freeze showed the new track, a pause button
     * (as if playing), position at 0:00, no codec badge, no error, and one case stayed frozen for
     * over 100 seconds. This watchdog notices "never advanced" and acts on it.
     */
    fun onTrackStart(operationId: Long = 0L) {
        if (released) return
        // A late load for a track the user already skipped away from must neither re-arm this
        // watchdog nor reset the bypass counter of the current start.
        if (operationId != 0L) {
            if (startOperation != 0L && operationId < startOperation) return
            startOperation = operationId
        }
        bypassRequested = false
        scheduleStartWatchdog(START_STALL_WINDOW_MS)
    }

    private fun scheduleStartWatchdog(windowMs: Long) {
        if (released || isOfflineUri()) return
        cancelStartWatchdog()
        val token = ++startGeneration
        val task = Runnable {
            if (released || token != startGeneration) return@Runnable
            if (isOfflineUri() || !player.playWhenReady) return@Runnable
            val state = player.playbackState
            if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) return@Runnable
            val position = player.currentPosition.coerceAtLeast(0L)
            val neverAdvanced = position < START_PROGRESS_MS && !player.isPlaying
            if (!neverAdvanced) return@Runnable
            if (bypassRequested) {
                debugLog { "NetworkStallReviver: start still stuck at $position ms after the bypass, reporting" }
                onStallExhausted()
                return@Runnable
            }
            bypassRequested = true
            debugLog { "NetworkStallReviver: start never advanced (state=$state position=$position), re-resolving without lossless" }
            onStallBypassLossless()
            scheduleStartWatchdog(START_REPORT_WINDOW_MS)
        }
        pendingStartWatchdog = task
        mainHandler.postDelayed(task, windowMs)
    }

    private fun cancelStartWatchdog() {
        pendingStartWatchdog?.let(mainHandler::removeCallbacks)
        pendingStartWatchdog = null
        startGeneration++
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
        cancelStartWatchdog()
        if (registered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(callback) }
            registered = false
        }
    }

    private companion object {
        const val NETWORK_STALL_WINDOW_MS = 3_000L
        /** How long a start may sit at the beginning without advancing before it is treated as stuck. */
        const val START_STALL_WINDOW_MS = 5_000L
        /** Additional grace after the lossless bypass before the failure is reported to the user. */
        const val START_REPORT_WINDOW_MS = 6_000L
        /** Below this the playhead has not left the beginning of the track. */
        const val START_PROGRESS_MS = 1_500L
    }
}
