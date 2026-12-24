package org.geocrew.android

import java.io.File
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.maps.MapSource
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng

/** The one way between the app's true positions and a map in GCJ-02. */
class MapShiftTest {
    @AfterTest
    fun off() {
        MapShift.on = false
    }

    // Xi'an, and where such a map has it, by the spike's Python (spikes/m1-gcj/gcj_offsets.py).
    private val truly = LatLng(34.26, 108.94)

    @Test
    fun `off, nothing is moved`() {
        assertEquals(truly, MapShift.shown(truly))
        assertEquals(truly, MapShift.real(truly))
        assertEquals("""{"coordinates":[108.94,34.26]}""", MapShift.shown("""{"coordinates":[108.94,34.26]}"""))
    }

    @Test
    fun `on, what is drawn is where the map has it, and comes back`() {
        MapShift.on = true
        val shown = MapShift.shown(truly)
        assertEquals(108.944649544, shown.longitude, 1e-9)
        assertEquals(34.258408659, shown.latitude, 1e-9)
        val back = MapShift.real(shown)
        assertTrue(abs(back.longitude - truly.longitude) < 1e-10 && abs(back.latitude - truly.latitude) < 1e-10, "$back")
        assertEquals("""{"coordinates":[${shown.longitude},${shown.latitude}]}""", MapShift.shown("""{"coordinates":[108.94,34.26]}"""))
        val camera = CameraPosition.Builder().target(truly).zoom(16.0).bearing(30.0).build()
        val there = MapShift.shown(camera)
        assertEquals(Triple(shown.longitude, 16.0, 30.0), Triple(there.target!!.longitude, there.zoom, there.bearing))
        assertEquals(truly.latitude, MapShift.real(there).target!!.latitude, 1e-10)
    }

    @Test
    fun `only a map that is said to be shifted, and shows, shifts the others`() {
        fun map(id: String, shifted: Boolean) = MapSource(id, id, "https://a.example.org/{z}/{x}/{y}", 18, emptyList(), shifted = shifted)
        val own = listOf(map("1", true), map("2", false))
        fun shown(id: String, visible: Boolean = true, opacity: Float = 1f) = BasemapInfo(id, "own:$id", id, visible, opacity)
        assertEquals(true, shifted(listOf(shown("2"), shown("1")), own))
        assertEquals(false, shifted(listOf(shown("2"), shown("1", visible = false)), own))
        assertEquals(false, shifted(listOf(shown("1", opacity = 0f)), own))
        assertEquals(false, shifted(listOf(shown("2"), BasemapInfo("img", "tianditu:img", "", true, 1f)), own))
        assertEquals(false, shifted(listOf(shown("1")), emptyList()), "one of a teammate's that is not on this phone")
    }

    @Test
    fun `a map of true places gets tiles of its own over a shifted one, and vector tiles stay`() {
        val base = ShownBase("own-map-1", listOf("https://a.example.org/{z}/{x}/{y}"), 0f, 18f, 256, listOf(108.0, 34.0, 109.0, 35.0), true, null)
        val over = MadeTiles.over(base)
        assertNotEquals(base.id, over.id)
        assertTrue(over.tiles.single().startsWith("https://${RasterTiles.HOST}/${MadeTiles.MOVED}/") && over.tiles.single().endsWith("/{z}/{x}/{y}"), over.tiles.toString())
        assertEquals(listOf(107.98, 33.98, 109.02, 35.02), over.bounds!!.map { Math.round(it * 100) / 100.0 })
        assertEquals(false, over.fromSouth)
        val vector = base.copy(rules = emptyList())
        assertEquals(vector, MadeTiles.over(vector))
    }

    // One place left out and what is drawn there lies half a kilometre off, or worse: a position is saved that is.
    @Test
    fun `nothing else speaks to the map in coordinates of its own`() {
        val sources = File("src/main/kotlin/org/geocrew/android").listFiles { f -> f.extension == "kt" && f.name != "MapShift.kt" }.orEmpty()
        assertTrue(sources.size > 50, "the app's sources, from ${File(".").absolutePath}")
        val direct = Regex("""\.setGeoJson\(|fromScreenLocation\(|toScreenLocation\(|newLatLng|cameraPosition\.target|\.cameraPosition = |visibleRegion|LatLngBounds\.from\(""")
        val found = sources.flatMap { f -> f.readLines().filter { direct.containsMatchIn(it) }.map { f.name to it.trim() } }
        val known = listOf(
            // A tap comes as the map has it, and only its place on the screen is asked.
            "MapEffects.kt" to "val at = map.projection.toScreenLocation(point)", "MapEffects.kt" to "val at = map.projection.toScreenLocation(point)",
            // Worked out off the main thread, and moved there.
            "MapEffects.kt" to "style.getSourceAs<GeoJsonSource>(POINT_SOURCE)?.setGeoJson(texts.features)", "MapEffects.kt" to "style.getSourceAs<GeoJsonSource>(ATTITUDE_MARKS)?.setGeoJson(texts.attitudes)",
            "MapEffects.kt" to "style.getSourceAs<GeoJsonSource>(CONFLICT_PLACES)?.setGeoJson(texts.conflictPlaces)", "MapEffects.kt" to "style.getSourceAs<GeoJsonSource>(SHAPE_LABELS)?.setGeoJson(texts.shapeLabels)",
            "MapEffects.kt" to "style.getSourceAs<GeoJsonSource>(CONFLICT_MARKS)?.setGeoJson(texts.conflictMarks)", "MapContours.kt" to "map.style?.getSourceAs<GeoJsonSource>(CONTOURS)?.setGeoJson(lines) // moved already",
            // Its corners are turned back in the next line.
            "MapPdf.kt" to "val region = map.projection.visibleRegion",
        )
        assertEquals(known.sortedBy { it.toString() }, found.sortedBy { it.toString() })
    }
}
