package org.geocrew.android

import android.graphics.RectF
import android.view.Gravity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.hypot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory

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
}

/**
 * Sets the map up once: its place, its style ([tianditu] is the basemap's key),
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
    tianditu: String?,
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
                    (if (graph.settings.snapping) snap(map, at, d, snapFeatures(), data.reshapedId(d), graph.settings.snapReach * density, SNAP_LAYERS) else null) ?: point.wrap()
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
            val hit = map.queryRenderedFeatures(near, POINT_SOURCE).firstOrNull()
                ?: map.queryRenderedFeatures(near, FEATURE_LINE).firstOrNull()
                ?: map.queryRenderedFeatures(at, FEATURE_FILL).firstOrNull()
            // Ids name the layer and the feature: points of every layer share the source.
            val id = hit?.id() ?: return@addOnMapClickListener false
            namedOnMap(id, data.layers)?.let { (layer, fid) -> layer.name()?.let { onFeature(it, fid) } }
            true
        }
        map.addOnCameraIdleListener { shown.center = map.cameraPosition.target?.wrap() }
        map.addOnCameraMoveListener { shown.coneZoom = Math.round(map.cameraPosition.zoom * 4) / 4.0 }
        // Line names turn with the map; when it has turned far enough to put one upside down, it is turned round.
        var labelBearing = 0L
        map.addOnCameraMoveListener {
            val bearing = Math.round(map.cameraPosition.bearing)
            if (bearing == labelBearing) return@addOnCameraMoveListener
            labelBearing = bearing
            for (zoom in MapLabels.ZOOMS) map.style?.getLayer(labelLayer("$SHAPE_LABELS-line", zoom))?.setProperties(PropertyFactory.iconRotate(MapLabels.upright(bearing.toDouble())))
        }
        shown.coneZoom = Math.round(map.cameraPosition.zoom * 4) / 4.0
        // A picture for the home screen only once the map has been drawn in full.
        mapView.addOnDidBecomeIdleListener { shown.drawn = true }
        // While a point is being placed, where the crosshair is.
        map.addOnCameraMoveListener { if (adding.placing || draw.drawing != null) draw.center = map.cameraPosition.target?.wrap() }
        map.setStyle(Style.Builder().fromJson(tianditu?.let(MapStyles::tianditu) ?: MapStyles.BLANK)) { style ->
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

private fun JsonObject.name(): String? = (this["name"] as? JsonPrimitive)?.contentOrNull
