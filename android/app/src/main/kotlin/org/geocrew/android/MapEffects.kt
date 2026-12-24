package org.geocrew.android

import android.graphics.RectF
import android.hardware.GeomagneticField
import android.location.Location
import android.view.Gravity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.MapSource
import org.geocrew.storage.RasterActions
import org.geocrew.storage.fileVersion
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/** The map on the screen: its style as loaded, and where it looks. */
internal class ShownMap {
    /** How many times a style has been loaded: what is drawn on the map is drawn again on a new one. */
    var styleLoads by mutableIntStateOf(0)

    /** Whether the map has been drawn in full, so that a picture of it is worth keeping. */
    var drawn by mutableStateOf(false)

    /** Where the map looks, as it settles: the Gauss-Kruger zone of a new layer follows it. */
    var center by mutableStateOf<LatLng?>(null)

    /** The zoom the heading cone is drawn for, in quarter steps, so it keeps its size on screen. */
    var coneZoom by mutableStateOf(0.0)

    /** The map's zoom, rounded down: layers may show only from a zoom on. */
    var wholeZoom by mutableIntStateOf(0)
}

/**
 * Sets the map up once: its place, its style,
 * what a tap does (a vertex while drawing, a point while measuring, else the
 * feature there, [onFeature]), the compass; and keeps where it was for the next visit.
 */
@Composable
internal fun MapSetup(
    graph: AppGraph,
    project: String,
    mapView: MapView,
    shown: ShownMap,
    data: MapProject,
    adding: PlacingState,
    draw: DrawingState,
    measuring: MeasuringState,
    snapFeatures: () -> Map<String, JsonObject>,
    onFeature: (layer: String, fid: Long) -> Unit,
) {
    val density = LocalDensity.current.density
    // The basemap, then the points and their names on top.
    LaunchedEffect(mapView) {
        val map = mapView.awaitMap()
        map.uiSettings.isLogoEnabled = false // MapLibre's licence does not ask for it; we credit the data ourselves
        map.uiSettings.isAttributionEnabled = false
        map.cameraPosition = graph.cameras[project] ?: CameraPosition.Builder().target(LatLng(35.0, 105.0)).zoom(3.5).build()
        map.addOnMapClickListener { point ->
            if (adding.placing) return@addOnMapClickListener false
            // While drawing, a tap on a vertex picks it (or puts it down), a tap on the middle of a side puts a vertex
            // in there, picked; elsewhere a tap puts the pick down, or with none picked adds a vertex at the end.
            draw.drawing?.let { d ->
                if (d.moving) return@addOnMapClickListener true
                val at = map.projection.toScreenLocation(point)
                fun away(p: LatLng) = map.projection.toScreenLocation(p).let { s -> hypot(s.x - at.x, s.y - at.y) }
                val reach = 24 * density
                val vertex = d.vertices.indices.minByOrNull { away(d.vertices[it]) }?.takeIf { away(d.vertices[it]) <= reach }
                val middle = d.middles().minByOrNull { away(it.second) }?.takeIf { away(it.second) <= reach }
                val toVertex = vertex?.let { away(d.vertices[it]) } ?: Float.MAX_VALUE
                val toMiddle = middle?.let { away(it.second) } ?: Float.MAX_VALUE
                draw.tap(vertex.takeIf { toVertex <= toMiddle }, middle) {
                    (if (graph.settings.snapping) snap(map, at, d, snapFeatures(), data.reshapedId(d), graph.settings.snapReach * density, data.snapLayers(point.wrap())) else null) ?: point.wrap()
                }
                return@addOnMapClickListener true
            }
            // While measuring, a tap adds a point to the measurement.
            if (measuring.mode != null) {
                measuring.tap(point.wrap())
                return@addOnMapClickListener true
            }
            val at = map.projection.toScreenLocation(point)
            val reach = 24 * density
            val near = RectF(at.x - reach, at.y - reach, at.x + reach, at.y + reach)
            // From the top down, and nothing under a raster that hides it: what is picked is what is seen.
            val here = point.wrap()
            val hit = data.stack.seen(data.rasters, here.longitude, here.latitude).firstNotNullOfOrNull { band ->
                map.queryRenderedFeatures(near, bandId(POINT_SOURCE, band)).firstOrNull()
                    ?: map.queryRenderedFeatures(near, bandId(FEATURE_LINE, band), bandId(FEATURE_DASHES, band)).firstOrNull()
                    ?: map.queryRenderedFeatures(at, bandId(FEATURE_FILL, band)).firstOrNull()
            }
            // Ids name the layer and the feature: points of every layer share the source.
            val id = hit?.id() ?: return@addOnMapClickListener false
            namedOnMap(id, data.layers)?.let { (layer, fid) -> layer.name()?.let { onFeature(it, fid) } }
            true
        }
        map.addOnCameraIdleListener { shown.center = map.cameraPosition.target?.wrap() }
        map.addOnCameraMoveListener {
            shown.coneZoom = Math.round(map.cameraPosition.zoom * 4) / 4.0
            shown.wholeZoom = map.cameraPosition.zoom.toInt()
        }
        // Line names turn with the map; when it has turned far enough to put one upside down, it is turned round.
        var labelBearing = 0L
        map.addOnCameraMoveListener {
            val bearing = Math.round(map.cameraPosition.bearing)
            if (bearing == labelBearing) return@addOnCameraMoveListener
            labelBearing = bearing
            for (id in data.stack.ids(*MapLabels.ZOOMS.map { labelLayer("$SHAPE_LABELS-line", it) }.toTypedArray())) map.style?.getLayer(id)?.setProperties(PropertyFactory.iconRotate(MapLabels.upright(bearing.toDouble())))
        }
        shown.coneZoom = Math.round(map.cameraPosition.zoom * 4) / 4.0
        shown.wholeZoom = map.cameraPosition.zoom.toInt()
        // A picture for the home screen only once the map has been drawn in full.
        mapView.addOnDidBecomeIdleListener { shown.drawn = true }
        // While a point is being placed, where the crosshair is.
        map.addOnCameraMoveListener { if (adding.placing || draw.drawing != null) draw.center = map.cameraPosition.target?.wrap() }
        map.setStyle(Style.Builder().fromJson(MapStyles.BLANK)) { style ->
            addMapLayers(style, map.cameraPosition.bearing)
            shown.styleLoads++
        }
    }

    // The compass, when the map is turned, stands over the menu button, clear of
    // the system bars and the camera in either orientation.
    val insets = WindowInsets.safeDrawing
    val insetStart = insets.getLeft(LocalDensity.current, LocalLayoutDirection.current)
    val insetBottom = insets.getBottom(LocalDensity.current)
    LaunchedEffect(insetStart, insetBottom) {
        val map = mapView.awaitMap()
        map.uiSettings.compassGravity = Gravity.BOTTOM or Gravity.START
        map.uiSettings.setCompassMargins(insetStart + (24 * density).toInt(), 0, 0, insetBottom + (96 * density).toInt())
    }

    // Where the map was is kept for the next visit.
    DisposableEffect(mapView) {
        onDispose {
            mapView.getMapAsync {
                graph.cameras[project] = it.cameraPosition
                viewOf(it, mapView.width, mapView.height)?.let { v -> graph.views[project] = v }
            }
        }
    }
}

// The map's layers a drawing snaps to at [at]: those that are seen there.
private fun MapProject.snapLayers(at: LatLng): Array<String> =
    stack.seen(rasters, at.longitude, at.latitude).flatMap { band -> SNAP_LAYERS.map { bandId(it, band) } }.toTypedArray()

/**
 * What the map shows, drawn again as it changes: the drawing or measurement in
 * hand, the rasters, the [track], the [phone] and where it points ([heading]),
 * the basemaps, and the layers' features with their names and marks.
 */
@Composable
internal fun MapContents(
    graph: AppGraph,
    project: String,
    mapView: MapView,
    shown: ShownMap,
    data: MapProject,
    team: TeamState,
    draw: DrawingState,
    measuring: MeasuringState,
    edits: MapEdits,
    pictures: StylePictures,
    snapFeatures: () -> Map<String, JsonObject>,
    tianditu: String?,
    track: Track?,
    phone: Location?,
    heading: Float?,
    inFront: Boolean,
    onNoBase: (name: String, onPhone: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val reprobed = remember { HashSet<String>() } // rasters read again, by id and file version
    // While drawing, the crosshair snaps to a vertex or an edge near it. Placing a point does not snap (owner, 2026-12-08).
    LaunchedEffect(draw.drawing, draw.center, data.featuresById, graph.settings.snapping) {
        val d = draw.drawing
        val c = draw.center
        if (d == null || c == null || !graph.settings.snapping) {
            draw.snapped = null
            return@LaunchedEffect
        }
        val map = mapView.awaitMap()
        draw.snapped = snap(map, map.projection.toScreenLocation(c), d, snapFeatures(), data.reshapedId(d), graph.settings.snapReach * density, data.snapLayers(c))
    }

    LaunchedEffect(shown.styleLoads, measuring.mode, measuring.points, draw.drawing, draw.center, draw.snapped) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        val mode = measuring.mode
        val d = draw.drawing
        val snapped = draw.snapped
        val drawing = when {
            d != null -> drawingGeoJson(d, snapped ?: draw.center, snapped = snapped != null)
            mode == null -> measureGeoJson(MeasureMode.DISTANCE, emptyList())
            else -> measureGeoJson(mode, measuring.points)
        }
        style.getSourceAs<GeoJsonSource>(MEASURE_SOURCE)?.setGeoJson(drawing.toString())
    }

    // The files the project's rasters draw from, by their ids, once made ready.
    var rasterFiles by remember { mutableStateOf<Map<String, java.io.File>>(emptyMap()) }
    // The project's rasters. The files they draw (VRTs for some) are made ready off the main thread.
    LaunchedEffect(shown.styleLoads, data.rasters) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        // A file put in a raster's place is read again first (its extent, bands); the project then changes and this runs
        // again. One that cannot be read is tried once per version of the file, and drawn as it was known.
        val replaced = withContext(Dispatchers.IO) { data.rasters.filter { it.id + "@" + fileVersion(it.file) !in reprobed && probedAnother(it) } }
        if (replaced.isNotEmpty()) {
            var about: JsonObject? = null
            for (r in replaced) {
                val done = graph.invoke(RasterActions.REFRESH, buildJsonObject { put("name", r.name) })
                if (done is Outcome.Done) about = done.output.jsonObject
                // Noted once tried through: opening the map starts this twice, and the first run is cut short.
                reprobed += r.id + "@" + fileVersion(r.file)
            }
            about?.let {
                edits.show(it)
                return@LaunchedEffect
            }
        }
        val files = withContext(Dispatchers.IO) {
            if (runCatching { graph.start() }.isFailure) return@withContext emptyMap()
            data.rasters.filter { !it.missing }.mapNotNull { r -> runCatching { r.id to RasterTiles.fileFor(context, r) }.getOrNull() }.toMap()
        }
        rasterFiles = files
    }

    // The track as it grows; it goes when it is saved or thrown away.
    LaunchedEffect(shown.styleLoads, track?.points) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        showTrack(style, track?.points)
    }

    // The phone's position and heading on the map; the compass gives magnetic north, the map wants true north.
    LaunchedEffect(shown.styleLoads, phone, heading, shown.coneZoom) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        val at = phone
        val north = if (at == null || heading == null) heading else
            (heading!! + GeomagneticField(at.latitude.toFloat(), at.longitude.toFloat(), 0f, System.currentTimeMillis()).declination + 360) % 360
        style.getSourceAs<GeoJsonSource>(ME_SOURCE)?.setGeoJson(myLocationGeoJson(at, north, shown.coneZoom).toString())
    }

    // Rotation locked: north stays up and two fingers no longer turn the map.
    LaunchedEffect(graph.settings.rotationLocked) {
        val map = mapView.awaitMap()
        map.uiSettings.isRotateGesturesEnabled = !graph.settings.rotationLocked
        if (graph.settings.rotationLocked) map.resetNorth()
    }

    // The project's basemaps, over each other as it has them. Those in files are opened off the main thread; one that is not
    // there any more is said once.
    var basemapOff by remember { mutableStateOf(false) } // for a moment, see basemapBack
    var bases by remember { mutableStateOf<Map<String, ShownBase>>(emptyMap()) }
    val sources = data.basemaps.map { it.source }.toSet()
    val own = graph.ownMaps.list.filter { it.kind in sources }
    val keys = own.associate { it.id to graph.ownMaps.keysOf(it.keyName) }
    val gone = remember { HashSet<String>() }
    // The maps this phone has had since the map was opened: one deleted a moment ago is no news.
    val had = remember { HashSet<String>() }
    LaunchedEffect(sources, own, keys, tianditu) {
        val opened = withContext(Dispatchers.IO) {
            if (own.any { it.file != null }) runCatching { graph.start() }
            own.associateWith { m -> runCatching { baseOf(context, graph.root, m, keys[m.id].orEmpty()) } }
        }
        val theirs = tianditu?.let { key -> sources.filter { it.startsWith(TIANDITU) }.associateWith { MapStyles.tianditu(it.removePrefix(TIANDITU), key) } }.orEmpty()
        bases = theirs + opened.mapNotNull { (m, base) -> base.getOrNull()?.let { m.kind to it } }
        for ((m, base) in opened) if (base.isFailure) { if (gone.add(m.id)) onNoBase(m.name, true) } else gone -= m.id
        gone.retainAll(own.map { it.id }.toSet())
        // One put into the project on another phone, whose list has it.
        had += graph.ownMaps.list.map { it.kind }
        for (b in data.basemaps) if (b.visible && b.source.startsWith(MapSource.PREFIX) && had.add(b.source)) onNoBase(b.name, false)
    }
    // The rasters and basemaps, and between them the vector layers that are under one, in the layer list's order.
    LaunchedEffect(shown.styleLoads, data.stack, data.rasters, rasterFiles, data.basemaps, bases, basemapOff) {
        val map = mapView.awaitMap()
        val style = map.style ?: return@LaunchedEffect
        showStack(
            style, data.stack,
            data.basemaps.mapNotNull { b -> bases[b.source]?.let { b.id to Triple(it, b.visible && !basemapOff, b.opacity) } }.toMap(),
            data.rasters.mapNotNull { r -> rasterFiles[r.id]?.let { r.name to (r to it) } }.toMap(),
            map.cameraPosition.bearing,
        )
    }

    // The basemap's server answers again after a while of silence. MapLibre asked for each tile once: hidden for a moment
    // and shown again, the basemap asks for the ones it lacks, and has the others at hand.
    var basemapBack by remember { mutableIntStateOf(0) }
    DisposableEffect(inFront) {
        RasterTiles.whenBack(if (inFront) ({ basemapBack++ }) else null)
        onDispose { RasterTiles.whenBack(null) }
    }
    LaunchedEffect(basemapBack) {
        if (basemapBack == 0) return@LaunchedEffect
        basemapOff = true
        try {
            delay(BASEMAP_BLINK_MS)
        } finally {
            basemapOff = false
        }
    }

    var fitted by remember { mutableStateOf(graph.cameras.containsKey(project)) }
    // Layers that show only closer in come and go as the map passes their zoom.
    val from = lastChange(data.layers, shown.wholeZoom)
    LaunchedEffect(shown.styleLoads, data.collections, team.editors, team.conflicts, from, data.stack) {
        val map = mapView.awaitMap()
        val style = map.style ?: return@LaunchedEffect
        // With no layers left, nothing of theirs stays on the map.
        if (data.collections.isEmpty()) {
            for (source in listOf(POINT_SOURCE, SHAPE_LABELS, CONFLICT_MARKS, CONFLICT_PLACES, ATTITUDE_MARKS)) style.getSourceAs<GeoJsonSource>(source)?.setGeoJson(EMPTY_COLLECTION)
            return@LaunchedEffect
        }
        // Every layer in one source (points, lines, areas), each feature with its layer's colour and an id that names its layer.
        // Bottom of the list first, so the first layer is drawn on top; hidden layers stay off the map.
        // The pictures first, as only this thread gives the map any; then the text, off it. A change that comes meanwhile
        // starts this effect anew, and what was being worked out goes nowhere.
        val layers = atZoom(data.layers, from)
        mapPictures(layers, data.collections, team.editors, pictures.on(style), density)
        pictures.add(CONFLICT_MARK) { MapLabels.conflictMark(density) }
        val texts = mapTexts(layers, data.collections, team.editors, team.conflicts, data.stack)
        if (map.style !== style) return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>(POINT_SOURCE)?.setGeoJson(texts.features)
        style.getSourceAs<GeoJsonSource>(ATTITUDE_MARKS)?.setGeoJson(texts.attitudes)
        style.getSourceAs<GeoJsonSource>(CONFLICT_PLACES)?.setGeoJson(texts.conflictPlaces)
        style.getSourceAs<GeoJsonSource>(SHAPE_LABELS)?.setGeoJson(texts.shapeLabels)
        style.getSourceAs<GeoJsonSource>(CONFLICT_MARKS)?.setGeoJson(texts.conflictMarks)
        // The first visit shows the points there are.
        if (!fitted && shown.styleLoads > 0) {
            fitted = true
            fit(map, data.shownFeatures(), density)
        }
    }
}

// How long the basemap is hidden to have it ask for its missing tiles: a few frames.
private const val BASEMAP_BLINK_MS = 120L

private const val EMPTY_COLLECTION = """{"type":"FeatureCollection","features":[]}"""

private fun JsonObject.name(): String? = (this["name"] as? JsonPrimitive)?.contentOrNull
