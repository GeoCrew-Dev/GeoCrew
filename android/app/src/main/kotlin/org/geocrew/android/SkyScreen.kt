package org.geocrew.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.sky.GridNorth
import org.geocrew.core.project.sky.Magnetism
import org.geocrew.core.project.sky.Sun

/**
 * When the sun rises and sets and where it stands, and how far the compass'
 * north and a sheet's lie from true north (from the map menu): where the
 * phone is, or in the middle of the map ([near]), on the day chosen.
 * Nothing is recorded.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SkyScreen(near: Pair<Double, Double>?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val phone by rememberPhonePosition(mayLocate(context))
    val last = remember { lastLocation(context, 3_600_000) }
    val mine = (phone ?: last)?.let { it.longitude to it.latitude }
    // Null until the user says: where the phone is when it knows, else what the map shows.
    var onMap by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val zone = ZoneId.systemDefault()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            now = System.currentTimeMillis()
        }
    }
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    // How many days from today, and the minute of the day looked at: null for now.
    var ahead by rememberSaveable { mutableIntStateOf(0) }
    var minute by rememberSaveable { mutableStateOf<Int?>(null) }
    var wide by rememberSaveable { mutableIntStateOf(3) }
    val date = today.plusDays(ahead.toLong())
    val byMap = onMap ?: (mine == null)
    val at = if (byMap) near else mine

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.sky_title)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = { HelpButton(Help.SUN) },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !byMap, onClick = { onMap = false }, label = { Text(stringResource(R.string.my_position)) })
                        FilterChip(selected = byMap, enabled = near != null, onClick = { onMap = true }, label = { Text(stringResource(R.string.sky_map_middle)) })
                    }
                    if (at == null) {
                        Text(if (byMap) stringResource(R.string.sky_no_place) else noFixReason(context), style = MaterialTheme.typography.bodyLarge)
                        return@Column
                    }
                    val (longitude, latitude) = at
                    Text(placeText(longitude, latitude), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { ahead-- }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.sky_day_before)) }
                        Text(dayText(date, LocalConfiguration.current.locales[0]), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { ahead++ }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.sky_day_after)) }
                        if (ahead != 0) TextButton(onClick = { ahead = 0 }) { Text(stringResource(R.string.sky_today)) }
                    }
                    val day = remember(longitude, latitude, date, zone) { Sun.day(longitude, latitude, date, zone) }
                    SunTimes(day, zone, date, Instant.ofEpochMilli(now).takeIf { ahead == 0 })
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    // On another day than today it is the same time of the day.
                    val clock = Instant.ofEpochMilli(now).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
                    val looked = minute ?: clock
                    val time = date.atStartOfDay(zone).withHour(looked / 60).withMinute(looked % 60).toInstant()
                    SunNow(Sun.at(longitude, latitude, time), day, time, zone)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val said = stringResource(R.string.sky_time)
                        Slider(value = looked.toFloat(), onValueChange = { minute = (it / 5).roundToInt() * 5 }, valueRange = 0f..1435f, modifier = Modifier.weight(1f).semantics { contentDescription = said })
                        if (minute != null) TextButton(onClick = { minute = null }) { Text(stringResource(R.string.sky_now)) }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Norths(longitude, latitude, time.toEpochMilli(), wide, onWide = { wide = it })
                }
            }
        }
    }
}

/** When it gets light, the sun rises, stands highest and sets, and it is dark; on today ([now] given) how long the light lasts still. */
@Composable
private fun SunTimes(day: Sun.Day, zone: ZoneId, date: LocalDate, now: Instant?) {
    day.always?.let { Text(stringResource(if (it) R.string.sky_never_sets else R.string.sky_never_rises), style = MaterialTheme.typography.titleSmall) }
    val set = day.set
    if (now != null && set != null && now < set && (day.rise == null || now > day.rise)) {
        Text(stringResource(R.string.sky_left, lengthText(Duration.between(now, set))), style = MaterialTheme.typography.titleSmall)
    }
    @Composable
    fun line(label: Int, at: Instant?, more: String? = null) {
        if (at == null) return
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(label), Modifier.weight(1f))
            Text(clockText(at, zone, date) + more?.let { "  $it" }.orEmpty())
        }
    }
    line(R.string.sky_dawn, day.dawn)
    line(R.string.sky_rise, day.rise, day.riseAzimuth?.let { turnText(it) })
    line(R.string.sky_noon, day.noon, stringResource(R.string.sky_high, day.noonAltitude.roundToInt()))
    line(R.string.sky_set, day.set, day.setAzimuth?.let { turnText(it) })
    line(R.string.sky_dusk, day.dusk)
    Text(stringResource(R.string.sky_level), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Where the sun stands at [time], in words and on a dial with north up; the lines on it go to where it rises and sets. */
@Composable
private fun SunNow(sun: Sun.Place, day: Sun.Day, time: Instant, zone: ZoneId) {
    val clock = clockText(time, zone, time.atZone(zone).toLocalDate())
    val text = if (sun.altitude < 0) stringResource(R.string.sky_sun_down, clock) else stringResource(R.string.sky_sun_at, clock, turnText(sun.azimuth), sun.altitude.roundToInt())
    Text(text, style = MaterialTheme.typography.titleSmall)
    val measurer = rememberTextMeasurer()
    val names = stringArrayResource(R.array.way_winds)
    val line = MaterialTheme.colorScheme.outline
    val ink = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurface)
    val warm = MaterialTheme.colorScheme.primary
    val described = stringResource(R.string.sky_dial)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(180.dp).semantics { contentDescription = described }) {
            val ring = size.minDimension / 2 - 22.dp.toPx()
            fun spot(azimuth: Double, far: Float) = center + Offset((sin(Math.toRadians(azimuth)) * far).toFloat(), (-cos(Math.toRadians(azimuth)) * far).toFloat())
            drawCircle(line, ring, style = Stroke(1.dp.toPx()))
            for (i in 0 until 8) {
                val from = spot(i * 45.0, ring - if (i % 2 == 0) 8.dp.toPx() else 4.dp.toPx())
                drawLine(line, from, spot(i * 45.0, ring), 1.dp.toPx())
                if (i % 2 == 0) {
                    val word = measurer.measure(names[i], ink)
                    drawText(word, topLeft = spot(i * 45.0, ring + 11.dp.toPx()) - Offset(word.size.width / 2f, word.size.height / 2f))
                }
            }
            for (azimuth in listOfNotNull(day.riseAzimuth, day.setAzimuth)) drawLine(warm.copy(alpha = 0.5f), center, spot(azimuth, ring), 2.dp.toPx(), StrokeCap.Round)
            // On the ring when it is on the level, in the middle when it is overhead.
            if (sun.altitude >= 0) drawCircle(warm, 8.dp.toPx(), spot(sun.azimuth, ring * (1 - sun.altitude / 90).toFloat()))
        }
    }
}

/** How the compass' north and that of a sheet in a zone [wide] degrees wide lie from true north, and what to add to a compass' reading. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Norths(longitude: Double, latitude: Double, time: Long, wide: Int, onWide: (Int) -> Unit) {
    val declination = Magnetism.declination(longitude, latitude, time = time)
    val meridian = GridNorth.meridian(longitude, wide)
    val convergence = GridNorth.convergence(longitude, latitude, meridian.toDouble())
    Text(stringResource(R.string.sky_declination, signedText(declination)), style = MaterialTheme.typography.titleSmall)
    Text(if (level(declination)) stringResource(R.string.sky_needle_true) else stringResource(if (declination < 0) R.string.sky_needle_west else R.string.sky_needle_east, angleText(declination)))
    Text(stringResource(R.string.sky_convergence, signedText(convergence)), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
        FilterChip(selected = wide == 3, onClick = { onWide(3) }, label = { Text(stringResource(R.string.sky_zone_3)) })
        FilterChip(selected = wide == 6, onClick = { onWide(6) }, label = { Text(stringResource(R.string.sky_zone_6)) })
    }
    Text(if (level(convergence)) stringResource(R.string.sky_grid_true, meridianText(meridian)) else stringResource(if (convergence < 0) R.string.sky_grid_west else R.string.sky_grid_east, meridianText(meridian), angleText(convergence)))
    Text(stringResource(R.string.sky_reading), style = MaterialTheme.typography.titleSmall)
    Text(if (level(declination)) stringResource(R.string.sky_to_true_same) else stringResource(if (declination < 0) R.string.sky_to_true_less else R.string.sky_to_true_more, angleText(declination)))
    val both = declination - convergence
    Text(if (level(both)) stringResource(R.string.sky_to_grid_same) else stringResource(if (both < 0) R.string.sky_to_grid_less else R.string.sky_to_grid_more, angleText(both)))
    // The other way about, which is as often wanted: a line planned on the map is walked by the compass.
    if (!level(both)) {
        Text(stringResource(R.string.sky_off_grid), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(if (both < 0) R.string.sky_to_compass_more else R.string.sky_to_compass_less, angleText(both)))
    }
    Text(stringResource(R.string.sky_already), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (time >= Magnetism.until.toEpochMilli()) Text(stringResource(R.string.sky_model_old), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

/** 118° (southeast): [azimuth] and the wind it is in. */
@Composable
private fun turnText(azimuth: Double): String {
    val names = stringArrayResource(R.array.way_winds)
    return stringResource(R.string.sky_turn, azimuth.roundToInt() % 360, names[(azimuth / 45).roundToInt() % 8])
}

/** 2 h 5 min, as the language has it. */
@Composable
private fun lengthText(length: Duration): String {
    val minutes = length.toMinutes()
    return if (minutes < 60) stringResource(R.string.sky_minutes, minutes) else stringResource(R.string.sky_hours, minutes / 60, minutes % 60)
}

/** [longitude], [latitude] as people read a place out: 108.9400°E 34.2600°N. */
internal fun placeText(longitude: Double, latitude: Double): String =
    String.format(Locale.ROOT, "%.4f°%s %.4f°%s", abs(longitude), if (longitude < 0) "W" else "E", abs(latitude), if (latitude < 0) "S" else "N")

private fun meridianText(meridian: Int): String = "${abs(meridian)}°" + if (meridian < 0) "W" else "E"

// To a tenth of a degree, without its sign: finer than anyone reads a compass.
private fun angleText(degrees: Double): String = String.format(Locale.ROOT, "%.1f°", abs(degrees))

// Nothing to speak of: it would read 0.0°.
private fun level(degrees: Double): Boolean = abs(degrees) < 0.05

/** With its sign, to a hundredth of a degree, and never -0.00. */
internal fun signedText(degrees: Double): String = String.format(Locale.ROOT, "%+.2f°", Math.round(degrees * 100) / 100.0 + 0.0)

/** 07:47 by the clocks of [zone], to the nearest minute. */
internal fun clockText(at: Instant, zone: ZoneId, date: LocalDate): String {
    val there = at.plusSeconds(30).atZone(zone)
    // Half a minute before midnight is not the next day's 00:00.
    return if (there.toLocalDate() > date) "24:00" else String.format(Locale.ROOT, "%02d:%02d", there.hour, there.minute)
}

private fun dayText(date: LocalDate, locale: Locale): String =
    date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)) + " " + date.format(DateTimeFormatter.ofPattern("EEE", locale))

/** The same for the AI and others who ask: the sun and the norths at a place and a time. */
class SkyActions {
    val actions: List<Action> = listOf(
        object : Action {
            override val spec = ActionSpec(
                AT, "Sun and norths at a place",
                "At [longitude], [latitude] (WGS 84 degrees) and [time] (ISO 8601 with its offset, now when left out): where the sun is (azimuth clockwise from true north, altitude above level ground), and for that day by the phone's clocks " +
                    "when it gets light (dawn), rises, stands highest (noon), sets and it is dark (dusk), left out when it does not that day; mountains are not reckoned with. declination is how far magnetic north lies from true north, east positive (WMM2025): " +
                    "add it to a compass' reading for the true azimuth. convergence is how far the grid's north of the 3 degree zone (and with _6 of the 6 degree or UTM zone) about its meridian lies from true north, east positive: take it from the true azimuth for the grid's",
                Json.parseToJsonElement(
                    """{"type": "object", "additionalProperties": false, "required": ["longitude", "latitude"], "properties": {"longitude": {"type": "number", "minimum": -180, "maximum": 180},
                        "latitude": {"type": "number", "minimum": -90, "maximum": 90}, "time": {"type": "string"}}}""",
                ).jsonObject,
                Risk.VIEW, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement("""{"longitude": 108.94, "latitude": 34.26, "time": "2026-12-24T15:00:00+08:00"}""").jsonObject),
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                fun number(key: String) = (params.getValue(key) as JsonPrimitive).doubleOrNull ?: 0.0
                val said = (params["time"] as? JsonPrimitive)?.contentOrNull
                val time = if (said == null) Instant.now() else runCatching { java.time.OffsetDateTime.parse(said).toInstant() }.getOrNull() ?: return ActionResult.Failed(BAD_TIME, "$said is no time like 2026-12-24T15:00:00+08:00")
                return ActionResult.Done(skyAt(number("longitude"), number("latitude"), time, ZoneId.systemDefault()))
            }
        },
    )

    companion object {
        const val AT = "sky.at"
        const val BAD_TIME = "bad_time"
    }
}

/** How far a compass points from true north at [longitude], [latitude], now or at [time]; the one all of the app reckons with. */
internal fun declinationAt(longitude: Double, latitude: Double, time: Long = System.currentTimeMillis()): Float = Magnetism.declination(longitude, latitude, time = time).toFloat()

/** What [SkyActions.AT] gives. */
internal fun skyAt(longitude: Double, latitude: Double, time: Instant, zone: ZoneId): JsonObject = buildJsonObject {
    fun hundredth(v: Double) = Math.round(v * 100) / 100.0
    fun clock(at: Instant) = at.atZone(zone).toOffsetDateTime().withNano(0).toString()
    val sun = Sun.at(longitude, latitude, time)
    val day = Sun.day(longitude, latitude, time.atZone(zone).toLocalDate(), zone)
    put("time", clock(time))
    put("sun_azimuth", hundredth(sun.azimuth))
    put("sun_altitude", hundredth(sun.altitude))
    day.dawn?.let { put("dawn", clock(it)) }
    day.rise?.let { put("rise", clock(it)) }
    day.riseAzimuth?.let { put("rise_azimuth", hundredth(it)) }
    put("noon", clock(day.noon))
    put("noon_altitude", hundredth(day.noonAltitude))
    day.set?.let { put("set", clock(it)) }
    day.setAzimuth?.let { put("set_azimuth", hundredth(it)) }
    day.dusk?.let { put("dusk", clock(it)) }
    day.always?.let { put("sun_all_day", it) }
    put("declination", hundredth(Magnetism.declination(longitude, latitude, time = time.toEpochMilli())))
    for ((wide, more) in listOf(3 to "", 6 to "_6")) {
        val meridian = GridNorth.meridian(longitude, wide)
        put("meridian$more", meridian)
        put("convergence$more", hundredth(GridNorth.convergence(longitude, latitude, meridian.toDouble())))
    }
}
