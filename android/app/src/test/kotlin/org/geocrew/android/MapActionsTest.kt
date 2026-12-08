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

        var answer: String? = null
        override suspend fun track(step: TrackStep): String? {
            calls += "track $step"
            return answer
        }
    }

    private val map = MapActions()
    private val registry = ActionRegistry().apply { map.actions.forEach(::register) }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.AI): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    @Test
    fun theMapsViewToolsAreActionsThatOnlyLook() {
        val views = listOf(MapActions.SHOW_ALL, MapActions.GO_TO, MapActions.NORTH_UP)
        assertEquals(views, map.actions.map { it.spec.id }.take(3))
        assertEquals(setOf(Risk.VIEW), map.actions.filter { it.spec.id in views }.map { it.spec.risk }.toSet(), "they change nothing in the project")
    }

    @Test
    fun theTracksStepsAreActionsThatEditAsItsButtonsDo() {
        val steps = listOf(MapActions.TRACK_START, MapActions.TRACK_PAUSE, MapActions.TRACK_RESUME, MapActions.TRACK_FINISH)
        assertEquals(setOf(Risk.EDIT), map.actions.filter { it.spec.id in steps }.map { it.spec.risk }.toSet(), "as protocol/docs/actions.md has start_track")
        assertEquals(MapActions.NO_MAP, (run(MapActions.TRACK_START) as Outcome.Failed).code)
        val shown = Recorded()
        map.map = shown
        for (step in steps) assertIs<Outcome.Done>(run(step))
        assertEquals(TrackStep.entries.map { "track $it" }, shown.calls, "each step to the map, in turn")
        shown.answer = MapActions.NO_TRACK
        assertEquals(MapActions.NO_TRACK, (run(MapActions.TRACK_PAUSE) as Outcome.Failed).code)
        shown.answer = MapActions.TRACK_ELSEWHERE
        assertEquals(MapActions.TRACK_ELSEWHERE, (run(MapActions.TRACK_START) as Outcome.Failed).code)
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
