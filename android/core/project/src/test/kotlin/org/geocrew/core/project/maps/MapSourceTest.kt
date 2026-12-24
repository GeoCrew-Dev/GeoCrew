package org.geocrew.core.project.maps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.maps.MapSource.Problem

class MapSourceTest {
    private fun problem(typed: String) = MapSource.problem(MapSource.tidy(typed))
    private fun by(who: String) = listOf(Credit(who))

    @Test
    fun anAddressIsTakenAsPeopleWriteThem() {
        assertEquals("https://a.example.org/{z}/{x}/{y}.png", MapSource.tidy("  https://a.example.org/\${z}/{X}/{y}.png\n"))
        for (fine in listOf(
            "https://a.example.org/{z}/{x}/{y}.png", "https://{s}.example.org/{z}/{x}/{-y}.jpg?key=ab%20c", "HTTPS://a.example.org:8443/wmts?LAYER=img&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}",
            "https://a.example.org/wms?SERVICE=WMS&REQUEST=GetMap&VERSION=1.1.1&LAYERS=geo&STYLES=&SRS=EPSG:3857&WIDTH=256&HEIGHT=256&FORMAT=image/png&BBOX={bbox-epsg-3857}",
            "https://a.example.org/{z}/{x}/{y}.png?key={KEY}", "https://a.example.org/{key}/{z}/{x}/{y}.png?sig={key2}",
        )) assertNull(problem(fine), fine)
    }

    /** One reason each, and the one that tells what to put right. */
    @Test
    fun whatIsWrongWithAnAddressIsTold() {
        assertEquals(Problem.NOT_HTTPS, problem("http://a.example.org/{z}/{x}/{y}.png"))
        assertEquals(Problem.NOT_HTTPS, problem("a.example.org/{z}/{x}/{y}.png"))
        assertEquals(Problem.NO_PLACES, problem("https://a.example.org/tiles.json"))
        assertEquals(Problem.NO_PLACES, problem("https://a.example.org/{z}/{x}.png"))
        assertEquals(Problem.OTHER_PLACES, problem("https://a.example.org/{z}/{x}/{y}.png?key={apikey}"))
        assertEquals(Problem.NO_SERVER, problem("https:///wms?BBOX={bbox-epsg-3857}"))
        assertEquals(Problem.NO_SERVER, problem("https:///{z}/{x}/{y}.png"))
        assertEquals(Problem.NO_SERVER, problem("https://a b/{z}/{x}/{y}.png"))
    }

    @Test
    fun serversAndRowsFromTheSouthAreAsMapLibreTakesThem() {
        val map = MapSource("1", "图", "https://{s}.example.org/{z}/{x}/{-y}.png", 17, by("某某"))
        assertEquals(listOf("a", "b", "c").map { "https://$it.example.org/{z}/{x}/{y}.png" }, map.tiles())
        assertTrue(map.fromSouth)
        val plain = map.copy(url = "https://example.org/{z}/{x}/{y}.png")
        assertEquals(listOf(plain.url) to false, plain.tiles() to plain.fromSouth)
    }

    @Test
    fun aKeyIsTakenOutOfTheAddressAndPutBackOnlyInTheRequest() {
        val typed = "https://t0.example.org/wmts?LAYER=img&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&tk=0a%2Fb&Access_Token=zz&monkey=1"
        val (url, keys) = MapSource.liftKeys(typed)
        assertEquals(listOf("0a/b", "zz"), keys)
        assertEquals("https://t0.example.org/wmts?LAYER=img&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&tk={key}&Access_Token={key2}&monkey=1", url)
        val map = MapSource("7", "图", url, 18, by("某某"))
        assertEquals(listOf(typed), map.tiles(keys))
        assertTrue(map.keyed)
        assertFalse("zz" in MapSource.text(listOf(map)) || "0a" in MapSource.text(listOf(map)), "the key is not written with the map")
        // Taken out once more, there is nothing left to take.
        assertEquals(url to emptyList(), MapSource.liftKeys(url))
        assertEquals("https://a/{z}/{x}/{y}?key=&k=1" to emptyList(), MapSource.liftKeys("https://a/{z}/{x}/{y}?key=&k=1"))
        assertEquals("https://a/{z}/{x}/{y}?key={key}&tk={key2}" to listOf("7"), MapSource.liftKeys("https://a/{z}/{x}/{y}?key={key}&tk=7"), "after the place that is there")
        // What provincial services call theirs.
        for (name in listOf("ukey", "userKey", "license", "ticket", "serviceToken")) assertEquals(listOf("ab12"), MapSource.liftKeys("https://a/{z}/{x}/{y}?$name=ab12").second, name)
        // Without its key the request is still an address, which the server turns down.
        assertEquals(listOf("https://a/{z}/{x}/{y}?key="), MapSource("1", "", "https://a/{z}/{x}/{y}?key={key}", 18, emptyList()).tiles())
    }

    @Test
    fun whatIsKeptComesBackAndABrokenOneTakesNoOtherWithIt() {
        val maps = listOf(
            MapSource("1", "带\"引号\"的", "https://a.example.org/{z}/{x}/{y}.png?k=1&l=2", 16, by("甲")),
            MapSource("2", "乙", "https://api.maptiler.com/{z}/{x}/{-y}", 22, listOf(Credit("© 乙", "https://b.example.org/"), Credit("丙")), minZoom = 3, tileSize = 512, provider = "maptiler"),
            MapSource("3", "没写来源", "https://a/{z}/{x}/{y}", 18, emptyList()),
            MapSource("f", "离线的", "", 14, emptyList(), file = "底图/全国.gpkg", table = "影像 1"),
            MapSource("g", "", "", 14, emptyList(), file = "/storage/1234/影像.tif", raster = JsonObject(mapOf("bands" to JsonArray(emptyList())))),
        )
        assertEquals(maps, MapSource.list(MapSource.text(maps)))
        // As an earlier version of the app wrote one, and others that are not whole.
        val text = MapSource.text(maps).dropLast(1) +
            """, 7, {"id": "4"}, {"id": "5", "url": "file:///{z}{x}{y}"}, {"id": "6", "url": "https://b/{z}/{x}/{y}", "max_zoom": 99, "min_zoom": 30, "tile_size": 300, "credit": "某某"}]"""
        assertEquals(maps + MapSource("6", "", "https://b/{z}/{x}/{y}", 18, by("某某")), MapSource.list(text))
        assertEquals("own:1", maps[0].kind)
        assertEquals(listOf("1", "maptiler"), maps.take(2).map { it.keyName })
        assertTrue(runCatching { MapSource.list("not json") }.isFailure)
        assertEquals(emptyList(), MapSource.list("{}"))
        val stray = MapSource.list("""[{"id":"1","url":"https://elsewhere.example.org/{z}/{x}/{y}?key={key}","provider":"maptiler"}]""").single()
        assertEquals("1", stray.keyName, "a provider's key goes to that provider only")
        val link = assertNotNull(MapSource.list("""[{"id":"1","url":"https://b/{z}/{x}/{y}","credit":[{"text":"x","link":"javascript:alert(1)"},{"link":"https://a"},3]}]""").single())
        assertEquals(listOf(Credit("x")), link.credit, "only web pages are opened")
    }
}
