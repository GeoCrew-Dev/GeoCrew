package org.geocrew.android

import android.annotation.SuppressLint
import android.location.GnssStatus
import android.location.LocationManager
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.geocrew.core.files.manual.Help

/** One satellite as the phone hears it: its system (GnssStatus.CONSTELLATION_*), whether the fix uses it, and its signal in dB-Hz. */
data class Satellite(val system: Int, val used: Boolean, val signal: Float)

/** A system's satellites: how many the fix uses of those heard, and the mean signal of those used (null when none is). */
data class SatelliteRow(val system: Int, val used: Int, val heard: Int, val signal: Float?)

/** [satellites] by system, those the fix uses most first. */
internal fun satelliteRows(satellites: List<Satellite>): List<SatelliteRow> =
    satellites.groupBy { it.system }
        .map { (system, all) ->
            val used = all.filter { it.used }
            SatelliteRow(system, used.size, all.size, used.takeIf { it.isNotEmpty() }?.map { it.signal }?.average()?.toFloat())
        }
        .sortedWith(compareByDescending<SatelliteRow> { it.used }.thenByDescending { it.heard }.thenBy { it.system })

/** What a satellite system is called, with where it is from for the less known. */
@StringRes
internal fun systemName(system: Int): Int = when (system) {
    GnssStatus.CONSTELLATION_BEIDOU -> R.string.gnss_beidou
    GnssStatus.CONSTELLATION_GPS -> R.string.gnss_gps
    GnssStatus.CONSTELLATION_GLONASS -> R.string.gnss_glonass
    GnssStatus.CONSTELLATION_GALILEO -> R.string.gnss_galileo
    GnssStatus.CONSTELLATION_QZSS -> R.string.gnss_qzss
    GnssStatus.CONSTELLATION_IRNSS -> R.string.gnss_irnss
    GnssStatus.CONSTELLATION_SBAS -> R.string.gnss_sbas
    else -> R.string.gnss_other
}

/** Whole seconds from a position taken at [takenNanos] to [nowNanos], both by the clock since the phone started. */
internal fun ageSeconds(takenNanos: Long, nowNanos: Long): Int = ((nowNanos - takenNanos).coerceAtLeast(0) / 1_000_000_000L).toInt()

/**
 * What the phone's satellite receiver is doing (from the map menu): whether
 * it has a position and from where, how long ago and how close, and the
 * satellites of each system it hears and uses. Nothing is recorded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("MissingPermission") // listened to only once mayLocate says the app may
@Composable
fun GnssScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(LocationManager::class.java) }
    // Both can change while the page is open: location turned on from the quick settings, say.
    var allowed by remember { mutableStateOf(mayLocate(context)) }
    var on by remember { mutableStateOf(manager?.isLocationEnabled == true) }
    var satellites by remember { mutableStateOf<List<Satellite>?>(null) }
    // The position, read while the page is open; GNSS first, as on the map.
    val position by rememberPhonePosition(allowed && on)
    // Ticks each second, for how long ago the position was taken and whether the phone can still be located.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtimeNanos()
            allowed = mayLocate(context)
            on = manager?.isLocationEnabled == true
            delay(1_000)
        }
    }
    DisposableEffect(allowed, on) {
        if (!allowed || !on || manager == null) return@DisposableEffect onDispose {}
        val callback = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                satellites = (0 until status.satelliteCount).map { Satellite(status.getConstellationType(it), status.usedInFix(it), status.getCn0DbHz(it)) }
            }

            override fun onStopped() {
                satellites = null
            }
        }
        runCatching { manager.registerGnssStatusCallback(context.mainExecutor, callback) }
        onDispose { manager.unregisterGnssStatusCallback(callback) }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.gnss_title)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = { HelpButton(Help.SATELLITES) },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    !allowed -> Text(stringResource(R.string.gnss_no_permission), style = MaterialTheme.typography.bodyLarge)
                    !on -> Text(stringResource(R.string.gnss_off), style = MaterialTheme.typography.bodyLarge)
                    else -> {
                        val fix = position
                        if (fix == null) {
                            Text(stringResource(R.string.gnss_no_fix), style = MaterialTheme.typography.titleMedium)
                        } else {
                            val fromGnss = fix.provider == LocationManager.GPS_PROVIDER
                            Text(stringResource(if (fix.provider == Receiver.PROVIDER) R.string.gnss_from_receiver else if (fromGnss) R.string.gnss_from_satellites else R.string.gnss_from_network), style = MaterialTheme.typography.titleMedium)
                            val age = ageSeconds(fix.elapsedRealtimeNanos, now)
                            Text(pluralStringResource(R.plurals.gnss_age, age, age), style = MaterialTheme.typography.bodyLarge)
                            if (fix.hasAccuracy()) {
                                Text(stringResource(R.string.gnss_accuracy, fix.accuracy.roundToInt()), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        val heard = satellites
                        if (heard.isNullOrEmpty()) {
                            Text(stringResource(R.string.gnss_listening), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text(stringResource(R.string.gnss_used, heard.count { it.used }, heard.size), style = MaterialTheme.typography.titleMedium)
                            for (row in satelliteRows(heard)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(stringResource(systemName(row.system)), style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        listOfNotNull(
                                            stringResource(R.string.gnss_used_short, row.used, row.heard),
                                            row.signal?.let { stringResource(R.string.gnss_signal, it.roundToInt()) },
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
