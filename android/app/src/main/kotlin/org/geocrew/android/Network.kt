package org.geocrew.android

import android.content.Context
import android.net.ConnectivityManager
import java.net.URI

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
