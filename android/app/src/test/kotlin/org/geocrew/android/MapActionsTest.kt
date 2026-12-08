package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.Risk

class MapActionsTest {
    private class Recorded : MapControl {
        val calls = mutableListOf<String>()
        override suspend fun showAll() {
            calls += "all"
        }

        override suspend fun goTo(longitude: Double, latitude: Double, zoom: Double?) {
            calls += "go $longitude $latitude $zoom"
        }

        override suspend fun northUp() {
            calls += "north"
        }
    }

    private val map = MapActions()
    private val registry = ActionRegistry().apply { map.actions.forEach(::register) }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.AI): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    @Test
    fun theMapsViewToolsAreActionsThatOnlyLook() {
        assertEquals(listOf(MapActions.SHOW_ALL, MapActions.GO_TO, MapActions.NORTH_UP), map.actions.map { it.spec.id })
        assertEquals(setOf(Risk.VIEW), map.actions.map { it.spec.risk }.toSet(), "they change nothing in the project")
    }

    @Test
    fun withNoMapOnTheScreenTheyFail() {
        assertEquals(MapActions.NO_MAP, (run(MapActions.NORTH_UP) as Outcome.Failed).code)
    }

    @Test
    fun theyMoveTheMapOnTheScreen() {
        val shown = Recorded()
        map.map = shown
        assertIs<Outcome.Done>(run(MapActions.SHOW_ALL))
        assertIs<Outcome.Done>(run(MapActions.GO_TO, """{"longitude": 116.39, "latitude": 39.91}"""))
        assertIs<Outcome.Done>(run(MapActions.GO_TO, """{"longitude": -70.5, "latitude": -33, "zoom": 12}"""))
        assertIs<Outcome.Done>(run(MapActions.NORTH_UP, caller = Caller.USER))
        assertEquals(listOf("all", "go 116.39 39.91 null", "go -70.5 -33.0 12.0", "north"), shown.calls)
    }

    @Test
    fun aPlaceOffTheEarthGoesNowhere() {
        val shown = Recorded()
        map.map = shown
        assertEquals(MapActions.INVALID, (run(MapActions.GO_TO, """{"longitude": 200, "latitude": 39}""") as Outcome.Failed).code)
        assertEquals(MapActions.INVALID, (run(MapActions.GO_TO, """{"longitude": 116, "latitude": -91}""") as Outcome.Failed).code)
        assertEquals(MapActions.INVALID, (run(MapActions.GO_TO, """{"longitude": 116, "latitude": 39, "zoom": 30}""") as Outcome.Failed).code)
        assertIs<Outcome.Invalid>(run(MapActions.GO_TO, """{"longitude": "东经116度", "latitude": 39}"""))
        assertIs<Outcome.Invalid>(run(MapActions.GO_TO, """{"latitude": 39}"""), "both are needed")
        assertEquals(emptyList<String>(), shown.calls, "the map stays where it was")
    }
}
