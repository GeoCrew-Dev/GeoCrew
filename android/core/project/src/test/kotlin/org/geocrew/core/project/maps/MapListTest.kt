package org.geocrew.core.project.maps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapListTest {
    private val plain = MapSource("1", "地形\"图\"", "https://a.example.org/{z}/{x}/{y}.png", 16, listOf(Credit("© 某某", "https://a.example.org/about")), tileSize = 512, bounds = listOf(100.0, 20.0, 110.0, 30.0))
    private val keyed = MapSource("2", "影像", "https://b.example.org/wmts?tk={key}&z={z}&x={x}&y={y}", 18, listOf(Credit("省局")))
    private fun ids(): () -> String = generateSequence(1) { it + 1 }.map { "n$it" }.iterator()::next

    @Test
    fun whatIsWrittenIsReadBackWithoutAKey() {
        val written = MapList.write(listOf(plain, keyed), listOf("sEcReT"))
        assertEquals(2 to 0, written.count to written.left.size)
        val read = assertNotNull(MapList.read(written.text, ids()))
        assertEquals(listOf(plain.copy(id = "n1"), keyed.copy(id = "n2")), read.maps)
        assertEquals(0 to 0, read.broken to read.keysDropped)
        assertTrue(read.maps[1].keyed)
        assertFalse("\"id\"" in written.text)
    }

    @Test
    fun aGridOfItsOwnGoesAlong() {
        val grid = assertNotNull(TileGrid.of(MapCrs.of("EPSG:4490")!!, listOf(TileGrid.Level("7", 1.40625 / 256, -180.0, 90.0, 256, 256, 256, 128))))
        val map = keyed.copy(grid = grid)
        assertEquals(grid, MapList.read(MapList.write(listOf(map), emptyList()).text, ids())!!.maps.single().grid)
    }

    /** Every way a key of this phone's may stand in what is written: none of its bytes may be in the file. */
    @Test
    fun aMapWithAKeyInItStays() {
        val key = "a b+c/9"
        val bad = listOf(
            plain.copy(url = "https://a.example.org/a%20b%2Bc%2F9/{z}/{x}/{y}"), plain.copy(name = "用 $key 的"), plain.copy(credit = listOf(Credit("x", "https://a.example.org/?k=$key"))),
            plain.copy(url = "https://me:pw@a.example.org/{z}/{x}/{y}"),
        )
        val file = plain.copy(url = "", file = "maps/a.mbtiles")
        val written = MapList.write(bad + file + plain, listOf(key, ""))
        assertEquals(List(4) { MapList.Why.KEY } + MapList.Why.FILE, written.left.map { it.second })
        assertEquals(1, written.count)
        for (s in listOf(key, "a%20b", "me:pw", "mbtiles")) assertFalse(s in written.text, s)
    }

    @Test
    fun whatLooksLikeAKeyIsPointedOut() {
        assertFalse(MapList.suspicious(plain))
        assertFalse(MapList.suspicious(keyed))
        assertFalse(MapList.suspicious(plain.copy(url = "https://a.example.org/arcgis/rest/services/1f0c2a3b-0d1e-4f5a-8b7c-1234567890ab/{z}/{x}/{y}")), "the number of a layer")
        assertFalse(MapList.suspicious(plain.copy(url = "https://a.example.org/geological_map_of_the_province/{z}/{x}/{y}")))
        assertTrue(MapList.suspicious(plain.copy(url = "https://a.example.org/v1/9f8e7d6c5b4a39281706f5e4d3c2b1a0/{z}/{x}/{y}")))
    }

    @Test
    fun badFilesTakeNothingAlong() {
        for (text in listOf("", "[]", "{", "\u0000\u0001", """{"type":"FeatureCollection","features":[]}""", """{"format":"geocrew-basemaps","version":1}""", """{"format":"geocrew-basemaps","version":0,"maps":[]}""")) assertNull(MapList.read(text, ids()), text)
        val some = """{"format":"geocrew-basemaps","version":1,"maps":[1, null, {}, {"name":"文件","file":"maps/a.mbtiles"}, {"name":"不加密","url":"http://a/{z}/{x}/{y}"},
            {"name":"别人的 Key","url":"https://a.example.org/{z}/{x}/{y}?key=hisOwnKey1"}, {"name":" ","url":"https://b.example.org/{z}/{x}/{y}","max_zoom":99},
            {"name":"密码","url":"https://me:pw@a.example.org/{z}/{x}/{y}"}, {"name":"网格坏了","url":"https://c.example.org/{z}/{x}/{y}","grid":{"crs":"EPSG:4490","levels":[]}}]}"""
        val read = assertNotNull(MapList.read(some, ids()))
        assertEquals(listOf("https://a.example.org/{z}/{x}/{y}?key={key}", "https://b.example.org/{z}/{x}/{y}"), read.maps.map { it.url })
        assertEquals(listOf("别人的 Key", "b.example.org"), read.maps.map { it.name })
        assertEquals("b.example.org", read.maps[1].creditText)
        assertEquals(7 to 1, read.broken to read.keysDropped)
        // A mark some editors put first, and more maps than anybody has.
        assertEquals(0, MapList.read("\uFEFF" + """{"format":"geocrew-basemaps","version":1,"maps":[]}""", ids())!!.maps.size)
        val one = """{"name":"a","url":"https://a.example.org/{z}/{x}/{y}"}"""
        assertEquals(200, MapList.read("""{"format":"geocrew-basemaps","version":1,"maps":[${List(5000) { one }.joinToString()}]}""", ids())!!.maps.size)
    }
}
