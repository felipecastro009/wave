package com.wave.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Whether the device has a connection that actually reaches the internet — not "is it Wi-Fi", which
 * is a different question and the only one playback used to ask. Shared with the audio ladder, which
 * needs it to skip network sources instead of paying their failures one by one.
 *
 * Transport alone is not enough: a Wi-Fi with a captive portal, or one the router answers on while
 * the uplink is down, has a transport and no internet. [LikesOfflineNetworks.classify] reads
 * transports (that is the right question for "is this download local?"); here the system's own
 * verdict — `VALIDATED` — is the question being asked, so a dead Wi-Fi reads as no connection.
 */
internal fun hasActiveNetwork(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val active = manager.activeNetwork ?: return false
    val capabilities = manager.getNetworkCapabilities(active) ?: return false
    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}.getOrDefault(false)

/**
 * Reads "is this connection local?" for the offline-likes rule, through [isWifiOrEthernet] so the
 * answer is the same one playback gives — a VPN over Wi-Fi counts as local here too.
 *
 * The screen used to call a one-shot read during composition. Nothing recomposed when the phone
 * changed networks, so a request made on mobile data sat on "waiting for Wi-Fi" with no way back,
 * and connecting to Wi-Fi afterwards never started it. [flow] is the observation that closes that
 * gap: it turns a network change into state the screen and the queue both see.
 *
 * Passive only: it registers a callback and never changes connectivity or makes a request.
 */
internal object LikesOfflineNetworks {
    fun classify(context: Context): LikesOfflineNetwork = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
            ?: return LikesOfflineNetwork.Offline
        val active = manager.activeNetwork ?: return LikesOfflineNetwork.Offline
        fun transportsOf(network: Network?): Set<ConnectionTransport> {
            val capabilities = network?.let(manager::getNetworkCapabilities) ?: return emptySet()
            return buildSet {
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(ConnectionTransport.Wifi)
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(ConnectionTransport.Ethernet)
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(ConnectionTransport.Cellular)
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add(ConnectionTransport.Vpn)
            }
        }
        val transports = transportsOf(active)
        // A VPN hides the network that carries it, so only then is the connected list worth reading.
        val connected = if (ConnectionTransport.Vpn in transports) {
            manager.allNetworks.map(::transportsOf)
        } else {
            emptyList()
        }
        if (isWifiOrEthernet(transports, connected)) LikesOfflineNetwork.Local else LikesOfflineNetwork.Metered
    }.getOrDefault(LikesOfflineNetwork.Offline)

    /** Emits the current class, then one value per network change; identical values are dropped. */
    fun flow(context: Context): Flow<LikesOfflineNetwork> = callbackFlow {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(classify(appContext))
            }

            override fun onLost(network: Network) {
                trySend(classify(appContext))
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(classify(appContext))
            }
        }
        val registered = manager != null &&
            runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        trySend(classify(appContext))
        awaitClose {
            if (registered) {
                try {
                    manager.unregisterNetworkCallback(callback)
                } catch (_: Exception) {
                    // Already gone with the process; nothing to hand back.
                }
            }
        }
    }.distinctUntilChanged()
}
