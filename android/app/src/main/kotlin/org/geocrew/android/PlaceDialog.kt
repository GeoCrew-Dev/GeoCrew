package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.CrsGuess
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.storage.Crs
import org.geocrew.storage.Workspace
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Layers of a file that do not say their CRS and look alike, as layer.look
 * gives them: a position in the middle ([x], [y]), what it may be ([guess]),
 * and some of their [shapes], each x, y, x, y, ....
 */
internal class Unplaced(val layers: List<String>, val x: Double?, val y: Double?, val guess: CrsGuess, val shapes: List<DoubleArray>)

/** An import that waits for the user to say where [groups] lie, one after the other: [places], what was said of the first of them so far; [inPlace] when the file itself is to be changed. */
internal data class Placing(val path: String, val into: String, val layers: List<String>?, val groups: List<Unplaced>, val near: Pair<Double, Double>?, val places: List<Pair<String, Boolean>> = emptyList(), val inPlace: Boolean = false) {
    /** What was said, by layer, as layer.import takes it. */
    fun byLayer(): Map<String, JsonObject> = groups.zip(places).flatMap { (group, said) -> group.layers.map { it to buildJsonObject { put("srs", said.first); put("swapped", said.second) } } }.toMap()
}

/** The layers of [output] (layer.look's) to be asked about, and about where the project's own data are. */
internal fun unplacedOf(output: JsonObject): Pair<List<Unplaced>, Pair<Double, Double>?> {
    val groups = (output["groups"] as? JsonArray).orEmpty().map { it.jsonObject }.map { g ->
        fun number(key: String) = (g[key] as? JsonPrimitive)?.doubleOrNull
        fun flag(key: String) = (g[key] as? JsonPrimitive)?.contentOrNull == "true"
        val guess = CrsGuess(
            CrsGuess.Kind.entries.firstOrNull { it.name.equals((g["kind"] as? JsonPrimitive)?.contentOrNull, ignoreCase = true) } ?: CrsGuess.Kind.UNKNOWN,
            flag("swapped"), number("zone")?.toInt() ?: 0, number("width")?.toInt() ?: 0, flag("wide"), flag("mercator_too"),
        )
        val shapes = (g["shapes"] as? JsonArray).orEmpty().map { s -> s.jsonArray.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }.toDoubleArray() }
        Unplaced(g.getValue("layers").jsonArray.map { it.jsonPrimitive.content }, number("x"), number("y"), guess, shapes)
    }
    val project = (output["project"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
    return groups to project
}

/** Where a CRS puts some shapes: their parts in degrees, those it can put on the earth, and a position in the middle of them. */
internal class Placed(val parts: List<List<Pair<Double, Double>>>, val middle: Pair<Double, Double>?)

/**
 * Asks which CRS the layers [asked] of file [name] are in, which it does not
 * say: what their numbers tell is said, what they cannot is asked for, and a
 * small map shows where it puts them before anything is imported. [step] says
 * which of how many such questions this is; [near] is where the project's
 * data are. [onPick] gets the CRS and whether the file has northings first.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaceDialog(graph: AppGraph, name: String, asked: Unplaced, step: Pair<Int, Int>, near: Pair<Double, Double>?, onPick: (srs: String, swapped: Boolean) -> Unit, onDismiss: () -> Unit) {
    val guess = asked.guess
    val saver = "${asked.layers}"
    var datum by rememberSaveable(saver) { mutableStateOf<CrsGuess.Datum?>(null) }
    var meridian by rememberSaveable(saver) { mutableStateOf<Int?>(null) }
    // One picked from all there are, or Web Mercator; it goes before what is chosen above.
    var other by rememberSaveable(saver) { mutableStateOf(if (guess.kind == CrsGuess.Kind.MERCATOR) MERCATOR else if (asked.x == null) Crs.LONGITUDE_LATITUDE else null) }
    var swapped by rememberSaveable(saver) { mutableStateOf(guess.swapped) }
    var picking by remember { mutableStateOf(false) }
    val srs = other ?: guess.srs(datum, meridian)
    // The datums lie within a hundred metres or so of each other: any of them shows the place, before one is chosen.
    // Numbers that may be Web Mercator's as well show there first when that is nearer the project's own data, or there are none:
    // the east of the country has far more of those than its far west has of old wide zones.
    val web = guess.mercatorToo && asked.x != null && run {
        val x = if (swapped) asked.y ?: asked.x else asked.x
        near == null || abs(x / METRES_A_DEGREE - near.first) < abs(guess.meridian - near.first)
    }
    val shown = srs ?: if (web) MERCATOR else guess.srs(CrsGuess.Datum.CHINA_2000, meridian)
    var placed by remember(asked) { mutableStateOf<Placed?>(null) }
    LaunchedEffect(asked, shown, swapped) { placed = shown?.let { place(graph, asked, it, swapped) } }
    val middle = placed?.middle
    AppDialog(
        onDismissRequest = onDismiss,
        side = { beside -> PlaceMap(graph, placed, near, if (beside) Modifier.fillMaxHeight() else Modifier.height(180.dp)) },
        title = { Text(stringResource(R.string.place_title, name) + if (step.second > 1) " (${step.first}/${step.second})" else "") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (step.second > 1) Text(stringResource(R.string.place_layers, asked.layers.joinToString("、")))
                if (middle != null) {
                    Text(stringResource(R.string.place_at, placeText(middle)), style = MaterialTheme.typography.titleSmall)
                    val away = near?.let { Geodesic.distance(Xy(it.first, it.second), Xy(middle.first, middle.second)) }
                    if (away != null && away > AWAY) Text(stringResource(R.string.place_away, String.format(Locale.ROOT, "%.0f km", away / 1000)), color = if (away > FAR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (shown != null && placed != null) {
                    Text(stringResource(R.string.place_nowhere), color = MaterialTheme.colorScheme.error)
                }
                Text(told(asked))
                if (guess.swapped) FilterChip(selected = swapped, onClick = { swapped = !swapped }, label = { Text(stringResource(R.string.place_swapped)) })
                if (guess.kind == CrsGuess.Kind.UNZONED) {
                    Text(stringResource(R.string.place_meridian), style = MaterialTheme.typography.labelLarge)
                    val all = guess.meridians(datum, near?.first)
                    var every by rememberSaveable(saver) { mutableStateOf(near == null) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in if (every) all.sorted() else all.take(NEAREST).sorted()) {
                            FilterChip(selected = other == null && meridian == m, onClick = { other = null; meridian = m }, label = { Text("$m°E") })
                        }
                        if (!every) TextButton(onClick = { every = true }) { Text(stringResource(R.string.place_all_meridians)) }
                    }
                }
                if (guess.datums.isNotEmpty()) {
                    Text(stringResource(R.string.place_datum), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (d in guess.datums) {
                            FilterChip(
                                selected = other == null && datum == d,
                                onClick = {
                                    other = null
                                    datum = d
                                    // UTM's zones are not every three degrees.
                                    if (meridian != null && meridian !in guess.meridians(d, null)) meridian = null
                                },
                                label = { Text(stringResource(datumName(d, guess.kind))) },
                            )
                        }
                        if (guess.mercatorToo) FilterChip(selected = other == MERCATOR, onClick = { other = MERCATOR }, label = { Text(stringResource(R.string.place_web)) })
                    }
                    Text(stringResource(R.string.place_datum_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                other?.takeIf { it != MERCATOR || guess.datums.isEmpty() }?.let { CrsField(graph, it, onPick = { srs -> other = srs }, near = near) }
                    ?: TextButton(onClick = { picking = true }) { Text(stringResource(R.string.place_other)) }
            }
        },
        confirmButton = {
            // One that puts it nowhere would come in and never show.
            TextButton(onClick = { srs?.let { onPick(it, swapped) } }, enabled = srs != null && placed != null && (middle != null || asked.x == null)) {
                Text(stringResource(if (step.first < step.second) R.string.place_next else R.string.import_go))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (picking) {
        CrsPickerDialog(
            graph, current = other, near = near,
            onPick = {
                picking = false
                graph.settings.usedCrs(it)
                other = it
            },
            onDismiss = { picking = false },
        )
    }
}

/** What the numbers of [asked] tell, said. */
@Composable
private fun told(asked: Unplaced): String {
    val guess = asked.guess
    val x = asked.x ?: return stringResource(R.string.place_empty)
    val y = asked.y ?: return stringResource(R.string.place_empty)
    val easting = plainNumber(Math.round(if (guess.swapped) y else x).toDouble())
    return when (guess.kind) {
        CrsGuess.Kind.DEGREES -> stringResource(R.string.place_degrees)
        CrsGuess.Kind.ZONED -> stringResource(if (guess.mercatorToo) R.string.place_zoned_or_web else R.string.place_zoned, easting, guess.zone, guess.width, guess.meridian)
        CrsGuess.Kind.UNZONED -> stringResource(R.string.place_unzoned, easting)
        CrsGuess.Kind.MERCATOR -> stringResource(R.string.place_mercator)
        CrsGuess.Kind.UNKNOWN -> stringResource(R.string.place_unknown, plainNumber(Math.round(x * 100) / 100.0), plainNumber(Math.round(y * 100) / 100.0))
    }
}

private fun datumName(datum: CrsGuess.Datum, kind: CrsGuess.Kind): Int = when (datum) {
    CrsGuess.Datum.CHINA_2000 -> R.string.place_china_2000
    CrsGuess.Datum.XIAN_80 -> R.string.place_xian_80
    CrsGuess.Datum.BEIJING_54 -> R.string.place_beijing_54
    CrsGuess.Datum.WGS_84 -> if (kind == CrsGuess.Kind.UNZONED) R.string.place_utm else R.string.place_wgs_84
}

/** (longitude, latitude) as people read a place out: 108.9400°E 34.2600°N. */
internal fun placeText(at: Pair<Double, Double>): String =
    String.format(Locale.ROOT, "%.4f°%s %.4f°%s", abs(at.first), if (at.first < 0) "W" else "E", abs(at.second), if (at.second < 0) "S" else "N")

/** Where [srs] puts what is [asked] about. */
private suspend fun place(graph: AppGraph, asked: Unplaced, srs: String, swapped: Boolean): Placed {
    val all = asked.shapes + listOf(doubleArrayOf(asked.x ?: Double.NaN, asked.y ?: Double.NaN))
    val sound = all.map { s -> if (s.all { it.isFinite() }) s else doubleArrayOf() }
    val params = buildJsonObject {
        put("from", srs)
        put("to", Crs.LONGITUDE_LATITUDE)
        putJsonArray("xy") { for (s in sound) for (i in 0 until s.size / 2) { add(if (swapped) s[2 * i + 1] else s[2 * i]); add(if (swapped) s[2 * i] else s[2 * i + 1]) } }
    }
    val moved = ((graph.invoke(Workspace.CRS_TRANSFORM, params) as? Outcome.Done)?.output as? JsonObject)?.get("xy") as? JsonArray
    return placedOf(moved.orEmpty().map { (it as? JsonPrimitive)?.doubleOrNull }, sound.map { it.size / 2 })
}

/** [xy], x and y in turn, as parts of [sizes] positions, the last of which is the one in the middle; without positions nowhere on the earth. */
internal fun placedOf(xy: List<Double?>, sizes: List<Int>): Placed {
    var next = 0
    val parts = sizes.map { size ->
        List(size) { i -> xy.getOrNull(2 * (next + i)) to xy.getOrNull(2 * (next + i) + 1) }.also { next += size }
            .mapNotNull { (x, y) -> if (x != null && y != null && x in -180.0..180.0 && y in -90.0..90.0) x to y else null }
    }
    return Placed(parts.dropLast(1).filter { it.isNotEmpty() }, parts.lastOrNull()?.firstOrNull())
}

/** The box round what most of [placed] is in: a few parts that strayed are left out of it. West, south, east, north; null for nothing. */
internal fun Placed.box(): List<Double>? {
    val firsts = parts.map { it.first() }
    if (firsts.isEmpty()) return null
    fun most(values: List<Double>) = values.sorted().let { it[it.size / 20] to it[it.size - 1 - it.size / 20] }
    val (west, east) = most(firsts.map { it.first })
    val (south, north) = most(firsts.map { it.second })
    return listOf(west, south, east, north)
}

/** A small map of [placed] over Tianditu's map, with a mark at [near]; it is not moved by hand, as what it is on scrolls, but nearer and farther by buttons. */
@Composable
private fun PlaceMap(graph: AppGraph, placed: Placed?, near: Pair<Double, Double>?, modifier: Modifier) {
    val mapView = rememberMapView(graph.settings.mapCacheMb)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    var loaded by remember { mutableIntStateOf(0) }
    val key = remember { TiandituKey.read(context) }
    LaunchedEffect(mapView) {
        val map = mapView.awaitMap()
        map.uiSettings.setAllGesturesEnabled(false)
        map.uiSettings.isLogoEnabled = false
        map.uiSettings.isAttributionEnabled = false
        map.setStyle(Style.Builder().fromJson(MapStyles.BLANK)) { style ->
            if (key != null) for (layer in listOf(MapStyles.Tianditu.VECTOR.base, MapStyles.Tianditu.VECTOR.labels)) {
                val base = MapStyles.tianditu(layer, key)
                style.addSource(sourceOf(base))
                for ((_, make, _) in baseLayers(base, 1f)) style.addLayer(make())
            }
            style.addSource(GeoJsonSource(SOURCE))
            style.addLayer(LineLayer("$SOURCE-lines", SOURCE).withProperties(PropertyFactory.lineColor(PLACED_COLOR), PropertyFactory.lineWidth(2f)))
            style.addLayer(
                CircleLayer("$SOURCE-points", SOURCE).withProperties(PropertyFactory.circleColor(Expression.get("color")), PropertyFactory.circleRadius(4f), PropertyFactory.circleStrokeColor("#ffffff"), PropertyFactory.circleStrokeWidth(1f))
                    .withFilter(Expression.eq(Expression.geometryType(), Expression.literal("Point"))),
            )
            loaded++
        }
    }
    LaunchedEffect(loaded, placed, near) {
        if (loaded == 0) return@LaunchedEffect
        val map = mapView.awaitMap()
        map.style?.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(placedJson(placed, near).toString())
        val (west, south, east, north) = placed?.box() ?: near?.let { (x, y) -> listOf(x, y, x, y) } ?: return@LaunchedEffect
        // Not closer than one sees the towns around.
        val margin = (24 * density).toInt()
        val at = map.getCameraForLatLngBounds(LatLngBounds.from(minOf(north + LEAST, 90.0), minOf(east + LEAST, 180.0), maxOf(south - LEAST, -90.0), maxOf(west - LEAST, -180.0)), intArrayOf(margin, margin, margin, margin)) ?: return@LaunchedEffect
        map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng((south + north) / 2, (west + east) / 2), minOf(at.zoom, CLOSEST)))
    }
    Box(modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp))) {
        val described = stringResource(R.string.place_map)
        AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize().semantics { contentDescription = described })
        if (key != null) Text(stringResource(R.string.attribution_tianditu), Modifier.align(Alignment.BottomStart).padding(4.dp), style = MaterialTheme.typography.labelSmall, color = Color.DarkGray)
        Column(Modifier.align(Alignment.CenterEnd).padding(4.dp)) {
            FilledTonalIconButton(onClick = { scope.launch { mapView.awaitMap().animateCamera(CameraUpdateFactory.zoomIn()) } }) { Icon(Icons.Rounded.ZoomIn, stringResource(R.string.place_closer)) }
            FilledTonalIconButton(onClick = { scope.launch { mapView.awaitMap().animateCamera(CameraUpdateFactory.zoomOut()) } }) { Icon(Icons.Rounded.ZoomOut, stringResource(R.string.place_farther)) }
        }
    }
}

private fun placedJson(placed: Placed?, near: Pair<Double, Double>?): JsonObject = buildJsonObject {
    put("type", "FeatureCollection")
    putJsonArray("features") {
        fun one(type: String, color: String, at: List<Pair<Double, Double>>) = addJsonObject {
            put("type", "Feature")
            putJsonObject("properties") { put("color", color) }
            putJsonObject("geometry") {
                put("type", type)
                putJsonArray("coordinates") { if (type == "Point") { add(at[0].first); add(at[0].second) } else for ((x, y) in at) addJsonArray { add(x); add(y) } }
            }
        }
        near?.let { one("Point", PROJECT_COLOR, listOf(it)) }
        for (p in placed?.parts.orEmpty()) one(if (p.size == 1) "Point" else "LineString", PLACED_COLOR, p)
    }
}

private const val MERCATOR = "EPSG:3857"
private const val SOURCE = "placed"
private const val PLACED_COLOR = "#e53935"
private const val PROJECT_COLOR = "#1e88e5"

// So many central meridians are shown, those nearest to the project's data.
private const val NEAREST = 4

// Less than this from the project's data is as good as with them; more than this is most likely the wrong place.
private const val AWAY = 50_000.0
private const val FAR = 500_000.0
private const val CLOSEST = 12.0
private const val LEAST = 0.001

// How far a degree of longitude is in Web Mercator, everywhere.
private const val METRES_A_DEGREE = 111_319.49079327358
