package org.geocrew.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ScreenContours
import org.geocrew.storage.ContoursInView
import org.geocrew.storage.fileVersion
import org.geocrew.storage.heights
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/** Contours drawn over the map of what it shows, from one of the project's rasters of heights; no layer, and never saved. */
internal class MapContours {
    var on by mutableStateOf(false)

    /** The raster they are of now, how far apart they are in metres, and whether any are drawn: null while there are none yet, or none here. */
    var drawn by mutableStateOf<Drawn?>(null)

    /** Whether they are being worked out now. */
    var working by mutableStateOf(false)

    /** Whether they are being worked out from a big raster without a pyramid, which takes long. */
    var slow by mutableStateOf(false)

    class Drawn(val raster: String, val interval: Double, val any: Boolean)
}

/** The raster of heights contours are drawn from: of those that reach into [view] (west, south, east, north), the top one shown, else the top one hidden. */
internal fun heightsIn(rasters: List<RasterInfo>, view: List<Double>): RasterInfo? = rasters
    .filter { r -> !r.missing && heights(r.info) && r.extent?.let { (w, s, e, n) -> w < view[2] && e > view[0] && s < view[3] && n > view[1] } == true }
    // A picture in shades of grey has one band too, and is not taken for the ground while there is a raster of heights, a hidden one even.
    .partition { r -> ((r.info["bands"] as? JsonArray)?.singleOrNull() as? JsonObject)?.get("type") != JsonPrimitive("Byte") }
    .let { (ground, pictures) -> ground.ifEmpty { pictures } }
    .let { all -> all.firstOrNull { it.visible } ?: all.firstOrNull() }

/**
 * Draws the contours while they are [state]'s to draw: anew each time the map
 * comes to rest, and what was being drawn is given up as soon as it moves on.
 * Those there stay until the new ones are ready.
 */
@Composable
internal fun ContoursOfView(mapView: MapView, styleLoads: Int, state: MapContours, rasters: List<RasterInfo>) {
    val context = LocalContext.current
    val sources = rasters.filter { !it.missing && heights(it.info) }.map { Triple(it.id, it.visible, fileVersion(it.file)) }
    LaunchedEffect(styleLoads, state.on, sources) {
        val map = mapView.awaitMap()
        if (!state.on) {
            state.drawn = null
            state.working = false
            map.style?.draw(CONTOURS, EMPTY)
            return@LaunchedEffect
        }
        coroutineScope {
            var job: Job? = null
            // One at a time: GDAL cannot be stopped in the middle of a step, and several of them reading one big file would
            // hold up the whole phone. Those given up meanwhile never begin.
            val turn = Mutex()
            fun draw() {
                job?.cancel()
                job = launch {
                    delay(REST_MS) // a fling or a pinch stops for a moment in between
                    val bounds = map.box()
                    val view = listOf(bounds.longitudeWest, bounds.latitudeSouth, bounds.longitudeEast, bounds.latitudeNorth)
                    val raster = heightsIn(rasters, view)
                    state.slow = raster?.pyramid != null
                    state.working = raster != null
                    val made = raster?.let { turn.withLock { contours(it, view, map.cameraPosition.zoom, context.cacheDir) } }
                    val lines = made?.let { withContext(Dispatchers.Default) { MapShift.shown(contoursGeoJson(it)) } } ?: EMPTY
                    map.style?.getSourceAs<GeoJsonSource>(CONTOURS)?.setGeoJson(lines) // moved already
                    state.working = false
                    state.drawn = raster?.let { MapContours.Drawn(it.name, made?.interval ?: 0.0, made?.lines?.isNotEmpty() == true) }
                }
            }
            val moves = MapLibreMap.OnCameraMoveStartedListener { job?.cancel() }
            val rests = MapLibreMap.OnCameraIdleListener { draw() }
            map.addOnCameraMoveStartedListener(moves)
            map.addOnCameraIdleListener(rests)
            draw()
            try {
                awaitCancellation()
            } finally {
                map.removeOnCameraMoveStartedListener(moves)
                map.removeOnCameraIdleListener(rests)
            }
        }
    }
}

// Null where there are none, or the file cannot be read: the raster's own page says what is wrong with it.
private suspend fun contours(raster: RasterInfo, view: List<Double>, zoom: Double, folder: File): ContoursInView? = coroutineScope {
    val work = LongWork()
    // The map moved on: the work ends at its next step.
    val watch = launch {
        try {
            awaitCancellation()
        } finally {
            work.stop()
        }
    }
    try {
        runInterruptible(Dispatchers.IO) {
            LongWork.current.set(work)
            try {
                ContoursInView.of(raster.file, raster.info, view, zoom, folder)
            } finally {
                LongWork.current.remove()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } finally {
        watch.cancel()
    }
}

internal fun contoursGeoJson(contours: ContoursInView): String = buildJsonObject {
    put("type", "FeatureCollection")
    putJsonArray("features") {
        for (c in contours.lines) addJsonObject {
            put("type", "Feature")
            val major = ScreenContours.major(c.height, contours.interval)
            putJsonObject("properties") {
                put(MAJOR, if (major) 1 else 0)
                if (major) put(LABEL, BaseNames.along(CONTOUR_COLOUR, plainNumber(c.height)))
            }
            putJsonObject("geometry") {
                put("type", "LineString")
                putJsonArray("coordinates") { for (p in c.line) addJsonArray { add(p.x); add(p.y) } }
            }
        }
    }
}.toString()

/** Adds the contours' layers to [style], under the project's features. */
internal fun addContourLayers(style: Style) {
    style.addSource(GeoJsonSource(CONTOURS))
    style.addLayerBelow(
        LineLayer(CONTOURS, CONTOURS).withProperties(
            PropertyFactory.lineColor(CONTOUR_COLOUR), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineWidth(Expression.switchCase(Expression.eq(Expression.get(MAJOR), Expression.literal(1)), Expression.literal(1.8f), Expression.literal(0.8f))),
        ),
        FEATURE_FILL,
    )
    style.addLayerAbove(
        SymbolLayer("$CONTOURS-heights", CONTOURS).withProperties(
            PropertyFactory.iconImage(Expression.get(LABEL)), PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE), PropertyFactory.symbolSpacing(300f),
            PropertyFactory.iconSize(0.75f), PropertyFactory.iconKeepUpright(true), PropertyFactory.iconPadding(8f),
            // From the feature, as MapLibre draws no icon otherwise.
            PropertyFactory.iconOpacity(Expression.toNumber(Expression.get(MAJOR))),
        ).withFilter(Expression.eq(Expression.get(MAJOR), Expression.literal(1))),
        CONTOURS,
    )
}

/** Says over the map how far apart the contours are and of what, or that there are none here. */
@Composable
internal fun ContoursPanel(state: MapContours, modifier: Modifier = Modifier) {
    val drawn = state.drawn
    Surface(shape = MaterialTheme.shapes.large, shadowElevation = 3.dp, modifier = modifier.widthIn(max = 420.dp)) {
        PanelRow(
            modifier = Modifier.padding(4.dp),
            icon = { Icon(Icons.Rounded.Terrain, null, Modifier.padding(horizontal = 12.dp)) },
            words = {
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(
                        when {
                            drawn == null -> stringResource(if (state.working) R.string.contours_working else R.string.contours_none)
                            !drawn.any -> stringResource(R.string.contours_flat)
                            else -> stringResource(R.string.contours_interval, plainNumber(drawn.interval))
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (drawn != null) Text(drawn.raster, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    // What is new on the screen stays empty until they are ready: it is not flat there.
                    if (drawn != null && state.working) Text(stringResource(R.string.contours_working), style = MaterialTheme.typography.bodySmall)
                    if (state.working && state.slow) Text(stringResource(R.string.contours_slow, stringResource(R.string.pyramid_item)), style = MaterialTheme.typography.bodySmall)
                }
            },
            buttons = {},
            close = { IconButton(onClick = { state.on = false }) { Icon(Icons.Rounded.Close, stringResource(R.string.contours_off)) } },
        )
    }
}

private const val CONTOURS = "geocrew-contours"
private const val MAJOR = "major"
private const val LABEL = "label"
internal const val CONTOUR_COLOUR = "#8d4a1c"
private const val EMPTY = """{"type": "FeatureCollection", "features": []}"""
private const val REST_MS = 250L
