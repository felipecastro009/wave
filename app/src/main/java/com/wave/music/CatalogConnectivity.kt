package com.wave.music

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

/** Passive system observation only. Never makes a request or changes connectivity. */
@Composable
internal fun catalogDisconnected(): Boolean {
    val context = LocalContext.current.applicationContext
    val cm = remember(context) { context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }
    fun offline() = runCatching { cm != null && (cm.activeNetwork == null ||
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == false) }.getOrDefault(false)
    var disconnected by remember(cm) { mutableStateOf(offline()) }
    DisposableEffect(cm) {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { disconnected = offline() }
            override fun onLost(network: Network) { disconnected = offline() }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) { disconnected = offline() }
        }
        val registered = cm != null && runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess
        disconnected = offline()
        onDispose { if (registered) runCatching { cm?.unregisterNetworkCallback(cb) } }
    }
    return disconnected
}
