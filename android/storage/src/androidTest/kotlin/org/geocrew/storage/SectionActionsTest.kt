package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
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

/** Measured sections worked out from two layers and written to files (ADR 0027). */
@RunWith(AndroidJUnit4::class)
class SectionActionsTest : AnalysisBench("sections") {
    private val exports = File(outside, "导出")
    private var drawn = 0

    @Before
    fun more() {
        val hands = object : ReportHands {
            override fun glyphs() = Glyphs { _, _ -> Glyph(0.5, listOf(listOf(Xy(0.0, 0.0), Xy(0.5, 0.0), Xy(0.5, -1.0)))) }
            override fun picture(figure: Figure) = Picture(10, 10, png = true) { drawn++; byteArrayOf(1) }
            override fun photo(file: File, pixels: Int): Picture? = null
            override fun code(text: String): List<BooleanArray>? = null
        }
        SectionActions(workspace, exports, hands, { t, s, _ -> t.length * s * 0.6 }, registry).actions.forEach(registry::register)
        done(run(Workspace.CREATE, """{"name": "剖面", "language": "zh"}"""))
        for ((name, template) in listOf("剖面导线" to "section-leg", "剖面分层" to "section-bed", "别的" to "field-point")) done(run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "$template"}"""))
        for (name in listOf("剖面导线", "剖面分层")) done(run(Editing.START, """{"layer": "$name"}"""))
        leg("P1", "0-1", 90, 30, 100, """, "起点高程（米）": 812""")
        leg("P1", "1-2", 0, 0, 50)
        leg("P2", "0-1", 0, 0, 5)
        bed("P1", "1", """"到哪条导线": "0-1", "到导线的多少米": 40, "岩性": "灰岩", "倾向": 90, "倾角": 60""")
        bed("P1", "2", """"到哪条导线": "0-1", "岩性": "页岩"""")
        done(run(Editing.SAVE_ALL))
    }

    private fun add(layer: String, properties: String) = done(run(Editing.ADD, """{"layer": "$layer", "geometry": ${point(0.001, 0.001)}, "properties": {$properties}}"""))
    private fun leg(section: String, name: String, azimuth: Int, slope: Int?, length: Int, more: String = "") = add("剖面导线", """"剖面号": "$section", "导线号": "$name", "导线方位（°）": $azimuth, "坡度（°）": $slope, "斜距（米）": $length$more""")
    private fun bed(section: String, name: String, more: String) = add("剖面分层", """"剖面号": "$section", "层号": "$name", $more""")

    private fun beds(o: JsonObject) = o.getValue("beds").jsonArray.map { it.jsonObject }

    @Test
    fun aSectionIsWorkedOutWhateverTheFilterAndWithEditsNotSaved() {
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(SectionActions.MEASURE)), "there are two")
        filter("剖面导线", "\"导线号\" = '1-2'")
        var o = done(run(SectionActions.MEASURE, """{"section": "P1"}"""))
        // Square across beds dipping 60° against a slope of 30°: all of the 100 m.
        assertEquals(100.0, o.getValue("thickness").jsonPrimitive.double)
        assertEquals(listOf(40.0, 60.0), beds(o).map { it.getValue("真厚度（米）").jsonPrimitive.double })
        assertEquals("862", o.getValue("legs").jsonArray[0].jsonObject.getValue("终点高程（米）").jsonPrimitive.content.removeSuffix(".0"))
        assertEquals(listOf("rest"), o.getValue("problems").jsonArray.map { it.jsonObject.getValue("what").jsonPrimitive.content })
        bed("P1", "3", """"到哪条导线": "1-2", "倾向": 180, "倾角": 30""")
        o = done(run(SectionActions.MEASURE, """{"section": "P1"}"""))
        assertEquals(-25.0, beds(o)[2].getValue("真厚度（米）").jsonPrimitive.double)
        assertEquals("unsaved", failure(run(SectionActions.REPORT, """{"section": "P1"}""")))
    }

    @Test
    fun aSectionIsWrittenInEachFormat() {
        fun make(format: String) = done(run(SectionActions.REPORT, """{"section": "P1", "format": "$format", "language": "zh"}"""))
        val made = make("xlsx")
        val names = ZipInputStream(File(made.getValue("path").jsonPrimitive.content).inputStream()).use { zip -> generateSequence { zip.nextEntry?.name }.toList() }
        assertTrue("xl/worksheets/sheet2.xml" in names, "$names")
        assertEquals(listOf(2, 2, 0, 1), listOf("legs", "beds", "not_in_column", "problems").map { made.getValue(it).jsonPrimitive.int })
        assertEquals(0, drawn)
        val pdf = File(make("pdf").getValue("path").jsonPrimitive.content)
        assertTrue(pdf.name.startsWith("剖面-P1 实测剖面") && pdf.readBytes().decodeToString(0, 5) == "%PDF-", pdf.name)
        make("docx")
        assertEquals(2, drawn, "the section and its column")
        // A section with no beds has its traverse.
        done(run(SectionActions.REPORT, """{"section": "P2", "format": "pdf"}"""))
        assertTrue(exports.listFiles()!!.none { it.name.endsWith(".part") })
    }

    @Test
    fun whatStandsInTheWayIsSaid() {
        assertEquals(SectionActions.NO_SECTIONS, failure(run(SectionActions.REPORT, """{"section": "P9"}""")))
        assertEquals(ReportActions.NO_LAYER, failure(run(SectionActions.MEASURE, """{"legs": "没有"}""")))
        assertEquals(SectionActions.NO_SECTIONS, failure(run(SectionActions.MEASURE, """{"legs": "别的"}""")))
        leg("P1", "2-3", 90, null, 10)
        done(run(Editing.SAVE_ALL))
        assertEquals(SectionActions.NOT_WORKED_OUT, failure(run(SectionActions.REPORT, """{"section": "P1"}""")))
        val o = done(run(SectionActions.MEASURE, """{"section": "P1"}"""))
        assertEquals("leg_values", o.getValue("problems").jsonArray.single().jsonObject.getValue("what").jsonPrimitive.content)
    }
}
