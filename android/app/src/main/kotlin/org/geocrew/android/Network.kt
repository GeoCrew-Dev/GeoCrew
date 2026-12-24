package org.geocrew.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Whether the phone is on a network that does not count the data, as Wi-Fi does not (another phone's hotspot does). */
fun unmetered(context: Context): Boolean {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
    return connectivity.activeNetwork != null && !connectivity.isActiveNetworkMetered
}

/**
 * Whether [server] (https://192.168.43.1:8443, say) is one beside the phone,
 * as a leader's phone is (ADR 0021): at an address only its own network has.
 * What goes there costs no data, even over a hotspot.
 */
fun nearbyServer(server: String): Boolean {
    val host = runCatching { URI(server).host }.getOrNull() ?: return false
    if (host.equals("localhost", ignoreCase = true)) return true
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4 || parts.any { it !in 0..255 }) return false
    val (a, b) = parts
    return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
}

/**
 * The network the phone uses, by the number the system gives each connection
 * to one; null while there is none. Followed as long as the app runs.
 */
fun networkOf(context: Context): StateFlow<Long?> {
    val now = MutableStateFlow<Long?>(null)
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return now
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            now.value = network.networkHandle
        }

        override fun onLost(network: Network) {
            now.compareAndSet(network.networkHandle, null)
        }
    }
    // The system takes only so many callbacks; without one, the channel finds out by itself, more slowly.
    runCatching { connectivity.registerDefaultNetworkCallback(callback) }
    return now
}
