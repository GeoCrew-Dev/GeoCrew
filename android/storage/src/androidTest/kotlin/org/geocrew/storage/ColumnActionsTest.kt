package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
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

/** Columns of boreholes read from a layer and drawn into files (ADR 0027). */
@RunWith(AndroidJUnit4::class)
class ColumnActionsTest : AnalysisBench("columns") {
    private val exports = File(outside, "导出")

    @Before
    fun more() {
        val hands = object : ReportHands {
            override fun glyphs() = Glyphs { _, _ -> Glyph(0.5, listOf(listOf(Xy(0.0, 0.0), Xy(0.5, 0.0), Xy(0.5, -1.0)))) }
            override fun picture(figure: Figure) = Picture(10, 10, png = true) { byteArrayOf(1, 2, 3) }
            override fun photo(file: File, pixels: Int): Picture? = null
            override fun code(text: String): List<BooleanArray>? = null
        }
        ColumnActions(workspace, exports, hands, { t, s, _ -> t.length * s * 0.6 }, registry).actions.forEach(registry::register)
        done(run(Workspace.CREATE, """{"name": "钻孔", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "分层", "language": "zh", "template": "bore-bed"}"""))
        done(run(Editing.START, """{"layer": "分层"}"""))
        bed("ZK1", "1", 0.0, 2.5, "粉质黏土")
        bed("ZK1", "2", 2.5, 30.0, "灰岩")
        bed("ZK10", "1", 0.0, 400.0, "花岗岩")
        bed("ZK2", "1", null, 4.0, "砂岩")
        done(run(Editing.SAVE_ALL))
    }

    private fun bed(hole: String, name: String, from: Double?, to: Double?, rock: String) =
        done(run(Editing.ADD, """{"layer": "分层", "geometry": ${point(0.001, 0.001)}, "properties": {"孔号": "$hole", "层号": "$name", "起始深度（米）": $from, "终止深度（米）": $to, "岩性": "$rock"}}"""))

    private fun file(params: String) = done(run(ColumnActions.DRAW, params)).let { it to File(it.getValue("path").jsonPrimitive.content) }

    @Test
    fun theBedsOfEachHoleAreReadWhateverTheFilter() {
        filter("分层", "\"岩性\" = '灰岩'")
        bed("ZK1", "3", 31.0, 33.0, "没这种石头")
        val o = done(run(ColumnActions.READ, """{"layer": "分层"}"""))
        val columns = o.getValue("columns").jsonArray.map { it.jsonObject }
        assertEquals(listOf("ZK1", "ZK2", "ZK10"), columns.map { it.getValue("hole").jsonPrimitive.content })
        assertEquals(listOf(33.0, 0.0, 400.0), columns.map { it.getValue("depth").jsonPrimitive.double })
        assertEquals(listOf("gap", "no_pattern"), columns[0].getValue("problems").jsonArray.map { it.jsonObject.getValue("what").jsonPrimitive.content })
        assertEquals("unsaved", failure(run(ColumnActions.DRAW, """{"layer": "分层"}""")))
    }

    @Test
    fun oneHoleOrAllOfThemAreDrawn() {
        val (all, pdf) = file("""{"layer": "分层"}""")
        assertEquals(listOf(2, 1), listOf("holes", "empty").map { all.getValue(it).jsonPrimitive.int }, "a bed with no depth to begin at is not drawn")
        assertTrue(pdf.name.startsWith("钻孔-分层 柱状图") && pdf.readBytes().decodeToString(0, 5) == "%PDF-", pdf.name)
        val (one, _) = file("""{"layer": "分层", "hole": "ZK10", "scale": 200, "format": "docx"}""")
        // 400 m at 1:200 are 2 m of paper, some 220 mm to a page.
        assertEquals(10, one.getValue("pages").jsonPrimitive.int)
        assertEquals(ColumnActions.MORE_PAGES, failure(run(ColumnActions.DRAW, """{"layer": "分层", "hole": "ZK10", "scale": 200, "format": "png"}""")))
        assertEquals(ColumnActions.MORE_PAGES, failure(run(ColumnActions.DRAW, """{"layer": "分层", "format": "svg"}""")))
        assertTrue("粉质黏土" in file("""{"layer": "分层", "hole": "ZK1", "format": "svg"}""").second.readText())
        assertTrue("粉质黏土" !in file("""{"layer": "分层", "hole": "ZK1", "format": "svg", "rock": ""}""").second.readText())
        assertTrue(exports.listFiles()!!.none { it.name.endsWith(".part") })
    }

    @Test
    fun whatStandsInTheWayIsSaid() {
        assertEquals(ColumnActions.NO_HOLE, failure(run(ColumnActions.DRAW, """{"layer": "分层", "hole": "ZK3"}""")))
        assertEquals(AnalysisActions.NO_VALUES, failure(run(ColumnActions.DRAW, """{"layer": "分层", "hole": "ZK2"}""")))
        assertEquals(AnalysisActions.NO_FIELD, failure(run(ColumnActions.READ, """{"layer": "分层", "from": "没有"}""")))
        assertEquals(ReportActions.NO_LAYER, failure(run(ColumnActions.READ, """{"layer": "没有"}""")))
        done(run(Workspace.LAYER_CREATE, """{"name": "别的", "language": "zh", "template": "field-point"}"""))
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(ColumnActions.READ, """{"layer": "别的"}""")))
    }
}
