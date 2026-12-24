package org.geocrew.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.geocrew.core.project.gnss.Averaged
import org.geocrew.core.project.gnss.Solution

/**
 * A position from the phone, or from the receiver outside it: WGS84, taken as CGCS2000 (ADR 0015), with how far off it may be, in
 * metres. Every page asks here where it is ([lastLocation], [currentFix], [rememberPhonePosition], [listenToPositions]), never the
 * system itself: while an outside receiver is in use its positions are the only ones there are (ADR 0025).
 */
data class Fix(
    val longitude: Double,
    val latitude: Double,
    val accuracy: Float?,
    val time: Long,
    /** Above the ellipsoid, in metres; null when it is not known. */
    val height: Double? = null,
    /** Whether it came from the outside receiver, and by which [solution]. */
    val receiver: Boolean = false,
    val solution: Solution? = null,
    /** The readings it is the mean of; null for a single one. */
    val average: Averaged? = null,
)

/** The outside receiver, while positions come from it; null when they come from the phone. */
internal fun receiverOf(context: Context): Receiver? = (context.applicationContext as? GeoCrewApplication)?.graph?.receiver?.takeIf { it.settings.on }

/** Whether the app may ask the phone where it is. */
fun mayLocate(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** The best position the phone already has, at most [maxAgeMs] old; null without permission or when there is none. */
@SuppressLint("MissingPermission") // mayLocate checks it
fun lastLocation(context: Context, maxAgeMs: Long): Location? {
    receiverOf(context)?.let { return it.location() }
    if (!mayLocate(context)) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    return listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
        .filter { it.ageMs() <= maxAgeMs }
        .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
}

/**
 * One position from the phone through its own location service, so no Google
 * services are needed: GNSS first, else the fused or network provider. A fix
 * at most [freshMs] old is used at once; otherwise this waits up to [waitMs]
 * for GNSS, then briefly for the other providers (under a roof GNSS may give
 * nothing), and last takes the best position at most [staleMs] old. Null
 * without permission or when there is none.
 */
@SuppressLint("MissingPermission") // mayLocate checks it
suspend fun currentFix(context: Context, freshMs: Long = 10_000, waitMs: Long = 30_000, staleMs: Long = 180_000): Fix? {
    receiverOf(context)?.let { receiver ->
        // One just turned on, or that lost its solution for a moment, gets a while. Never the phone's own in place of it.
        return withTimeoutOrNull(RECEIVER_WAIT_MS) {
            while (!receiver.mayPlace()) delay(200)
            receiver.location()?.toFix()
        }
    }
    if (!mayLocate(context)) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    if (providers.isEmpty()) return null
    fun best(maxAge: Long): Location? {
        return providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { it.ageMs() <= maxAge }
            .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
    }
    best(freshMs)?.let { return it.toFix() }
    suspend fun ask(provider: String, wait: Long): Location? = withTimeoutOrNull(wait) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            manager.getCurrentLocation(provider, signal, context.mainExecutor) { location ->
                if (continuation.isActive) continuation.resume(location)
            }
            continuation.invokeOnCancellation { signal.cancel() }
        }
    }
    ask(providers.first(), waitMs)?.let { return it.toFix() }
    for (other in providers.drop(1)) ask(other, 10_000)?.let { return it.toFix() }
    return best(staleMs)?.toFix()
}

/**
 * Has [onPosition] given a position every [everyMs] or so, on [executor], until what this gives back is run; null when the phone
 * gives none. From the outside receiver as soon as it is turned on, and from the phone again once it is off.
 */
internal fun listenToPositions(context: Context, everyMs: Long, executor: Executor, onPosition: (Location) -> Unit): (() -> Unit)? {
    val receiver = (context.applicationContext as GeoCrewApplication).graph.receiver
    val lock = Any()
    var over = false
    var end: (() -> Unit)? = if (receiver.settings.on) listenToReceiver(receiver, everyMs, executor, onPosition) else listenToPhone(context, everyMs, executor, onPosition) ?: return null
    val ended = receiver.whenSwitched { on ->
        synchronized(lock) {
            end?.invoke()
            end = if (over) null else if (on) listenToReceiver(receiver, everyMs, executor, onPosition) else listenToPhone(context, everyMs, executor, onPosition)
        }
    }
    return {
        ended()
        synchronized(lock) {
            over = true
            end?.invoke()
            end = null
        }
    }
}

private fun listenToReceiver(receiver: Receiver, everyMs: Long, executor: Executor, onPosition: (Location) -> Unit): () -> Unit {
    var last = 0L
    val listener: (Location) -> Unit = { at ->
        // A receiver may speak ten times a second.
        if (at.elapsedRealtimeNanos - last >= (everyMs - 100) * 1_000_000) {
            last = at.elapsedRealtimeNanos
            runCatching { executor.execute { onPosition(at) } }
        }
    }
    receiver.listen(listener)
    return { receiver.unlisten(listener) }
}

@SuppressLint("MissingPermission") // a track is started only with it
private fun listenToPhone(context: Context, everyMs: Long, executor: Executor, onPosition: (Location) -> Unit): (() -> Unit)? {
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val listener = LocationListener(onPosition)
    if (runCatching { manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, everyMs, 0f, executor, listener) }.isFailure) return null
    return { manager.removeUpdates(listener) }
}

private const val RECEIVER_WAIT_MS = 3_000L

private fun Location.toFix() = Fix(longitude, latitude, if (hasAccuracy()) accuracy else null, time, if (hasAltitude()) altitude else null, provider == Receiver.PROVIDER, solution)

// How long ago the phone took this position, by the clock that counts since it started: the wall clock may be wrong
// in the field (no network to set it), and a position from an hour ago must not pass for one just taken.
private fun Location.ageMs(): Long = (SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 1_000_000
