package org.geocrew.android

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.project.Shapes
import org.maplibre.android.geometry.LatLng

// The team's tasks on the map (protocol v1 14): which show, where their flags stand, and the place of one being given.
class TaskMarksTest {
    private val now = Instant.parse("2026-12-24T10:00:00Z")
    private val point = """{"type": "Point", "coordinates": [116.391, 39.907]}"""

    private fun task(id: String, mine: String? = "sent", geometry: String? = point, more: String = "") = Json.parseToJsonElement(
        """{"id": "$id", "text": "去 $id", ${geometry?.let { "\"geometry\": $it," }.orEmpty()} $more "cancelled": false,
            "assignees": [${listOfNotNull(mine?.let { """{"member": "m1", "me": true, "step": "$it"}""" }, """{"member": "m2", "me": false, "step": "sent"}""").joinToString()}]}""",
    ).jsonObject

    private fun features(vararg tasks: JsonObject): List<JsonObject> =
        taskGeoJson(tasks.toList(), now, { _, _ -> }, 1f).getValue("features").jsonArray.map { it.jsonObject }

    private fun JsonObject.of(key: String) = getValue("properties").jsonObject[key]?.jsonPrimitive?.content

    private fun flags(vararg tasks: JsonObject) = features(*tasks).filter { it.of(TASK_ID) != null }

    @Test
    fun onlyWhatIsStillToDoShows() {
        val shown = flags(
            task("mine"),
            task("my part done", mine = "done"),
            task("others", mine = null),
            task("closed", more = """"closed": true,"""),
            task("taken from me", more = """"gone": true,"""),
            task("hidden", geometry = null),
        )
        assertEquals(listOf("others", "mine"), shown.map { it.of(TASK_ID) }, "the first to do is drawn last, on top")
        assertEquals("去 mine", shown.last().of("name"))
        assertEquals(emptyList(), features())
    }

    @Test
    fun aReportWithSomethingInItIsAskedAboutBeforeItIsDropped() {
        fun waits(mine: String) = reportWaits(Json.parseToJsonElement("""{"assignees": [{"me": true, "step": "done"$mine}]}""").jsonObject)
        assertTrue(waits(""", "waiting": true, "note": "量过了""""))
        assertTrue(waits(""", "waiting": true, "note": "", "files": [{"sha256": "a"}]"""))
        assertFalse(waits(""", "waiting": true, "note": """""))
        assertFalse(waits(""", "note": "量过了""""), "the team has it")
    }

    @Test
    fun aLateOneAndOthersLookDifferentFromMine() {
        val colours = flags(task("mine"), task("others", mine = null), task("late", more = """"due": "2026-12-24T09:59:00Z",""")).associate { it.of(TASK_ID) to it.of("_flag") }
        assertEquals(3, colours.values.toSet().size, "$colours")
        assertFalse(taskLate(task("x", more = """"due": "2026-12-24T10:01:00Z","""), now))
        assertFalse(taskLate(task("x", more = """"due": "2026-12-24T09:00:00Z", "closed": true,"""), now), "what is over is not late")
        assertFalse(taskLate(task("x"), now))
    }

    @Test
    fun aLineAndAnAreaAreDrawnWithTheirFlagOnThem() {
        val ring = """[[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]]"""
        val holed = """{"type": "Polygon", "coordinates": [$ring, [[2, 2], [8, 2], [8, 8], [2, 8], [2, 2]]]}"""
        val got = features(task("area", geometry = holed))
        assertEquals(listOf("Polygon", "Point"), got.map { it.getValue("geometry").jsonObject.getValue("type").jsonPrimitive.content })
        val (x, y) = got.last().getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.content.toDouble() }
        assertTrue(Shapes.inArea(Shapes.Xy(x, y), Json.parseToJsonElement(holed).jsonObject), "($x, $y) is in the hole")
        assertEquals(emptyList(), features(task("nothing", geometry = """{"type": "LineString", "coordinates": []}""")))
    }

    @Test
    fun aNameIsItsFirstWordsAndCutsNoCharacter() {
        fun named(text: String) = taskName(JsonObject(mapOf("text" to kotlinx.serialization.json.JsonPrimitive(text))), 4)
        assertEquals("追到沟口", named("\n  追到沟口  \n再往北"))
        assertEquals("去𠮷野⛰…", named("去𠮷野⛰看看"))
        assertEquals("", named(" \n "))
    }

    @Test
    fun thePlaceOfOneToGive() {
        val points = listOf(LatLng(39.0, 116.0), LatLng(39.5, 116.123456789), LatLng(40.0, 116.0))
        assertNull(pickedPlace(MeasureMode.TASK_POINT, emptyList()))
        assertNull(pickedPlace(MeasureMode.TASK_LINE, points.take(1)))
        assertNull(pickedPlace(MeasureMode.TASK_AREA, points.take(2)))
        assertEquals("""{"type":"Point","coordinates":[116.0,40.0]}""", pickedPlace(MeasureMode.TASK_POINT, points).toString())
        assertEquals("""{"type":"LineString","coordinates":[[116.0,39.0],[116.1234568,39.5],[116.0,40.0]]}""", pickedPlace(MeasureMode.TASK_LINE, points).toString())
        // The ring is closed: the server takes no other.
        assertEquals("""{"type":"Polygon","coordinates":[[[116.0,39.0],[116.1234568,39.5],[116.0,40.0],[116.0,39.0]]]}""", pickedPlace(MeasureMode.TASK_AREA, points).toString())
        // Each tap moves a point, and adds to a line; from a line to a point the last tap stays.
        assertEquals(points.takeLast(1), points.fold(emptyList<LatLng>()) { ps, p -> withPoint(MeasureMode.TASK_POINT, ps, p) })
        assertEquals(points, points.fold(emptyList<LatLng>()) { ps, p -> withPoint(MeasureMode.TASK_AREA, ps, p) })
        assertEquals(points.takeLast(1), pointsFor(MeasureMode.TASK_POINT, points))
        assertEquals(points, pointsFor(MeasureMode.TASK_LINE, points))
    }

    @Test
    fun theWayToALineIsToItsNearestPlace() {
        val line = task("path", geometry = """{"type": "LineString", "coordinates": [[0, 0], [10, 0]]}""")
        val way = wayToTask("北山", line, Shapes.Xy(3.0, 0.001))!!
        assertEquals(Triple("北山", "去 path", 3.0), Triple(way.project, way.name, Math.round(way.longitude * 1e6) / 1e6))
        // 0.001 degree of latitude at the equator: 110.574 km a degree on the ellipsoid.
        assertEquals(110.574, metresTo("北山", line, Shapes.Xy(3.0, 0.001))!!, 0.01)
        assertNull(metresTo("北山", line, null))
        assertNull(wayToTask("北山", task("hidden", geometry = null), null))
    }
}
