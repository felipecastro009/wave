// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from Barr-Music (GPL-3.0), shared/.../data/YouTubeAddressFamily.kt and AndroidNetworkKey.kt.
package com.wave.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Dns
import okhttp3.Interceptor

/**
 * Whether YouTube is reached over IPv4 only, network by network.
 *
 * A googlevideo URL is bound to the address family of the player request that minted it. If the
 * player request and the media fetch leave over different families on a dual-stack network, the
 * URL answers 403 for every client. A refused link earns one retry with YouTube pinned to IPv4 on
 * this network; only a network that actually benefits is remembered across launches.
 */
internal object YouTubeAddressFamily {
    interface Store {
        fun read(): String?
        fun write(value: String)
    }

    @Volatile var networkKey: () -> String = { UNKNOWN_NETWORK }

    const val UNKNOWN_NETWORK = "unknown"

    @Volatile private var store: Store? = null
    private val ipv4Networks = LinkedHashSet<String>()
    private val trials = HashSet<String>()
    private val noHelpAt = ConcurrentHashMap<String, Long>()

    fun install(store: Store) {
        this.store = store
        val saved = runCatching { store.read() }.getOrNull().orEmpty()
            .lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        synchronized(this) { ipv4Networks.addAll(saved) }
    }

    fun ipv4Only(): Boolean {
        val key = networkKey()
        return synchronized(this) { key in ipv4Networks }
    }

    fun isYouTubeHost(host: String): Boolean {
        val h = host.lowercase()
        return YOUTUBE_DOMAINS.any { h == it || h.endsWith(".$it") }
    }

    /** The system resolver, with YouTube's answers cut to IPv4 while [ipv4Only]. */
    val dns = Dns { host ->
        val all = Dns.SYSTEM.lookup(host)
        val usable = addressesFor(host, all)
        // Preserve Wave's IPv4-first ordering on networks that do not need the hard pin.
        if (isYouTubeHost(host) && !ipv4Only()) Ipv4FirstDns.order(usable) else usable
    }

    internal fun addressesFor(host: String, all: List<InetAddress>): List<InetAddress> {
        if (!isYouTubeHost(host) || !ipv4Only()) return all
        return all.filter { it is Inet4Address }.ifEmpty { all }
    }

    val connectGuard = Interceptor { chain ->
        try {
            chain.proceed(chain.request())
        } catch (e: ConnectException) {
            onConnectFailed(chain.request().url.host)
            throw e
        } catch (e: NoRouteToHostException) {
            onConnectFailed(chain.request().url.host)
            throw e
        }
    }

    /** Returns the network key of a trial when the refusal should be retried on IPv4, else null. */
    fun beginTrial(): String? {
        val key = networkKey()
        val now = monotonicNowMs()
        noHelpAt[key]?.let { if (now - it < TRIAL_COOLDOWN_MS) return null }
        synchronized(this) {
            if (key in ipv4Networks) return null
            ipv4Networks += key
            trials += key
        }
        evictConnections()
        debugLog { "YouTube IPv4 trial started" }
        return key
    }

    fun endTrial(key: String, played: Boolean) {
        if (played) {
            val saved = synchronized(this) {
                if (!trials.remove(key)) return
                confirmed()
            }
            persist(saved)
        } else {
            synchronized(this) {
                if (!trials.remove(key)) return
                ipv4Networks -= key
            }
            noHelpAt[key] = monotonicNowMs()
            evictConnections()
        }
    }

    private fun onConnectFailed(host: String) {
        if (!isYouTubeHost(host)) return
        val key = networkKey()
        val saved = synchronized(this) {
            if (key !in ipv4Networks) return
            ipv4Networks -= key
            trials -= key
            confirmed()
        }
        persist(saved)
        noHelpAt[key] = monotonicNowMs()
    }

    private fun confirmed(): String = (ipv4Networks - trials - UNKNOWN_NETWORK).joinToString("\n")

    private fun persist(joined: String) {
        val kept = joined.lines().filter(String::isNotEmpty).takeLast(MAX_REMEMBERED)
        runCatching { store?.write(kept.joinToString("\n")) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun evictConnections() {
        runCatching { ChunkedYouTubeDataSource.evictConnectionPool() }
        runCatching { AUTH_HTTP.connectionPool.evictAll() }
        runCatching { YOUTUBE_HTTP.connectionPool.evictAll() }
    }

    internal fun reset() {
        synchronized(this) {
            ipv4Networks.clear()
            trials.clear()
        }
        noHelpAt.clear()
        networkKey = { UNKNOWN_NETWORK }
        store = null
    }

    private const val TRIAL_COOLDOWN_MS = 30 * 60 * 1000L
    private const val MAX_REMEMBERED = 16

    private val YOUTUBE_DOMAINS = listOf(
        "googlevideo.com",
        "youtube.com",
        "youtubei.googleapis.com",
        "youtube-nocookie.com",
    )
}

private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

/**
 * The current network as an opaque hashed key (carrier for cellular, gateways/DNS/domains for
 * Wi-Fi/Ethernet). No SSID permission needed and nothing identifying is stored.
 */
internal object AndroidNetworkKey {
    @Volatile private var current = YouTubeAddressFamily.UNKNOWN_NETWORK

    fun install(context: Context) {
        val app = context.applicationContext
        val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return
        val telephony = app.getSystemService(TelephonyManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var caps: NetworkCapabilities? = null
            private var link: LinkProperties? = null

            override fun onAvailable(network: Network) = synchronized(this) {
                caps = null
                link = null
                current = YouTubeAddressFamily.UNKNOWN_NETWORK
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                synchronized(this) {
                    caps = capabilities
                    publish()
                }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                synchronized(this) {
                    link = linkProperties
                    publish()
                }

            override fun onLost(network: Network) = synchronized(this) {
                caps = null
                link = null
                current = YouTubeAddressFamily.UNKNOWN_NETWORK
            }

            private fun publish() {
                val c = caps ?: return
                val l = link ?: return
                current = runCatching { keyFor(c, l, telephony) }
                    .getOrDefault(YouTubeAddressFamily.UNKNOWN_NETWORK)
            }
        }
        if (runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess) {
            YouTubeAddressFamily.networkKey = { current }
        }
    }

    private fun keyFor(caps: NetworkCapabilities, link: LinkProperties, telephony: TelephonyManager?): String {
        val identity = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn|" + linkIdentity(link)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                "cell|" + (carrier(telephony) ?: linkIdentity(link))
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi|" + linkIdentity(link)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth|" + linkIdentity(link)
            else -> "other|" + linkIdentity(link)
        }
        return sha256(identity).take(16)
    }

    private fun carrier(telephony: TelephonyManager?): String? {
        telephony ?: return null
        val dataSim = SubscriptionManager.getDefaultDataSubscriptionId()
        val forData = if (dataSim != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            runCatching { telephony.createForSubscriptionId(dataSim) }.getOrNull()
        } else null
        return (forData ?: telephony).networkOperator?.takeIf { it.isNotBlank() }
    }

    private fun linkIdentity(link: LinkProperties): String {
        val gateways = link.routes.filter { it.isDefaultRoute }.mapNotNull { it.gateway?.hostAddress }.sorted()
        val dns = link.dnsServers.mapNotNull { it.hostAddress }.sorted()
        return "gw=${gateways.joinToString(",")};dns=${dns.joinToString(",")};domains=${link.domains.orEmpty()}"
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
