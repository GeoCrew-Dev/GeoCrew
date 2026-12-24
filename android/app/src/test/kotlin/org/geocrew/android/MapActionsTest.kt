package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

        var read: Double? = 12.5
        override suspend fun measure(mode: MeasureMode, points: List<Pair<Double, Double>>): Double? {
            calls += "measure $mode $points"
            return read
        }

        override suspend fun guide(longitude: Double, latitude: Double, name: String) {
            calls += "guide $longitude $latitude '$name'"
        }

        var answer: String? = null
        override suspend fun track(step: TrackStep): String? {
            calls += "track $step"
            return answer
        }

        override suspend fun walk(layer: String, fid: Long, backwards: Boolean): Boolean {
            calls += "walk $layer $fid $backwards"
            return fid == 3L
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
    fun aLineIsWalkedFromEitherEnd() {
        assertEquals(MapActions.NO_MAP, (run(MapActions.WALK, """{"layer": "路线", "fid": 3}""") as Outcome.Failed).code)
        val shown = Recorded()
        map.map = shown
        assertIs<Outcome.Done>(run(MapActions.WALK, """{"layer": "路线", "fid": 3}"""))
        assertEquals(MapActions.NO_LINE, (run(MapActions.WALK, """{"layer": "点", "fid": 4, "backwards": true}""") as Outcome.Failed).code)
        assertEquals(listOf("walk 路线 3 false", "walk 点 4 true"), shown.calls)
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

    @Test
    fun aMeasurementIsShownOnTheMapAndReadBack() {
        assertEquals(Risk.VIEW, map.actions.single { it.spec.id == MapActions.MEASURE }.spec.risk, "measuring changes nothing in the project")
        val line = """{"kind": "distance", "points": [[116.39, 39.91], [116.4, 39.92]]}"""
        assertEquals(MapActions.NO_MAP, (run(MapActions.MEASURE, line) as Outcome.Failed).code)
        val shown = Recorded()
        map.map = shown
        val done = assertIs<Outcome.Done>(run(MapActions.MEASURE, line))
        assertEquals(12.5, done.output.jsonObject["metres"]?.jsonPrimitive?.double)
        assertEquals(listOf("measure DISTANCE [(116.39, 39.91), (116.4, 39.92)]"), shown.calls)
        val area = run(MapActions.MEASURE, """{"kind": "area", "points": [[116.39, 39.91], [116.4, 39.92], [116.4, 39.91]]}""")
        assertEquals(12.5, assertIs<Outcome.Done>(area).output.jsonObject["square_metres"]?.jsonPrimitive?.double)
        val azimuth = run(MapActions.MEASURE, """{"kind": "azimuth", "points": [[116.39, 39.91], [116.4, 39.92]]}""")
        assertEquals(12.5, assertIs<Outcome.Done>(azimuth).output.jsonObject["degrees"]?.jsonPrimitive?.double)
        assertEquals(3, shown.calls.size)

        // A drawing on the map stays as it is.
        shown.read = null
        assertEquals(MapActions.BUSY, (run(MapActions.MEASURE, line) as Outcome.Failed).code)
    }

    @Test
    fun theWayToAPlaceIsShownOnTheMap() {
        assertEquals(Risk.VIEW, map.actions.single { it.spec.id == MapActions.GUIDE }.spec.risk, "it changes nothing in the project")
        assertEquals(MapActions.NO_MAP, (run(MapActions.GUIDE, """{"longitude": 116.39, "latitude": 39.91}""") as Outcome.Failed).code)
        val shown = Recorded()
        map.map = shown
        assertIs<Outcome.Done>(run(MapActions.GUIDE, """{"longitude": 116.39, "latitude": 39.91, "name": "P1"}"""))
        assertIs<Outcome.Done>(run(MapActions.GUIDE, """{"longitude": 116.39, "latitude": 39.91}"""))
        assertEquals(MapActions.INVALID, (run(MapActions.GUIDE, """{"longitude": 200, "latitude": 39.91}""") as Outcome.Failed).code)
        assertEquals(listOf("guide 116.39 39.91 'P1'", "guide 116.39 39.91 ''"), shown.calls)
    }

    @Test
    fun aMeasurementThatCannotBeMadeIsNotShown() {
        val shown = Recorded()
        map.map = shown
        for (wrong in listOf(
            """{"kind": "area", "points": [[116.39, 39.91], [116.4, 39.92]]}""",
            """{"kind": "azimuth", "points": [[116.39, 39.91], [116.4, 39.92], [116.4, 39.91]]}""",
            """{"kind": "distance", "points": [[116.39, 39.91], [200, 39.92]]}""",
            """{"kind": "distance", "points": [[116.39, 39.91], [116.4]]}""",
        )) {
            assertEquals(MapActions.INVALID, (run(MapActions.MEASURE, wrong) as Outcome.Failed).code, wrong)
        }
        assertEquals(emptyList<String>(), shown.calls)
    }
}
