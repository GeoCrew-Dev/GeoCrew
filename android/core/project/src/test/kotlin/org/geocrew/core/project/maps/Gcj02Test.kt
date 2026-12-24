package org.geocrew.core.project.maps

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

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
            {"type": "Feature", "id": 7, "properties": {"coordinates": [1, 2], "名称": "a\\\"b\", \"coordinates\": [[3, 4]]", "coordinates ": "coordinates", "里": {"coordinates": [5, 6]}}, "geometry": {"type": "Point", "coordinates": [1, 2, 500.5]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "MultiPolygon", "coordinates": [[[[0, 0], [1, 0], [1, 1], [0, 0]], []]]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "GeometryCollection", "geometries": [{"type": "LineString", "coordinates": [[1, 1], [2, 2]]}]}},
            {"type": "Feature", "properties": {}, "geometry": null}, {"type": "Feature", "properties": {}, "geometry": {"type": "Point", "coordinates": []}}]}"""
        val moved = Json.parseToJsonElement(Gcj02.moved(features) { x, y -> x + 10 to y + 20 })
        val wanted = """{"type": "FeatureCollection", "features": [
            {"type": "Feature", "id": 7, "properties": {"coordinates": [1, 2], "名称": "a\\\"b\", \"coordinates\": [[3, 4]]", "coordinates ": "coordinates", "里": {"coordinates": [5, 6]}}, "geometry": {"type": "Point", "coordinates": [11.0, 22.0, 500.5]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "MultiPolygon", "coordinates": [[[[10.0, 20.0], [11.0, 20.0], [11.0, 21.0], [10.0, 20.0]], []]]}},
            {"type": "Feature", "properties": {}, "geometry": {"type": "GeometryCollection", "geometries": [{"type": "LineString", "coordinates": [[11.0, 21.0], [12.0, 22.0]]}]}},
            {"type": "Feature", "properties": {}, "geometry": null}, {"type": "Feature", "properties": {}, "geometry": {"type": "Point", "coordinates": []}}]}"""
        assertEquals(Json.parseToJsonElement(wanted), moved)
    }

    // As the map's own numbers are written: with an exponent, below nought, as whole ones, with spaces or none.
    @Test
    fun `positions move however they are written`() {
        assertEquals("""{"coordinates":[2.0E-5,-3.0]}""", Gcj02.moved("""{"coordinates":[1e-5,-3]}""") { x, y -> x * 2 to y })
        assertEquals("""{"coordinates":[[-2.5,1.0 , 7],[4.0,3.0]]}""", Gcj02.moved("""{"coordinates":[[1 , -2.5 , 7],[3,4]]}""") { x, y -> y to x })
        assertEquals("""{"coordinates":null,"a":[1,2]}""", Gcj02.moved("""{"coordinates":null,"a":[1,2]}""") { _, _ -> 0.0 to 0.0 })
        val (x, y) = Gcj02.shown(108.94, 34.26)
        assertEquals("""{"type":"Point","coordinates":[$x,$y]}""", Gcj02.moved("""{"type":"Point","coordinates":[108.94,34.26]}"""))
    }

    // Two hundred thousand positions, a day's contours: in a moment, and in no more memory than the text twice over.
    @Test
    fun `a big layer moves quickly`() {
        val text = buildString {
            append("""{"type":"FeatureCollection","features":[""")
            repeat(2_000) { i ->
                if (i > 0) append(',')
                append("""{"type":"Feature","properties":{"高程":$i},"geometry":{"type":"LineString","coordinates":[""")
                repeat(100) { j -> append(if (j > 0) "," else "").append("[108.${j}123456,34.${i}123]") }
                append("]}}")
            }
            append("]}")
        }
        val began = System.nanoTime()
        val moved = Gcj02.moved(text)
        assertTrue(System.nanoTime() - began < 5_000_000_000, "${(System.nanoTime() - began) / 1e9} s")
        assertEquals(200_000 + 2_000, Regex("""\[108\.""").findAll(moved).count() + Regex("高程").findAll(moved).count())
    }

    // A checkerboard of a picture drawn at its true places, tile by tile, comes out where the shifted map has them: Xi'an's
    // place at zoom 16 is found again, by its colour, where shown() says.
    @Test
    fun `a map of true places goes with one that is shifted`() {
        val (z, size) = 16 to 256
        val grid = TileGrid.world(z, size)
        val (longitude, latitude) = 108.94 to 34.26
        val (east, north) = Gcj02.shown(longitude, latitude)
        fun tile(x: Double) = floor(x).toInt()
        fun column(x: Double) = (x + 180) / 360 * (1 shl z)
        fun row(y: Double) = (1 - ln(tan(PI / 4 + y * PI / 360)) / PI) / 2 * (1 shl z)
        val warp = Warp(grid.crs, z, tile(column(east)), tile(row(north)), size, shifted = true)
        val block = assertNotNull(grid.covering(warp))
        assertTrue(block.right - block.left <= 1 && block.bottom - block.top <= 1, "$block")
        // One red pixel three across, where the place truly is.
        val across = (block.right - block.left + 1) * size
        val whole = IntArray(across * (block.bottom - block.top + 1) * size) { 0xffffffff.toInt() }
        val (px, py) = floor((column(longitude) - block.left) * size).toInt() to floor((row(latitude) - block.top) * size).toInt()
        for (dy in -1..1) for (dx in -1..1) whole[(py + dy) * across + px + dx] = 0xffff0000.toInt()
        val level = block.level
        val made = assertNotNull(warp.draw(whole, across, whole.size / across, level.left + block.left * size * level.pixel, level.top - block.top * size * level.pixel, level.pixel, level.pixel))
        val (sx, sy) = floor((column(east) % 1) * size).toInt() to floor((row(north) % 1) * size).toInt()
        assertTrue(made[sy * size + sx] and 0xff < 0x60, "%08x at $sx, $sy".format(made[sy * size + sx]))
        assertEquals(0xffffffff.toInt(), made[(sy + 30) % size * size + sx])
    }

    @Test
    fun `a tile's address has its numbers or its corners`() {
        val grid = TileGrid.world(2, 256)
        val level = grid.levels.single()
        assertEquals("https://a/2/3/1.png", grid.address(level, listOf("https://a/{z}/{x}/{y}.png"), 3, 1, fromSouth = false))
        assertEquals("https://b/2/3/2.png", grid.address(level, listOf("https://a/{z}/{x}/{y}.png", "https://b/{z}/{x}/{y}.png").reversed(), 3, 1, fromSouth = true))
        // A quarter of the world across, 20037508.342789 metres to its edge.
        assertEquals("https://a/?BBOX=10018754.171395,0,20037508.342789,10018754.171395", grid.address(level, listOf("https://a/?BBOX={bbox-epsg-3857}"), 3, 1, fromSouth = false))
    }

    @Test
    fun `that a map is shifted is kept with it, and goes to a teammate`() {
        val map = MapSource("1", "图", "https://a.example.org/{z}/{x}/{y}", 18, listOf(Credit("甲")), shifted = true)
        assertEquals(map, MapSource.read(map.json()))
        assertEquals(false, MapSource.read(map.copy(shifted = false).json())!!.shifted)
        assertTrue(MapList.read(MapList.write(listOf(map), emptyList()).text) { "2" }!!.maps.single().shifted)
    }
}
