package org.geocrew.android

import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.android.geometry.LatLng

class GuidingTest {
    // What a map app reads out of the link: its parameters, unescaped.
    private fun read(link: String): Map<String, String> =
        link.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    /** Each app is told that the position is a true one, to shift it itself; a name with marks of a link's own stays one name. */
    @Test
    fun carMapsGetTheTruePositionAndSayItIsOne() {
        val name = "J3&dev=0 北坡+#1|latlng:1,2"
        val amap = CarMap.AMAP.link(name, 114.3, 0.00001)
        assertEquals("amapuri://route/plan/", amap.substringBefore('?'))
        assertEquals(
            mapOf("sourceApplication" to "GeoCrew", "dlat" to "0.0000100", "dlon" to "114.3000000", "dname" to name, "dev" to "1", "t" to "0"),
            read(amap),
        )
        val baidu = CarMap.BAIDU.link(name, -70.25, -33.5)
        assertEquals("baidumap://map/navi", baidu.substringBefore('?'))
        assertEquals(mapOf("location" to "-33.5000000,-70.2500000", "query" to name, "coord_type" to "wgs84", "src" to "andr.geocrew.geocrew"), read(baidu))
        for (link in listOf(amap, baidu)) assertFalse(' ' in link || '+' in link || '#' in link, link)
    }

    @Test
    fun theLineGoesTheShortWayAndOnlyWithBothItsEnds() {
        fun ends(json: String) = Json.parseToJsonElement(json).jsonObject.getValue("features").jsonArray.map { f ->
            f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { c -> c.jsonArray.map { it.jsonPrimitive.double } }
        }
        val guide = Guide("测区", "P1", 179.5, -16.0)
        assertEquals(emptyList(), ends(guideGeoJson(guide, null)))
        assertEquals(emptyList(), ends(guideGeoJson(null, LatLng(30.0, 114.0))))
        assertEquals(listOf(listOf(listOf(178.0, -17.0), listOf(179.5, -16.0))), ends(guideGeoJson(guide, LatLng(-17.0, 178.0))))
        assertEquals(listOf(listOf(listOf(-179.5, -17.0), listOf(-180.5, -16.0))), ends(guideGeoJson(guide, LatLng(-17.0, -179.5))), "one degree west over the meridian")
    }
}
