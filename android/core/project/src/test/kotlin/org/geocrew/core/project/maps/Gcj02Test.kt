package org.geocrew.core.project.maps

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class Gcj02Test {
    // By the spike's Python (spikes/m1-gcj/gcj_offsets.py): Xi'an, Beijing, Kashgar, Mohe, Sanya, Lhasa; Tokyo is left where it is.
    private val places = listOf(
        (108.94 to 34.26) to (108.944649544 to 34.258408659),
        (116.397 to 39.909) to (116.403243506 to 39.910403397),
        (75.99 to 39.47) to (75.992955638 to 39.470227497),
        (122.53 to 52.97) to (122.537060809 to 52.971532898),
        (109.5 to 18.25) to (109.504118444 to 18.248331521),
        (91.1 to 29.65) to (91.101568283 to 29.647300329),
        (139.7 to 35.7) to (139.7 to 35.7),
    )

    @Test
    fun `a place is where such a map has it`() {
        for ((at, there) in places) {
            val (x, y) = Gcj02.shown(at.first, at.second)
            assertEquals(there.first, x, 1e-9, "$at")
            assertEquals(there.second, y, 1e-9, "$at")
        }
    }

    // A millionth of a millionth of a degree is a ten thousandth of a millimetre.
    @Test
    fun `what is tapped comes back to where it truly is, all over China`() {
        var worst = 0.0
        for (i in 0..120) for (j in 0..70) {
            val x = 73.5 + i * 0.5
            val y = 18.1 + j * 0.5
            val (east, north) = Gcj02.shown(x, y)
            val (backX, backY) = Gcj02.real(east, north)
            worst = maxOf(worst, abs(backX - x), abs(backY - y))
        }
        assertTrue(worst < 1e-10, "$worst")
        assertEquals(139.7 to 35.7, Gcj02.real(139.7, 35.7))
        assertEquals(-71.0 to -33.0, Gcj02.real(-71.0, -33.0))
    }

    // Where the middle of a tile's pixel truly is, by the spike's Python: the picture drawn there goes with the shifted map.
    @Test
    fun `a tile of such a map takes its picture from where that truly is`() {
        for ((tile, pixel, truly) in listOf(
            Triple(Triple(10, 820, 405), 100 to 37, 108.414338177 to 35.132211415),
            Triple(Triple(14, 13148, 6536), 0 to 0, 108.891952157 to 34.163438479),
            Triple(Triple(14, 13148, 6536), 255 to 200, 108.913825240 to 34.149236066),
            Triple(Triple(17, 107920, 49665), 24 to 200, 116.405152721 to 39.904575581),
        )) {
            val warp = Warp(MapCrs.of("EPSG:4326")!!, tile.first, tile.second, tile.third, shifted = true)
            val (x, y) = warp.at(pixel.first, pixel.second)
            assertTrue(abs(x - truly.first) < warp.pixel / 20 && abs(y - truly.second) < warp.pixel / 20, "$tile $pixel: $x $y, a pixel is ${warp.pixel}")
        }
    }

    @Test
    fun `every position of a feature moves, and nothing else of it`() {
        val features = """{"type": "FeatureCollection", "features": [
            {"type": "Feature", "id": 7, "properties": {"coordinates": [1, 2], "名称": "a"}, "geometry": {"type": "Point", "coordinates": [1, 2, 500.5]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "MultiPolygon", "coordinates": [[[[0, 0], [1, 0], [1, 1], [0, 0]], []]]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "GeometryCollection", "geometries": [{"type": "LineString", "coordinates": [[1, 1], [2, 2]]}]}},
            {"type": "Feature", "properties": {}, "geometry": null}, {"type": "Feature", "properties": {}, "geometry": {"type": "Point", "coordinates": []}}]}"""
        val moved = Gcj02.moved(Json.parseToJsonElement(features).jsonObject) { x, y -> x + 10 to y + 20 }
        val wanted = """{"type": "FeatureCollection", "features": [
            {"type": "Feature", "id": 7, "properties": {"coordinates": [1, 2], "名称": "a"}, "geometry": {"type": "Point", "coordinates": [11.0, 22.0, 500.5]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "MultiPolygon", "coordinates": [[[[10.0, 20.0], [11.0, 20.0], [11.0, 21.0], [10.0, 20.0]], []]]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "GeometryCollection", "geometries": [{"type": "LineString", "coordinates": [[11.0, 21.0], [12.0, 22.0]]}]}},
            {"type": "Feature", "properties": {}, "geometry": null}, {"type": "Feature", "properties": {}, "geometry": {"type": "Point", "coordinates": []}}]}"""
        assertEquals(Json.parseToJsonElement(wanted), moved)
    }
}
