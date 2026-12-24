package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.edit.Editing
import org.geocrew.core.geology.Figure
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.report.Glyph
import org.geocrew.core.report.Glyphs
import org.geocrew.core.report.Picture
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Sections cut across a map drawn here: a slope rising to the east, two units, a fault and attitudes (ADR 0027). */
@RunWith(AndroidJUnit4::class)
class CutActionsTest : AnalysisBench("cut") {
    private val exports = File(outside, "导出")

    // One layer is edited at a time.
    private fun add(layer: String, vararg rows: Pair<String, String>, begin: Boolean = true) {
        if (begin) done(run(Editing.START, """{"layer": "$layer"}"""))
        for ((geometry, properties) in rows) done(run(Editing.ADD, """{"layer": "$layer", "geometry": $geometry, "properties": {$properties}}"""))
        done(run(Editing.SAVE_ALL))
    }

    private fun box(west: Double, east: Double) = """{"type": "Polygon", "coordinates": [[[$west, 40.001], [$east, 40.001], [$east, 40.004], [$west, 40.004], [$west, 40.001]]]}"""
    private fun line(vararg places: Pair<Double, Double>) = """{"type": "LineString", "coordinates": [${places.joinToString { (x, y) -> "[$x, $y]" }}]}"""

    @Before
    fun map() {
        val hands = object : ReportHands {
            override fun glyphs() = Glyphs { _, _ -> Glyph(0.5, listOf(listOf(Xy(0.0, 0.0), Xy(0.5, 0.0), Xy(0.5, -1.0)))) }
            override fun picture(figure: Figure) = Picture(10, 10, png = true) { byteArrayOf(1, 2, 3) }
            override fun photo(file: File, pixels: Int): Picture? = null
            override fun code(text: String): List<BooleanArray>? = null
        }
        CutActions(workspace, exports, hands, { t, s, _ -> t.length * s * 0.6 }, registry).actions.forEach(registry::register)
        done(run(Workspace.CREATE, """{"name": "图切", "language": "zh"}"""))
        // 10 a column, whose middles are 0.001° apart.
        val dem = File(outside, "高程.asc")
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" + "100 110 120 130 140\n".repeat(5))
        File(outside, "高程.prj").writeText("""GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""")
        done(run(RasterActions.ADD, """{"path": ${JsonPrimitive(dem.path)}}"""))
        for ((name, kind) in listOf("地层" to "polygon", "断层" to "line", "剖面线" to "line", "产状" to "point")) {
            done(run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "field-$kind"}"""))
            done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": "号", "type": "string"}"""))
            for (f in listOf("向", "角")) done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": "$f", "type": "real"}"""))
        }
        add("地层", box(116.0, 116.002) to "\"号\": \"灰岩\"", box(116.002, 116.004) to "\"号\": \"砂岩\"")
        add("断层", line(116.003 to 40.0, 116.003 to 40.005) to "\"号\": \"F1\", \"向\": 90, \"角\": 60")
        add("剖面线", line(116.0005 to 40.0025, 116.0045 to 40.0025) to "\"号\": \"A\"")
        // North of the line, striking north: it comes straight down. One is far off, one has no dip.
        fun point(y: Double) = """{"type": "Point", "coordinates": [116.0015, $y]}"""
        add("产状", point(40.0027) to "\"向\": 270, \"角\": 30", point(40.0045) to "\"向\": 90, \"角\": 30", point(40.0026) to "\"向\": 90")
    }

    private val whole = """"line": "剖面线", "raster": "高程", "units": "地层", "unit_field": "号", "faults": "断层", "fault_field": "号", "fault_direction": "向", "fault_dip": "角", "attitudes": "产状", "direction": "向", "dip": "角""""
    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double
    private fun JsonObject.rows(key: String) = getValue(key).jsonArray.map { it.jsonObject }

    @Test
    fun aSectionHoldsWhatTheMapHasThere() {
        val s = done(run(CutActions.CUT, "{$whole}"))
        // 0.004° of the parallel of 40.0025°: 85 393 m to a degree on the ellipsoid.
        val length = s.number("length")
        assertEquals(341.6, length, 0.2)
        assertTrue(abs(s.number("azimuth") - 90) < 0.05)
        assertEquals(100.0, s.number("lowest"), 0.05)
        assertEquals(140.0, s.number("highest"), 0.05)
        assertEquals(listOf("灰岩", "砂岩"), s.rows("units").map { it.getValue("name").jsonPrimitive.contentOrNull })
        assertEquals(length * 1.5 / 4, s.rows("units")[0].number("to"), 0.1)
        assertEquals(length * 3.5 / 4, s.rows("units")[1].number("to"), 0.1)
        val fault = s.rows("faults").single()
        assertEquals(length * 2.5 / 4, fault.number("at"), 0.1)
        assertEquals(125.0, fault.number("height"), 0.1)
        assertEquals(60.0, fault.number("apparent_dip"), 0.05)
        val attitude = s.rows("attitudes").single()
        assertEquals(length / 4, attitude.number("at"), 0.1)
        assertEquals(22.2, attitude.number("away"), 0.2)
        assertEquals(30.0, attitude.number("apparent_dip"), 0.05)
        assertEquals(1.0, s.number("too_far"))
        assertEquals(1.0, s.number("no_plane"))
        // East of the second unit there is none.
        val gap = s.rows("problems").single()
        assertEquals("no_unit", gap.getValue("what").jsonPrimitive.contentOrNull)
        assertEquals(length, gap.number("to"), 0.01)
        // From as far as asked.
        assertEquals(2, done(run(CutActions.CUT, "{$whole, \"reach\": 300}")).rows("attitudes").size)
    }

    @Test
    fun whatThePageReadsIsTheWholeSection() {
        val rounded = done(run(CutActions.CUT, "{$whole}"))
        assertTrue("ground" !in rounded && CutNumbers.read(rounded) == null)
        val made = assertNotNull(CutNumbers.read(done(run(CutActions.CUT, "{$whole, \"whole\": true}"))))
        val s = made.section
        assertEquals(rounded.number("length"), s.line.length, 0.005)
        // 601 places along it, one end to the other.
        assertEquals(601, s.ground.size)
        assertEquals(125.0, s.height(s.boundaries.single().at)!!, 0.1)
        assertEquals(270.0 to 30.0, s.attitudes.single().plane.let { it.dipDirection to it.dip })
        assertEquals(listOf("灰岩", "砂岩"), s.units.map { it.rock })
        assertEquals(listOf(1, 1), listOf(made.far, made.none))
        val notes = CutTexts.notes(made, 2, zh = true).map { it.text }
        assertTrue(notes.any { "没有地层面" in it } && notes.any { "高度放大了 2 倍" in it } && notes.any { it.startsWith("1 个产状") } && notes.any { it.startsWith("1 个点") }, notes.toString())
        // Taken for strikes it dips north, and its strike runs along the line and never meets it; far off counts as well.
        val struck = assertNotNull(CutNumbers.read(done(run(CutActions.CUT, "{$whole, \"strike\": true, \"reach\": 300, \"whole\": true}"))))
        assertEquals(0 to 2, struck.section.attitudes.size to struck.far)
    }

    @Test
    fun aSectionIsDrawnIntoAFile() {
        fun file(more: String) = File(done(run(CutActions.DRAW, "{$whole$more}")).getValue("path").jsonPrimitive.content)
        val svg = file(", \"format\": \"svg\", \"high\": 2, \"name\": \"A 线\"")
        assertTrue(svg.name.startsWith("图切-A 线 图切剖面"), svg.name)
        svg.readText().let { t -> for (w in listOf("灰岩", "砂岩", "F1", "270°∠30°", "高度放大了 2 倍")) assertTrue(w in t, w) }
        assertEquals("%PDF-", file("").readBytes().decodeToString(0, 5))
        assertEquals(CutActions.TOO_LARGE, failure(run(CutActions.DRAW, "{$whole, \"scale\": 10}")))
        // Read from what is saved: with edits that are not, neither draws nor counts as if they were not there.
        done(run(Editing.ADD, """{"layer": "断层", "geometry": ${line(116.001 to 40.0, 116.001 to 40.005)}, "properties": {}}"""))
        assertEquals("unsaved", failure(run(CutActions.CUT, "{$whole}")))
        assertEquals("unsaved", failure(run(CutActions.DRAW, "{$whole}")))
        assertTrue(exports.listFiles()!!.size == 2)
    }

    @Test
    fun whatStandsInTheWayIsSaid() {
        assertEquals(ReportActions.NO_LAYER, failure(run(CutActions.CUT, """{"line": "没有", "raster": "高程"}""")))
        assertEquals(ReportActions.NO_LAYER, failure(run(CutActions.CUT, """{"line": "剖面线", "raster": "没有"}""")))
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(CutActions.CUT, """{"line": "剖面线", "raster": "高程", "units": "地层"}""")))
        assertEquals(AnalysisActions.NO_FIELD, failure(run(CutActions.CUT, """{"line": "剖面线", "raster": "高程", "units": "地层", "unit_field": "没有"}""")))
        assertEquals(AnalysisActions.NO_LINES, failure(run(CutActions.CUT, """{"line": "产状", "raster": "高程"}""")))
        add("剖面线", line(116.004 to 40.0025, 116.02 to 40.0025) to "\"号\": \"B\"", begin = false)
        assertEquals(CutActions.MANY_LINES, failure(run(CutActions.CUT, """{"line": "剖面线", "raster": "高程"}""")))
        add("剖面线", """{"type": "MultiLineString", "coordinates": [[[116.001, 40.002], [116.002, 40.002]], [[116.003, 40.002], [116.004, 40.002]]]}""" to "\"号\": \"C\"", begin = false)
        assertEquals(CutActions.IN_PARTS, failure(run(CutActions.CUT, """{"line": "剖面线", "fid": 3, "raster": "高程"}""")))
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(CutActions.CUT, """{"line": "剖面线", "fid": 1, "raster": "高程", "faults": "断层", "fault_dip": "角"}""")))
        // Most of the second lies off the raster.
        val off = done(run(CutActions.CUT, """{"line": "剖面线", "fid": 2, "raster": "高程"}"""))
        assertEquals("no_height", off.rows("problems").single().getValue("what").jsonPrimitive.contentOrNull)
    }
}
