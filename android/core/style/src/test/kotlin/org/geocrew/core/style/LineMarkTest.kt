package org.geocrew.core.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Xy

class LineMarkTest {
    private val east = listOf(Xy(0.0, 10.0), Xy(36.0, 10.0))

    @Test
    fun teethStandOnTheRightOfTheWayTheLineWasDrawn() {
        // Going east on paper (y down) the right is south, larger y; drawn the other way round it is north.
        val teeth = LineMark.THRUST.along(east, 1.0)
        assertEquals(10, teeth.size, "36 long, one every 3.6")
        assertTrue(teeth.all { t -> t.ring.maxOf { it.y } == 11.0 && t.ring.minOf { it.y } == 10.0 && t.filled })
        assertTrue(LineMark.THRUST.along(east.reversed(), 1.0).all { t -> t.ring.minOf { it.y } == 9.0 })
        assertTrue(LineMark.THRUST.along(east, 1.0, left = true).all { t -> t.ring.minOf { it.y } == 9.0 })
        // Upright, going down the page (south): the right is west, smaller x.
        assertTrue(LineMark.NORMAL.along(listOf(Xy(5.0, 0.0), Xy(5.0, 24.0)), 1.0).all { t -> Math.abs(t.ring.minOf { it.x } - 4.0) < 1e-9 && !t.filled })
    }

    @Test
    fun arrowsSayWhichWayTheOtherSideWent() {
        // Standing south of a line that goes east and looking over it: right slip has the north side, smaller y, going right, east.
        fun tip(m: LineMark, north: Boolean) = m.along(east, 1.0).filter { s -> (s.ring[0].y < 10) == north }.map { it.ring[1].x - it.ring[0].x }
        assertTrue(tip(LineMark.RIGHT_SLIP, true).all { it > 0 } && tip(LineMark.RIGHT_SLIP, false).all { it < 0 })
        assertTrue(tip(LineMark.LEFT_SLIP, true).all { it < 0 } && tip(LineMark.LEFT_SLIP, false).all { it > 0 })
        // The same whichever way it was drawn, and whatever side was asked for.
        val back = LineMark.RIGHT_SLIP.along(east.reversed(), 1.0, left = true).filter { it.ring[0].y < 10 }
        assertEquals(4, back.size)
        assertTrue(back.all { it.ring[1].x > it.ring[0].x })
    }

    @Test
    fun awkwardLinesAreNoTrouble() {
        assertEquals(1, LineMark.THRUST.along(listOf(Xy(0.0, 0.0), Xy(2.0, 0.0)), 1.0).size)
        for (none in listOf(emptyList(), listOf(Xy(1.0, 1.0)), listOf(Xy(1.0, 1.0), Xy(1.0, 1.0)), listOf(Xy(0.0, 0.0), Xy(0.5, 0.0)))) assertEquals(0, LineMark.THRUST.along(none, 1.0).size)
        assertEquals(0, LineMark.THRUST.along(east, 0.0).size)
        // A corner, doubled points, and a line that goes back on itself: a tooth's foot stays on the line, and nothing is thrown.
        for (t in LineMark.THRUST.along(listOf(Xy(0.0, 0.0), Xy(10.0, 0.0), Xy(10.0, 0.0), Xy(10.0, 10.0)), 1.0)) assertTrue(t.ring.all { it.x in -0.01..11.0 && it.y in -1.1..10.01 })
        LineMark.THRUST.along(listOf(Xy(0.0, 0.0), Xy(10.0, 0.0), Xy(0.0, 0.0)), 1.0)
        assertEquals(5_000, LineMark.NORMAL.along(listOf(Xy(0.0, 0.0), Xy(1e6, 0.0)), 1.0).size)
    }

    @Test
    fun aStyleKeepsPatternsAndMarksAndAClassCanHaveNone() {
        val written = """{"style": {"color": "#112233", "pattern": "limestone", "mark": "thrust", "mark_left": true, "field": "类", "classes": [
            {"value": "甲", "color": "#445566", "pattern": "shale"}, {"value": "乙", "color": "#445566", "pattern": "none", "mark": "none"}, {"value": "丙", "color": "#445566", "mark": "normal", "mark_left": false},
            {"value": "丁", "color": "#445566", "mark": "something new"}]}}"""
        val style = styleOf(Json.parseToJsonElement(written).jsonObject, StyleColor.Black)
        fun look(v: String) = style.drawnFor(Json.parseToJsonElement("""{"类": "$v"}""").jsonObject).let { Triple(it.pattern, it.mark, it.markLeft) }
        assertEquals(Triple("shale", LineMark.THRUST, true), look("甲"))
        assertEquals(Triple(null, null, true), look("乙"))
        assertEquals(Triple("limestone", LineMark.NORMAL, false), look("丙"))
        assertEquals(Triple("limestone", LineMark.THRUST, true), look("丁"))
        assertEquals(style, styleOf(Json.parseToJsonElement("""{"style": ${style.json()}}""").jsonObject, StyleColor.Black))
        assertNull(styleOf(Json.parseToJsonElement("""{"style": {"color": "#112233"}}""").jsonObject, StyleColor.Black).mark)
        assertTrue("mark" !in LayerStyle(StyleColor.Black).json() && "pattern" !in LayerStyle(StyleColor.Black).json())
    }
}
