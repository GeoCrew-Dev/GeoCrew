package org.geocrew.android

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.tracks.LineWalk
import org.geocrew.core.project.tracks.WalkEvent
import org.geocrew.core.project.tracks.WalkPlace
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/** A line to walk along on the map of [project], longitude and latitude: its [parts] in the order they are walked. */
internal data class LineToWalk(val project: String, val name: String, val parts: List<List<Xy>>) {
    fun reversed() = copy(parts = parts.reversed().map { it.reversed() })
}

/** The parts of a line feature; null for what is no line. */
internal fun linePartsOf(feature: JsonObject?): List<List<Xy>>? {
    val geometry = feature?.get("geometry") as? JsonObject ?: return null
    val coordinates = geometry["coordinates"] as? JsonArray ?: return null
    fun line(a: JsonArray) = a.mapNotNull { p -> (p as? JsonArray)?.let { Xy((it.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null, (it.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null) } }
    val parts = when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "LineString" -> listOf(line(coordinates))
        "MultiLineString" -> coordinates.mapNotNull { (it as? JsonArray)?.let(::line) }
        else -> return null
    }
    return parts.filter { it.size > 1 }.ifEmpty { null }
}

/**
 * Leads the user along a line ([LineWalk]) for as long as the app runs,
 * whichever page shows: with the screen off too, while a track records (its
 * service is what lets positions come then). Straying is told by the phone
 * buzzing, with a notification, and by voice ([WalkTeller]).
 */
internal class LineWalker(private val context: Context, private val settings: AppSettings) {
    var line by mutableStateOf<LineToWalk?>(null)
        private set
    var place by mutableStateOf<WalkPlace?>(null)
        private set

    /** The position [place] is of. */
    var at by mutableStateOf<Location?>(null)
        private set

    /** How what is to be told is told; a walk through the app listens here. */
    var teller: Teller = WalkTeller(context)

    private var walk: LineWalk? = null
    private var end: (() -> Unit)? = null

    fun start(new: LineToWalk) {
        end?.invoke()
        line = new
        begin(new)
        end = listenToPositions(context, EVERY_MS, context.mainExecutor, ::moved)
        lastLocation(context, 10_000)?.let(::moved)
    }

    /** From its other end. */
    fun turnRound() {
        val new = line?.reversed() ?: return
        line = new
        begin(new)
        at?.let(::moved)
    }

    fun stop() {
        end?.invoke()
        end = null
        line = null
        walk = null
        place = null
        at = null
        teller.quiet()
    }

    private fun begin(new: LineToWalk) {
        walk = LineWalk(new.parts, settings.walkLimit.toDouble())
        place = null
        teller.quiet()
    }

    private fun moved(now: Location) {
        val (where, event) = walk?.move(Xy(now.longitude, now.latitude), if (now.hasAccuracy()) now.accuracy.toDouble() else null, SystemClock.elapsedRealtime()) ?: return
        at = now
        place = where
        if (event != null) teller.tell(event, words(context, where, event), aloud = settings.walkAloud)
    }

    /** Tells the user, who may not be looking. */
    interface Teller {
        fun tell(event: WalkEvent, words: String, aloud: Boolean)

        fun quiet()
    }

    private companion object {
        const val EVERY_MS = 2_000L
    }
}

/** What [event] at [place] is in words, to be read or heard. */
internal fun words(context: Context, place: WalkPlace, event: WalkEvent): String = when (event) {
    WalkEvent.STRAYED, WalkEvent.STILL_AWAY -> strayedText(context, place)
    WalkEvent.BACK -> context.getString(R.string.walk_back)
    WalkEvent.ARRIVED -> context.getString(R.string.walk_arrived)
}

private fun strayedText(context: Context, place: WalkPlace): String {
    val off = Math.round(place.off).toInt()
    val wind = place.bearing?.let { context.resources.getStringArray(R.array.way_winds)[Math.floorMod(Math.round(it / 45), 8L).toInt()] }
    return if (wind == null) context.getString(R.string.walk_off, off) else context.getString(R.string.walk_off_go, off, wind)
}

/** Buzzes with a notification, which needs no leave to vibrate and works with the screen off; and says it aloud, or beeps where the phone has no voice for the app's language. */
private class WalkTeller(private val context: Context) : LineWalker.Teller {
    private var voice: TextToSpeech? = null

    // Null until the phone has said whether it can speak.
    private var speaks: Boolean? = null
    private var waiting: String? = null

    override fun tell(event: WalkEvent, words: String, aloud: Boolean) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (event == WalkEvent.BACK) notifications?.cancel(NOTIFICATION) else buzz(notifications, words)
        if (aloud) say(words)
    }

    override fun quiet() {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION)
        voice?.shutdown()
        voice = null
        speaks = null
        waiting = null
    }

    private fun buzz(notifications: NotificationManager?, words: String) {
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.walk_channel), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 250, 500, 250, 500)
            // The voice says what it is.
            setSound(null, null)
        }
        notifications?.createNotificationChannel(channel)
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { PendingIntent.getActivity(context, 3, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        // Taken away first: one that is only changed does not buzz again on every phone.
        notifications?.cancel(NOTIFICATION)
        notifications?.notify(
            NOTIFICATION,
            Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_track).setContentTitle(words).setContentIntent(open).setAutoCancel(true).setCategory(Notification.CATEGORY_NAVIGATION).build(),
        )
    }

    private fun say(words: String) {
        val v = voice
        when {
            v == null -> {
                waiting = words
                voice = TextToSpeech(context) { status -> context.mainExecutor.execute { ready(status == TextToSpeech.SUCCESS) } }
            }
            speaks == null -> waiting = words
            speaks == true -> v.speak(words, TextToSpeech.QUEUE_FLUSH, null, "walk")
            else -> beep()
        }
    }

    private fun ready(started: Boolean) {
        val v = voice ?: return
        v.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        speaks = started && v.setLanguage(if (AppLanguage.speaking(context) == "zh") Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH) >= TextToSpeech.LANG_AVAILABLE
        waiting?.let(::say)
        waiting = null
    }

    private fun beep() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, ToneGenerator.MAX_VOLUME)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, BEEP_MS)
            context.mainThreadHandler().postDelayed(tone::release, BEEP_MS + 200L)
        }
    }

    private fun Context.mainThreadHandler() = android.os.Handler(mainLooper)

    companion object {
        const val CHANNEL = "walk"
        private const val NOTIFICATION = 7
        private const val BEEP_MS = 600
    }
}

/** How [line] is to be walked, asked before setting off: from which end, and how far off is too far. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WalkDialog(line: LineToWalk, settings: AppSettings, onStart: (LineToWalk) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var backwards by rememberSaveable { mutableStateOf(false) }
    val length = remember(line) { LineWalk(line.parts, 0.0).total }
    // How far it is to either end, to tell which is which.
    val ends = remember(line) {
        lastLocation(context, 600_000)?.let { l -> listOf(line.parts.first().first(), line.parts.last().last()).map { org.geocrew.core.project.Geodesic.distance(Xy(l.longitude, l.latitude), it) } }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { TitleWithHelp(stringResource(R.string.walk_title, line.name), Help.WALK) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.walk_length, distanceText(length)))
                Text(stringResource(R.string.walk_from), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!backwards, onClick = { backwards = false }, label = { Text(endText(R.string.walk_from_start, ends?.get(0))) })
                    FilterChip(backwards, onClick = { backwards = true }, label = { Text(endText(R.string.walk_from_end, ends?.get(1))) })
                }
                Text(stringResource(R.string.walk_limit), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (metres in WALK_LIMITS) FilterChip(settings.walkLimit == metres, onClick = { settings.changeWalkLimit(metres) }, label = { Text(stringResource(R.string.walk_metres, metres)) })
                }
                Text(stringResource(R.string.walk_locked), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = { onStart(if (backwards) line.reversed() else line) }) { Text(stringResource(R.string.walk_start)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun endText(text: Int, away: Double?): String = if (away == null) stringResource(text) else stringResource(R.string.walk_end_away, stringResource(text), distanceText(away))

/** How the walk goes: which way, how far it still is, how far one has come and how far off the line one is. */
@Composable
internal fun WalkPanel(walker: LineWalker, settings: AppSettings, heading: Float?, tracking: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val line = walker.line ?: return
    val place = walker.place
    // It buzzes by a notification: that is asked for once a walk.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(line.name) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !settings.walkAsked) {
            settings.markWalkAsked()
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // Turned on or off in the phone's settings while this shows.
    var buzzes by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            buzzes = NotificationManagerCompat.from(context).areNotificationsEnabled() && context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(WalkTeller.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
            delay(2_000)
        }
    }
    val away = place?.strayed == true
    Surface(
        shape = MaterialTheme.shapes.large, shadowElevation = 3.dp, modifier = modifier.widthIn(max = 560.dp),
        color = if (away) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (away) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        PanelRow(
            modifier = Modifier.padding(4.dp),
            icon = {
                val turn = place?.takeUnless { it.arrived }?.bearing?.let { it - (walker.at?.trueHeading(heading) ?: 0.0) }
                val shape = Modifier.padding(horizontal = 12.dp).size(32.dp)
                if (turn != null) Icon(Icons.Rounded.Navigation, null, shape.rotate(turn.toFloat())) else Icon(Icons.Rounded.Flag, null, shape)
            },
            words = {
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(
                        when {
                            place == null -> stringResource(R.string.track_waiting)
                            away -> strayedText(context, place)
                            place.arrived -> stringResource(R.string.walk_arrived)
                            else -> stringResource(R.string.walk_left, distanceText(place.left))
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (place != null) {
                        Text(
                            stringResource(R.string.walk_done, distanceText(place.along)) + " · " + (if (away) stringResource(R.string.walk_left, distanceText(place.left)) else stringResource(R.string.walk_off_now, Math.round(place.off).toInt())),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val off = walker.at?.takeIf { it.hasAccuracy() }?.accuracy
                    if (off != null && off > LineWalk.POOR) Text(stringResource(R.string.walk_poor, off.roundToInt()), style = MaterialTheme.typography.bodySmall)
                    if (!buzzes) Text(stringResource(R.string.walk_no_buzz), Modifier.clickable { openNotificationSettings(context) }.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, textDecoration = TextDecoration.Underline)
                    if (!tracking) Text(stringResource(R.string.walk_locked_short), style = MaterialTheme.typography.bodySmall)
                }
            },
            buttons = {
                IconButton(onClick = { settings.changeWalkAloud(!settings.walkAloud) }) {
                    Icon(if (settings.walkAloud) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff, stringResource(if (settings.walkAloud) R.string.walk_hush else R.string.walk_aloud))
                }
                IconButton(onClick = walker::turnRound) { Icon(Icons.Rounded.SwapHoriz, stringResource(R.string.walk_turn)) }
            },
            close = { IconButton(onClick = walker::stop) { Icon(Icons.Rounded.Close, stringResource(R.string.walk_stop)) } },
        )
    }
}

/** Draws [line] and, once strayed, the way back to it from where the phone is; again on each new style ([styleLoads]). */
@Composable
internal fun WalkLine(mapView: MapView, styleLoads: Int, line: LineToWalk?, place: WalkPlace?, at: Location?) {
    val back = place?.takeIf { it.strayed }?.let { p -> at?.let { listOf(Xy(it.longitude, it.latitude), p.place) } }
    LaunchedEffect(styleLoads, line) { mapView.awaitMap().style?.getSourceAs<GeoJsonSource>(WALK_SOURCE)?.setGeoJson(linesGeoJson(line?.parts.orEmpty())) }
    LaunchedEffect(styleLoads, back) { mapView.awaitMap().style?.getSourceAs<GeoJsonSource>(WALK_BACK)?.setGeoJson(linesGeoJson(listOfNotNull(back))) }
}

internal fun linesGeoJson(lines: List<List<Xy>>): String = buildJsonObject {
    put("type", "FeatureCollection")
    putJsonArray("features") {
        for (line in lines) addJsonObject {
            put("type", "Feature")
            putJsonObject("properties") {}
            putJsonObject("geometry") {
                put("type", "LineString")
                putJsonArray("coordinates") { for (p in line) addJsonArray { add(p.x); add(p.y) } }
            }
        }
    }
}.toString()

/** Adds the layers of [WalkLine] to [style]. */
internal fun addWalkLayers(style: Style) {
    for ((source, colour, width) in listOf(Triple(WALK_SOURCE, WALK_COLOUR, 6f), Triple(WALK_BACK, MEASURE_COLOR, 4f))) {
        style.addSource(GeoJsonSource(source))
        style.addLayer(
            LineLayer(source, source).withProperties(
                PropertyFactory.lineColor(colour), PropertyFactory.lineWidth(width), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
    }
}

/** How far off the line one has strayed, to choose from, in metres. */
internal val WALK_LIMITS = listOf(20, 30, 50, 100)

private const val WALK_SOURCE = "geocrew-walk"
private const val WALK_BACK = "geocrew-walk-back"

/** The line being walked: unlike a layer's colours, the track's and the measuring tool's. */
internal const val WALK_COLOUR = "#00c853"
