package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Xy

// Where to go for a task's place. The nearest places on lines are worked out by hand on the ellipsoid's own terms: at
// latitude 60 a degree of longitude is half as long as one of latitude.
class GoalsTest {
    private fun geo(type: String, coordinates: String): JsonObject = Json.parseToJsonElement("""{"type": "$type", "coordinates": $coordinates}""").jsonObject

    private fun assertNear(x: Double, y: Double, got: Xy?) {
        assertEquals(x, got!!.x, 1e-9)
        assertEquals(y, got.y, 1e-9)
    }

    @Test
    fun aPointIsItselfAndOfSeveralTheNearest() {
        assertEquals(Xy(116.391, 39.907), Goals.of(geo("Point", "[116.391, 39.907, 52.5]"), Xy(0.0, 0.0)))
        // At 60 north, 1.5 degrees east is nearer than 1 degree north.
        assertEquals(Xy(11.5, 60.0), Goals.of(geo("MultiPoint", "[[10, 61], [11.5, 60]]"), Xy(10.0, 60.0)))
        assertEquals(Xy(-179.9, 10.0), Goals.of(geo("MultiPoint", "[[179.0, 10], [-179.9, 10]]"), Xy(179.8, 10.0)))
    }

    @Test
    fun aLineIsMetWhereItIsNearest() {
        // Along the equator: straight south onto the line, not to its start nor its middle.
        assertNear(3.0, 0.0, Goals.of(geo("LineString", "[[0, 0], [10, 0], [10, 10]]"), Xy(3.0, 0.001)))
        assertNear(10.0, 7.0, Goals.of(geo("MultiLineString", "[[[0, 0], [10, 0]], [[10, 5], [10, 9]]]"), Xy(10.5, 7.0)))
        // Past its end, the end.
        assertNear(10.0, 0.0, Goals.of(geo("LineString", "[[0, 0], [10, 0]]"), Xy(12.0, 1.0)))
        // At 60 north along the line from (0, 60) to (2, 61): in lengths it runs 45 degrees, from (0, 0) to (1, 1); from one
        // degree east, half in length, the foot is a quarter up it.
        assertNear(0.5, 60.25, Goals.of(geo("LineString", "[[0, 60], [2, 61]]"), Xy(1.0, 60.0)))
        // Over the 180 degree meridian.
        val over = Goals.of(geo("LineString", "[[179, 0], [-179, 0]]"), Xy(-179.5, 0.001))!!
        assertEquals(0.0, Math.IEEEremainder(over.x + 179.5, 360.0), 1e-9)
        // A side of no length.
        assertNear(5.0, 5.0, Goals.of(geo("LineString", "[[5, 5], [5, 5]]"), Xy(0.0, 0.0)))
        assertNull(Goals.of(geo("LineString", "[]"), Xy(0.0, 0.0)))
        assertNull(Goals.of(null, Xy(0.0, 0.0)))
    }

    @Test
    fun anAreaIsEnteredNotStoodBeforeItsHole() {
        val holed = geo("Polygon", "[[[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]], [[4, 4], [6, 4], [6, 6], [4, 6], [4, 4]]]")
        val goal = Goals.of(holed, Xy(-5.0, 5.0))!!
        assertEquals(true, Shapes.inArea(goal, holed), "$goal is in the hole or outside")
        assertEquals(Xy(1.0, 1.0), Goals.of(holed, Xy(1.0, 1.0)), "there already")
        assertEquals(goal, Goals.of(holed, Xy(5.0, 5.0)), "in the hole is not in it")
        assertEquals(goal, Goals.of(holed), "without a position, a place in it")
    }
}
