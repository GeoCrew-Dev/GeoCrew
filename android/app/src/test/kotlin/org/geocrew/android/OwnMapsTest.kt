package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OwnMapsTest {
    private fun problem(typed: String) = OwnMap.problem(OwnMap.tidy(typed))

    @Test
    fun anAddressIsTakenAsPeopleWriteThem() {
        assertEquals("https://a.example.org/{z}/{x}/{y}.png", OwnMap.tidy("  https://a.example.org/\${z}/{X}/{y}.png\n"))
        for (fine in listOf(
            "https://a.example.org/{z}/{x}/{y}.png", "https://{s}.example.org/{z}/{x}/{-y}.jpg?key=ab%20c", "HTTPS://a.example.org:8443/wmts?LAYER=img&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}",
            "https://a.example.org/wms?SERVICE=WMS&REQUEST=GetMap&VERSION=1.1.1&LAYERS=geo&STYLES=&SRS=EPSG:3857&WIDTH=256&HEIGHT=256&FORMAT=image/png&BBOX={bbox-epsg-3857}",
        )) assertNull(problem(fine), fine)
    }

    /** One reason each, and the one that tells what to put right. */
    @Test
    fun whatIsWrongWithAnAddressIsTold() {
        assertEquals(R.string.own_map_not_https, problem("http://a.example.org/{z}/{x}/{y}.png"))
        assertEquals(R.string.own_map_not_https, problem("a.example.org/{z}/{x}/{y}.png"))
        assertEquals(R.string.own_map_no_places, problem("https://a.example.org/tiles.json"))
        assertEquals(R.string.own_map_no_places, problem("https://a.example.org/{z}/{x}.png"))
        assertEquals(R.string.own_map_other_places, problem("https://a.example.org/{z}/{x}/{y}.png?key={key}"))
        assertEquals(R.string.own_map_no_server, problem("https:///wms?BBOX={bbox-epsg-3857}"))
        assertEquals(R.string.own_map_no_server, problem("https:///{z}/{x}/{y}.png"))
        assertEquals(R.string.own_map_no_server, problem("https://a b/{z}/{x}/{y}.png"))
    }

    @Test
    fun serversAndRowsFromTheSouthAreAsMapLibreTakesThem() {
        val map = OwnMap("1", "图", "https://{s}.example.org/{z}/{x}/{-y}.png", 17, "某某")
        assertEquals(listOf("a", "b", "c").map { "https://$it.example.org/{z}/{x}/{y}.png" }, map.tiles())
        assertEquals(true, map.fromSouth)
        val plain = map.copy(url = "https://example.org/{z}/{x}/{y}.png")
        assertEquals(listOf(plain.url) to false, plain.tiles() to plain.fromSouth)
    }

    @Test
    fun nothingIsAddedUntilItIsWhole() {
        val whole = OwnMapForm("我的图", "https://a.example.org/{z}/{x}/{y}.png", "16", "© 某某")
        assertNull(OwnMapForm().map("1"))
        assertNull(OwnMapForm().urlProblem, "nothing typed is not wrong yet")
        for (missing in listOf(whole.copy(name = " "), whole.copy(url = ""), whole.copy(credit = ""), whole.copy(maxZoom = ""), whole.copy(maxZoom = "23"), whole.copy(maxZoom = "0"), whole.copy(url = "http://x"))) {
            assertNull(missing.map("1"), "$missing")
        }
        assertEquals(OwnMap("1", "我的图", "https://a.example.org/{z}/{x}/{y}.png", 16, "© 某某"), assertNotNull(whole.copy(url = " https://a.example.org/\${z}/\${x}/\${y}.png ").map("1")))
    }

    @Test
    fun whatIsKeptComesBackAndABrokenOneTakesNoOtherWithIt() {
        val maps = listOf(OwnMap("1", "带\"引号\"的", "https://a.example.org/{z}/{x}/{y}.png?k=1&l=2", 16, "甲"), OwnMap("2", "乙", "https://{s}.example.org/{z}/{x}/{-y}", 22, "乙"))
        assertEquals(maps, OwnMaps.listed(OwnMaps.text(maps)))
        val text = OwnMaps.text(maps).dropLast(1) + """, 7, {"id": "3"}, {"id": "4", "url": "file:///{z}{x}{y}"}, {"id": "5", "url": "https://b/{z}/{x}/{y}", "max_zoom": 99}]"""
        assertEquals(maps + OwnMap("5", "", "https://b/{z}/{x}/{y}", 18, ""), OwnMaps.listed(text))
        assertEquals("own:1", maps[0].kind)
    }
}
