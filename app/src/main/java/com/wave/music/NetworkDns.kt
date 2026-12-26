package com.wave.music

import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * googlevideo stream URLs are bound to the client IP seen by the InnerTube player call (`ip=` parameter). This [Dns] is
 * shared by the InnerTube client and the googlevideo chunk fetches so both leave on the same address family: IPv4 when
 * the host has any IPv4 address, IPv6 only when it has none.
 */
internal object Ipv4FirstDns : Dns {
    private val familyByHost = ConcurrentHashMap<String, String>()

    /** IPv4 addresses first, then IPv6, each group keeping the resolver's order. */
    fun order(addresses: List<InetAddress>): List<InetAddress> {
        val (v4, other) = addresses.partition { it is Inet4Address }
        return v4 + other
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val ordered = order(Dns.SYSTEM.lookup(hostname))
        ordered.firstOrNull()?.let { familyByHost[hostname.lowercase()] = ipFamily(it) }
        return ordered
    }

    /** Family ("v4" or "v6") of the first address most recently resolved for [host], or "none" if never resolved. */
    fun familyFor(host: String): String = familyByHost[host.lowercase()] ?: "none"
}

internal fun ipFamily(address: InetAddress): String = if (address is Inet4Address) "v4" else "v6"

/** Family of a textual IP: "v6" when it contains ':', "v4" when it is a dotted quad, else "none". Never logs the address. */
internal fun ipFamily(ip: String?): String = when {
    ip.isNullOrEmpty() -> "none"
    ':' in ip -> "v6"
    ip.split('.').let { p -> p.size == 4 && p.all { it.toIntOrNull() in 0..255 } } -> "v4"
    else -> "none"
}

/** Family of the `ip=` query parameter of a stream URL ("none" when absent). */
internal fun streamUrlIpFamily(url: String): String = ipFamily(url.toHttpUrlOrNull()?.queryParameter("ip"))

/** Diagnostic line under the WaveAudio tag. Callers must never include URLs, ips, tokens, cookies or visitor data. */
internal fun debugLog(message: () -> String) {
    // `debug` builds always log; a release-shaped build can opt in with -PwaveDiagLog=true, which is
    // how the side-by-side RC explains a timing that only happens on the device.
    if (BuildConfig.DEBUG || BuildConfig.DIAG_LOG) runCatching {
        val line = message()
        android.util.Log.i("WaveAudio", line)
        WaveDiagnostics.record(line)
    } // never throws (plain JVM unit tests)
}

/** No-op placeholder kept for call-site compatibility after removing temporary region/googlevideo debug logging. */
internal fun okhttp3.OkHttpClient.Builder.debugConnectionListener(): okhttp3.OkHttpClient.Builder = this
