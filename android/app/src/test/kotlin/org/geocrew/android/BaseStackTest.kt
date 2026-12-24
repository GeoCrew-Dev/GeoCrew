package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.maps.Credit
import org.geocrew.core.project.maps.MapSource

/** Several maps under one project's layers: which they are, and whom they are credited to. */
class BaseStackTest {
    private val geology = MapSource(id = "g", name = "地质图", url = "https://geo.example.org/{z}/{x}/{y}.png", maxZoom = 16, credit = listOf(Credit("© 甲"), Credit("© 乙")))
    private val satellite = MapSource(id = "s", name = "Satellite", url = "https://api.maptiler.com/{z}/{x}/{y}?key={key}", maxZoom = 20, credit = listOf(Credit("© 乙")), provider = "maptiler")
    private val own = listOf(geology, satellite)
    private val tianditu = Credit("天地图")

    private fun shown(vararg maps: Pair<String, Boolean>) = maps.map { (source, visible) -> BasemapInfo(source, source, "", visible, 1f) }

    @Test
    fun theyAreReadAsTheProjectListsThem() {
        val about = Json.parseToJsonElement(
            """{"basemaps": [{"id": "img", "source": "tianditu:img", "name": "影像", "visible": true, "opacity": 1}, {"id": "b2", "source": "own:g", "name": "地质图", "visible": false, "opacity": 0.4}, {"source": "no id"}]}""",
        ).jsonObject
        assertEquals(listOf(BasemapInfo("img", "tianditu:img", "影像", true, 1f), BasemapInfo("b2", "own:g", "地质图", false, 0.4f)), listedBasemaps(about))
        assertEquals(emptyList(), listedBasemaps(Json.parseToJsonElement("{}").jsonObject))
    }

    @Test
    fun tianditusMapsComeWithTheirLabelsOverThem() {
        assertEquals(listOf("tianditu:cta" to "", "tianditu:ter" to ""), pickedSources("ter", own))
        assertEquals(listOf("own:g" to "地质图"), pickedSources("own:g", own))
        assertEquals("""{"basemaps":[{"source":"own:g","name":"地质图"}]}""", replaceParams(pickedSources("own:g", own)).toString())
    }

    /** What a phone with the version before showed: whichever map it was, its look was kept as img's and its labels' as cia's. */
    @Test
    fun whatTheVersionBeforeShowedStaysAsItLooked() {
        val now = listOf(BasemapInfo("img", "tianditu:img", "", true, 0.4f), BasemapInfo("cia", "tianditu:cia", "", false, 1f))
        assertEquals(
            """{"basemaps":[{"source":"tianditu:cva","name":"","visible":false,"opacity":1.0},{"source":"tianditu:vec","name":"","visible":true,"opacity":0.4}]}""",
            adopted("vec", now, own).toString(),
        )
        assertEquals("""{"basemaps":[{"source":"own:g","name":"地质图","visible":false,"opacity":0.4}]}""", adopted("own:g", listOf(now[0].copy(visible = false), now[1]), own).toString())
        assertNull(adopted("img", now, own))
        assertNull(adopted("own:deleted", now, own), "the imagery showed in its place")
        assertNull(adopted("vec", listOf(BasemapInfo("x", "tianditu:vec", "", true, 1f)), own), "the project has it already")
    }

    @Test
    fun onlyThoseThatShowAreCreditedEachOnce() {
        // The one at the bottom comes first in the list, the one on top is credited first.
        assertEquals(listOf("© 甲", "© 乙", "天地图"), creditsOf(shown("tianditu:img" to true, "own:s" to true, "own:g" to true), own, tianditu).map { it.text })
        assertEquals(listOf("天地图"), creditsOf(shown("tianditu:img" to true, "tianditu:cia" to true, "own:g" to false), own, tianditu).map { it.text })
        assertEquals(emptyList(), creditsOf(shown("tianditu:img" to true, "own:gone" to true), own, tianditu = null))
    }

    @Test
    fun mapTilersLogoShowsWithItsMapWhereverItLies() {
        assertTrue(byMapTiler(shown("own:s" to true, "own:g" to true), own))
        assertFalse(byMapTiler(shown("own:s" to false, "own:g" to true), own))
    }
}
