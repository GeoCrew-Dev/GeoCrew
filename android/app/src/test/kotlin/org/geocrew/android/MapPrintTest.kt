package org.geocrew.android

import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.PrintLayout
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.storage.Workspace

/** Which sheets a map on paper comes to, over ground laid out on a plane by hand. */
class MapPrintTest {
    // Ground as large as it is at 30 degrees north, turned 1.5 degrees, as a zone's edge is.
    private val r = Math.toRadians(1.5)
    private fun there(x: Double, y: Double) = ((x - 114) * 96_486.0 to (y - 30) * 110_853.0).let { (e, n) -> Xy(500_000 + e * cos(r) + n * sin(r), 3_320_000 - e * sin(r) + n * cos(r)) }
    private fun move(from: String, to: String, xy: DoubleArray): DoubleArray = DoubleArray(xy.size).also { out ->
        val times = if ("FEET" in from + to) 3.28 else 1.0
        for (i in xy.indices step 2) {
            val p = if (from == "EPSG:4490") there(xy[i], xy[i + 1]) else error("only this way here")
            out[i] = p.x * times
            out[i + 1] = p.y * times
        }
    }

    private var asked = ArrayList<String>()
    private var fids = "1, 2"
    private fun printer() = MapPrint(null, { id, params ->
        asked += "$id $params"
        val answer = when (id) {
            Workspace.CURRENT -> """{"layers": [{"name": "露头", "geometry": "POINT", "visible": true}, {"name": "藏起来的", "geometry": "POINT", "visible": false}, {"name": "表", "geometry": "NONE", "visible": true}]}"""
            Workspace.IN_VIEW -> """{"fids": [$fids]}"""
            Workspace.FEATURES -> """{"fields": [{"name": "点名", "type": "string"}], "features": [
                {"id": 1, "geometry": {"type": "Point", "coordinates": [114.0, 30.0]}, "properties": {"点名": "D001"}},
                {"id": 2, "geometry": {"type": "Polygon", "coordinates": [[[114.1, 30.1], [114.12, 30.1], [114.12, 30.11], [114.1, 30.1]]]}, "properties": {"点名": ""}}, {"id": 3, "geometry": null, "properties": {}}]}"""
            else -> """{"name": "CGCS2000 / 3-degree Gauss-Kruger CM 114E", "projected": true}"""
        }
        Outcome.Done(Json.parseToJsonElement(answer) as JsonObject)
    }, ::move)

    // Some 1.9 km by 3.3 km, as a phone on its end shows.
    private val place = PrintPlace("P", MapPrintActions.cornersOf(listOf(114.00, 30.00, 114.02, 30.03)), 14.0)

    @Test
    fun oneSheetHoldsWhatThePhoneShows() = runBlocking {
        val plan = printer().plan(place, PrintLayout())
        val sheet = plan.leaves.single().sheet
        assertEquals("EPSG:4547", plan.srs)
        assertEquals(false, sheet.landscape)
        for ((x, y) in place.corners) assertTrue(sheet.ground.contains(there(x, y)))
        assertEquals(sheet.scale, plan.fits)
        assertEquals(14.0, plan.zoom)
        assertEquals(listOf("露头"), plan.shown.map { (it["name"] as kotlinx.serialization.json.JsonPrimitive).content }, "no hidden layer, no table")
        // At twice as large a scale it holds the middle, and what would hold it all is still told.
        val part = printer().plan(place, PrintLayout(scale = sheet.scale / 2))
        assertEquals(sheet.scale / 2 to sheet.scale, part.leaves.single().sheet.scale to part.fits)
    }

    @Test
    fun aGridCoversItAndAFeatureGetsASheetByItsName() = runBlocking {
        val grid = printer().plan(place, PrintLayout(scale = 5000, split = PrintLayout.Split.GRID))
        assertTrue(grid.leaves.size > 1)
        for ((x, y) in place.corners) assertTrue(grid.leaves.any { it.sheet.ground.contains(there(x, y)) })
        assertNull(grid.zoom, "names show as far in as the paper is, not the screen")
        val each = printer().plan(place, PrintLayout(split = PrintLayout.Split.FEATURES, layer = "露头"))
        assertEquals(listOf("D001", "#2"), each.leaves.map { it.name }, "one without a name goes by its number, one without a place gets no sheet")
        assertTrue(each.leaves[0].sheet.ground.contains(there(114.0, 30.0)))
    }

    @Test
    fun whatCannotBePrintedIsSaidWithWhy() = runBlocking {
        fun why(place: PrintPlace = this@MapPrintTest.place, layout: PrintLayout) = assertFailsWith<Unprinted> { runBlocking { printer().plan(place, layout) } }.let { it.code to it.count }
        assertEquals(MapPrintActions.TOO_WIDE to 0L, why(PrintPlace("P", MapPrintActions.cornersOf(listOf(100.0, 20.0, 130.0, 40.0)), 3.0), PrintLayout()))
        assertEquals(MapPrintActions.OUTSIDE to 0L, why(PrintPlace("P", MapPrintActions.cornersOf(listOf(10.0, 87.0, 11.0, 88.0)), 3.0), PrintLayout()))
        assertEquals(MapPrintActions.NO_SCALE to 0L, why(layout = PrintLayout(split = PrintLayout.Split.GRID)))
        assertEquals(MapPrintActions.TOO_MANY, why(layout = PrintLayout(scale = 100, split = PrintLayout.Split.GRID)).first)
        assertEquals(MapPrintActions.BAD_CRS to 0L, why(layout = PrintLayout(srs = "FEET")), "in feet the scale would be wrong")
        assertEquals(MapPrintActions.NO_FEATURES to 0L, why(layout = PrintLayout(split = PrintLayout.Split.FEATURES)))
        fids = ""
        assertEquals(MapPrintActions.NO_FEATURES to 0L, why(layout = PrintLayout(split = PrintLayout.Split.FEATURES, layer = "露头")))
        fids = (1..201).joinToString()
        assertEquals(MapPrintActions.TOO_MANY to 201L, why(layout = PrintLayout(split = PrintLayout.Split.FEATURES, layer = "露头")))
    }
}
