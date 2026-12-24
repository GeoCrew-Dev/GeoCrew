package org.geocrew.android

import android.graphics.PointF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.geocrew.core.project.maps.Gcj02
import org.geocrew.core.project.maps.MapSource
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * The one place where the map on the screen and the app meet (ADR 0015). Over
 * a basemap in GCJ-02, which has everything some hundred metres off, what the
 * app draws is moved to where that map has it, and what is tapped on it, or
 * looked at in its middle, back to where it truly is. Everything else in the
 * app knows true positions only: so none that is moved is ever kept, sent or
 * exported. All that goes to the map or comes from it goes through here,
 * never through MapLibre's own projection, camera or setGeoJson.
 */
internal object MapShift {
    /** Whether the map on the screen has a basemap in GCJ-02; off, nothing here changes anything. Changed on the main thread only. */
    var on by mutableStateOf(false)

    /** Where the map has what truly is at [at]. */
    fun shown(at: LatLng): LatLng = if (on) Gcj02.shown(at.longitude, at.latitude).let { (x, y) -> LatLng(y, x) } else at

    /** What truly is where the map has [at]. */
    fun real(at: LatLng): LatLng = if (on) at.wrap().let { Gcj02.real(it.longitude, it.latitude) }.let { (x, y) -> LatLng(y, x) } else at

    /** The GeoJSON [text] as the map takes it. */
    fun shown(text: String): String = if (on) Gcj02.moved(text) else text

    /** [camera] with its middle as [turn] has it. */
    private fun turned(camera: CameraPosition, turn: (LatLng) -> LatLng): CameraPosition =
        if (on) camera.target?.let { CameraPosition.Builder(camera).target(turn(it)).build() } ?: camera else camera

    /** Where the map looks, truly. */
    fun real(camera: CameraPosition) = turned(camera, ::real)

    fun shown(camera: CameraPosition) = turned(camera, ::shown)
}

/** Where the map looks, its middle where it truly is. */
internal var MapLibreMap.look: CameraPosition
    get() = MapShift.real(cameraPosition)
    set(to) {
        cameraPosition = MapShift.shown(to)
    }

/** The place in the middle of the map. */
internal val MapLibreMap.middle: LatLng? get() = look.target?.wrap()

/** Where on the screen the map has [at]. */
internal fun MapLibreMap.pixel(at: LatLng): PointF = projection.toScreenLocation(MapShift.shown(at))

/** The place at [pixel] of the screen. */
internal fun MapLibreMap.place(pixel: PointF): LatLng = MapShift.real(projection.fromScreenLocation(pixel))

/** What the map takes in: the box round it, true enough at its edges to look things up by. */
internal fun MapLibreMap.box(): LatLngBounds = projection.visibleRegion.latLngBounds.let { b ->
    if (!MapShift.on) return b
    val corners = listOf(LatLng(b.latitudeNorth, b.longitudeEast), LatLng(b.latitudeNorth, b.longitudeWest), LatLng(b.latitudeSouth, b.longitudeEast), LatLng(b.latitudeSouth, b.longitudeWest)).map(MapShift::real)
    LatLngBounds.from(corners.maxOf { it.latitude }, corners.maxOf { it.longitude }, corners.minOf { it.latitude }, corners.minOf { it.longitude })
}

/** Moves the map's middle to [at], [zoom] close or as close as it is. */
internal fun lookAt(at: LatLng, zoom: Double? = null): CameraUpdate = MapShift.shown(at).let { if (zoom == null) CameraUpdateFactory.newLatLng(it) else CameraUpdateFactory.newLatLngZoom(it, zoom) }

/** Has the map take in the box from [north] to [west], clear of its edges by so many pixels. */
internal fun lookAt(north: Double, east: Double, south: Double, west: Double, left: Int, top: Int = left, right: Int = left, bottom: Int = left): CameraUpdate {
    val (highest, rightmost) = MapShift.shown(LatLng(north, east)).let { it.latitude to it.longitude }
    val (lowest, leftmost) = MapShift.shown(LatLng(south, west)).let { it.latitude to it.longitude }
    return CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(highest, rightmost, lowest, leftmost), left, top, right, bottom)
}

/** Has the map draw [geoJson], in true positions, as [source]. */
internal fun Style.draw(source: String, geoJson: String) {
    getSourceAs<GeoJsonSource>(source)?.setGeoJson(MapShift.shown(geoJson))
}

/** Whether one of the [basemaps] that show is a map the user said is in GCJ-02. */
internal fun shifted(basemaps: List<BasemapInfo>, own: List<MapSource>): Boolean = basemaps.any { b -> b.visible && b.opacity > 0 && own.any { it.shifted && it.kind == b.source } }
