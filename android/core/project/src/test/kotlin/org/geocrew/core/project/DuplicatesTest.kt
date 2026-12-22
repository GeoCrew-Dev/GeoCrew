package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class DuplicatesTest {
    private fun g(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun anAreaFromAnotherCornerOrTheOtherWayIsTheSameButALineReversedIsNot() {
        val area = Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.6]]]}"""))
        val fromAnotherCorner = Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[[114.31, 30.61], [114.3, 30.6], [114.31, 30.6], [114.31, 30.61]]]}"""))
        val otherWay = Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.61], [114.31, 30.6], [114.3, 30.6]]]}"""))
        assertEquals(area, fromAnotherCorner)
        assertEquals(area, otherWay)
        val moved = Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.6100001], [114.3, 30.6]]]}"""))
        assertNotEquals(area, moved, "a ten-millionth of a degree off is another shape")
        val line = Duplicates.shape(g("""{"type": "LineString", "coordinates": [[114, 30], [114.5, 30.5]]}"""))
        assertNotEquals(line, Duplicates.shape(g("""{"type": "LineString", "coordinates": [[114.5, 30.5], [114, 30]]}""")))
        assertEquals(line, Duplicates.shape(g("""{"type": "LineString", "coordinates": [[114.0, 30.0], [114.5, 30.50]]}""")), "1 and 1.0 are one number")
    }

    @Test
    fun heightsZeroSignsAndValuesCount() {
        val point = Duplicates.shape(g("""{"type": "Point", "coordinates": [0.0, 30.0, 12.5]}"""))
        assertEquals(point, Duplicates.shape(g("""{"type": "Point", "coordinates": [-0.0, 30, 12.5]}""")), "0 and -0 are one")
        assertNotEquals(point, Duplicates.shape(g("""{"type": "Point", "coordinates": [0.0, 30.0, 12.6]}""")), "another height")
        assertNotEquals(point, Duplicates.shape(g("""{"type": "MultiPoint", "coordinates": [[0.0, 30.0, 12.5]]}""")), "another kind of shape")
        assertNull(Duplicates.shape(null))
        assertEquals(
            Duplicates.values(mapOf("深度" to JsonPrimitive(3), "备注" to JsonNull)),
            Duplicates.values(mapOf("深度" to JsonPrimitive(3.0))),
        )
        assertNotEquals(Duplicates.values(mapOf("名称" to JsonPrimitive("3"))), Duplicates.values(mapOf("名称" to JsonPrimitive("3.0"))), "text is as written")
        assertNotEquals(Duplicates.values(mapOf("名称" to JsonPrimitive(""))), Duplicates.values(emptyMap()), "empty text is a value")
    }

    @Test
    fun aRingOfManyThousandCornersIsComparedWithoutBeingCopiedForEach() {
        // A lake shore of 20,000 corners, drawn from corner 0 and, the other way round, from corner 7,777.
        val n = 20_000
        fun at(k: Int): String { val a = 2 * Math.PI * k / n; return "[${114 + Math.cos(a) / 100},${30 + Math.sin(a) / 100}]" }
        val one = (0..n).joinToString(",") { at(it % n) }
        val other = (0..n).joinToString(",") { at((7_777 - it + 2 * n) % n) }
        assertEquals(
            Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[$one]]}""")),
            Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[$other]]}""")),
        )
    }

    @Test
    fun aRingThatPassesItsLowestCornerTwiceIsReadTheSameFromEither() {
        // Two loops joined at (0, 0): both starts there are lowest, so what comes after them decides.
        val one = Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[[0, 0], [1, 2], [2, 1], [0, 0], [3, 5], [5, 3], [0, 0]]]}"""))
        val other = Duplicates.shape(g("""{"type": "Polygon", "coordinates": [[[0, 0], [3, 5], [5, 3], [0, 0], [1, 2], [2, 1], [0, 0]]]}"""))
        assertEquals(one, other)
    }
}
