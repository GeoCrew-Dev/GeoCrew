package org.geocrew.core.project.maps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MapTilerTest {
    @Test
    fun whatTheServiceSaysOfItsTilesIsRead() {
        val told = assertNotNull(
            TileJson.read(
                """{"tilejson":"2.2.0","tiles":["https://api.maptiler.com/x?key=k"],"minzoom":0,"maxzoom":19.0,
                "attribution":"<a href=\"https://www.maptiler.com/copyright/\" target=\"_blank\">&copy; MapTiler</a> <a target='_blank' href='https://www.openstreetmap.org/copyright'>&copy; <b>OpenStreetMap</b>\n contributors</a> &amp; Others"}""",
            ),
        )
        assertEquals(0 to 19, told.minZoom to told.maxZoom)
        assertEquals(
            listOf(Credit("© MapTiler", "https://www.maptiler.com/copyright/"), Credit("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright"), Credit("& Others")),
            told.credit,
        )
        for (other in listOf("", "<html>sign in</html>", "[]", "{}", """{"error":"Invalid key"}""")) assertNull(TileJson.read(other), other)
        assertEquals(TileJson(null, 22, emptyList()), TileJson.read("""{"tiles":[],"minzoom":"x","maxzoom":400,"attribution":null}"""))
        assertEquals(listOf(Credit("X")), TileJson.credits("<a href=\"http://insecure\">X</a>"))
    }

    @Test
    fun itsCreditIsAlwaysWhole() {
        val bare = MapTiler.source("1", "卫星", MapTiler.Style.SATELLITE, TileJson(null, null, emptyList()))
        assertEquals(listOf("© MapTiler", "© OpenStreetMap contributors"), bare.credit.map { it.text })
        assertEquals(18 to 512, bare.maxZoom to bare.tileSize)
        val told = MapTiler.source("1", "街道", MapTiler.Style.STREETS, TileJson(0, 22, listOf(Credit("© MapTiler", "https://a"), Credit("© 某某"))))
        assertEquals(listOf("© MapTiler", "© 某某", "© OpenStreetMap contributors"), told.credit.map { it.text })
        assertEquals(listOf("https://api.maptiler.com/maps/streets-v4/{z}/{x}/{y}@2x.png?key=abcdefgh"), told.tiles(listOf("abcdefgh")))
        assertEquals(MapTiler.ID, told.keyName)
        assertNull(MapSource.problem(told.url))
    }

    @Test
    fun whatCannotBeAKeyIsNotSent() {
        for (fine in listOf("get_your_own_OpIi9ZULNHzrESv6T2vL", "a-b_C123")) assertEquals(true, MapTiler.isKey(fine), fine)
        for (wrong in listOf("", "short", "has space in it", "https://api.maptiler.com/?key=abcdefgh", "钥匙钥匙钥匙钥匙")) assertEquals(false, MapTiler.isKey(wrong), wrong)
    }
}
