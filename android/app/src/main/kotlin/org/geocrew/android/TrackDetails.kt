package org.geocrew.android

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.tracks.Moment
import org.geocrew.core.project.tracks.RecordedTrack
import org.geocrew.core.project.tracks.TrackGpx
import org.geocrew.core.project.tracks.TrackStats
import org.geocrew.core.project.tracks.TrackSummary
import org.geocrew.core.project.tracks.TrackTimeline
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.sources.GeoJsonSource

/** The first track in the GPX file at [path]; null when it cannot be read or holds none. */
internal suspend fun readTrack(path: String): RecordedTrack? = withContext(Dispatchers.IO) {
    try {
        File(path).inputStream().use { TrackGpx.read(it) }.firstOrNull()
    } catch (_: IOException) {
        null
    }
}

/**
 * What the track in the file [find] gives the path of comes to: how long it
 * is and took, where one stood, how much was climbed; and [onReplay] to see it
 * again on the map. [find] gives why not when the file is not to be had.
 */
@Composable
internal fun TrackDetails(title: String, find: suspend () -> Pair<String?, String?>, onReplay: (RecordedTrack) -> Unit, onDismiss: () -> Unit) {
    var track by remember { mutableStateOf<RecordedTrack?>(null) }
    var summary by remember { mutableStateOf<TrackSummary?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val unreadable = stringResource(R.string.track_unreadable)
    LaunchedEffect(Unit) {
        val (path, why) = find()
        val read = path?.let { readTrack(it) }
        if (read == null) problem = why ?: unreadable
        summary = read?.let { withContext(Dispatchers.Default) { TrackStats.of(it) } }
        track = read
    }
    val found = track
    val s = summary
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Route, null) },
        title = { TitleWithHelp(title, Help.TRACK) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when {
                    problem != null -> Text(problem.orEmpty())
                    found == null || s == null -> CircularProgressIndicator()
                    else -> SummaryRows(s)
                }
            }
        },
        confirmButton = {
            if (found?.timed == true) TextButton(onClick = { onReplay(found) }) { Text(stringResource(R.string.track_replay)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun SummaryRows(s: TrackSummary) {
    val zone = ZoneId.systemDefault()
    fun clock(time: Long, pattern: String = "HH:mm") = DateTimeFormatter.ofPattern(pattern).format(Instant.ofEpochMilli(time).atZone(zone))

    @Composable
    fun row(label: Int, value: String) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1.6f))
    }
    row(R.string.track_length, distanceText(s.metres))
    // What the position jumped about at the stops is no way walked.
    if (s.metres - s.walked >= 10) row(R.string.track_walked, distanceText(s.walked))
    val (from, to, recorded) = Triple(s.from, s.to, s.recorded)
    if (from == null || to == null || recorded == null) {
        Text(stringResource(R.string.track_no_times))
    } else {
        val day = "yyyy-MM-dd HH:mm"
        // On another day it is said which.
        row(R.string.track_when, clock(from, day) + " – " + if (clock(from, "yyyyMMdd") == clock(to, "yyyyMMdd")) clock(to) else clock(to, day))
        row(R.string.track_recorded_for, durationText(recorded))
        row(R.string.track_moving, durationText(s.moving ?: 0))
        s.speed?.takeIf { it > 0.05 }?.let { speed -> row(R.string.track_speed, stringResource(R.string.track_speed_value, String.format(Locale.ROOT, "%.1f", speed * 3.6), DateUtils.formatElapsedTime((1000 / speed).toLong()))) }
    }
    if (s.up != null && s.down != null) {
        row(R.string.track_climb, "↑ %.0f m  ↓ %.0f m".format(Locale.ROOT, s.up, s.down))
        row(R.string.track_heights, "%.0f – %.0f m".format(Locale.ROOT, s.lowest, s.highest))
        Text(stringResource(R.string.track_heights_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (s.stops.isNotEmpty()) {
        Text(pluralStringResource(R.plurals.track_stops, s.stops.size, s.stops.size, durationText(s.stops.sumOf { it.millis })), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
        for (stop in s.stops.take(MOST_STOPS)) Text(clock(stop.from) + " – " + clock(stop.to) + "  " + durationText(stop.millis), style = MaterialTheme.typography.bodyMedium)
        if (s.stops.size > MOST_STOPS) Text("…")
    }
}

/** [millis] as people say how long something took: 45 minutes, 3 hours and 5 minutes. */
@Composable
internal fun durationText(millis: Long): String {
    val minutes = (millis + 30_000) / 60_000
    return if (minutes < 60) stringResource(R.string.duration_minutes, minutes.toInt()) else stringResource(R.string.duration_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
}

/**
 * [track] played again over the map: a mark goes where the user went, as fast
 * as chosen, or where the slider is put; the panel says when that was, how far
 * along, how high and how fast.
 */
@Composable
internal fun ReplayPanel(mapView: MapView, styleLoads: Int, track: RecordedTrack, modifier: Modifier = Modifier, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val line = remember(track) { TrackTimeline(track) }
    var at by remember(track) { mutableLongStateOf(0L) }
    var playing by remember(track) { mutableStateOf(true) }
    var rate by remember(track) { mutableIntStateOf(RATES.firstOrNull { line.length / it <= 60_000 } ?: RATES.last()) }
    val now: Moment = remember(line, at) { line.moment(at) }
    val margin = with(LocalDensity.current) { 64.dp.roundToPx() }
    LaunchedEffect(track) {
        val spots = track.parts.flatten()
        val (west, east) = spots.minOf { it.longitude } to spots.maxOf { it.longitude }
        val (south, north) = spots.minOf { it.latitude } to spots.maxOf { it.latitude }
        if (north - south + east - west > 1e-6) mapView.awaitMap().animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(north, east, south, west), margin))
    }
    LaunchedEffect(playing, rate, line) {
        while (playing) {
            delay(FRAME_MS)
            at = (at + FRAME_MS * rate).coerceAtMost(line.length)
            if (at >= line.length) playing = false
        }
    }
    LaunchedEffect(now, styleLoads) {
        val map = mapView.awaitMap()
        map.style?.getSourceAs<GeoJsonSource>(PROFILE_MARK)?.setGeoJson(profileMark(now.spot.longitude to now.spot.latitude))
        val place = LatLng(now.spot.latitude, now.spot.longitude)
        // Zoomed in by the user, the map goes along once the mark leaves it.
        if (playing && at > 0 && !map.projection.visibleRegion.latLngBounds.contains(place)) map.moveCamera(CameraUpdateFactory.newLatLng(place))
    }
    DisposableEffect(mapView) {
        onDispose { mapView.getMapAsync { it.style?.getSourceAs<GeoJsonSource>(PROFILE_MARK)?.setGeoJson(profileMark(null)) } }
    }
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp, modifier = modifier.widthIn(max = 560.dp),
    ) {
        Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    if (!playing && at >= line.length) at = 0
                    playing = !playing
                }) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(if (playing) R.string.replay_pause else R.string.replay_play)) }
                val described = stringResource(R.string.replay_slider)
                Slider(
                    if (line.length == 0L) 0f else at.toFloat() / line.length,
                    { playing = false; at = (it * line.length).toLong() },
                    Modifier.weight(1f).semantics { contentDescription = described },
                )
                val faster = stringResource(R.string.replay_rate, rate)
                TextButton(onClick = { rate = RATES[(RATES.indexOf(rate) + 1) % RATES.size] }, Modifier.semantics { contentDescription = faster }) { Text("×$rate") }
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
            }
            val clock = remember(now) { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").format(Instant.ofEpochMilli(now.spot.time!!).atZone(ZoneId.systemDefault())) }
            Text(
                listOfNotNull(clock, distanceText(now.metres), now.spot.height?.let { "%.0f m".format(Locale.ROOT, it) }, now.speed?.let { "%.1f km/h".format(Locale.ROOT, it * 3.6) }).joinToString(" · "),
                Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}

private const val MOST_STOPS = 20
private const val FRAME_MS = 50L

// Ten, sixty or three hundred times as fast as it was walked.
private val RATES = listOf(10, 60, 300)
