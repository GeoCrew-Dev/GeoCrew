package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.ZoneId
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.geology.Figure
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.report.Glyph
import org.geocrew.core.report.Glyphs
import org.geocrew.core.report.Picture
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Samples' labels, the laboratory's form and finding one by its number (ADR 0027). */
@RunWith(AndroidJUnit4::class)
class SampleActionsTest : AnalysisBench("samples") {
    private val exports = File(outside, "导出")
    private val coded = ArrayList<String>()

    @Before
    fun more() {
        val hands = object : ReportHands {
            override fun glyphs() = Glyphs { _, _ -> Glyph(0.5, listOf(listOf(Xy(0.0, 0.0), Xy(0.5, 0.0), Xy(0.5, -1.0)))) }
            override fun picture(figure: Figure) = Picture(10, 10, png = true) { byteArrayOf(1) }
            override fun photo(file: File, pixels: Int): Picture? = null
            override fun code(text: String): List<BooleanArray> = listOf(booleanArrayOf(true)).also { coded += text }
        }
        SampleActions(workspace, exports, hands, registry) { ZoneId.of("Asia/Shanghai") }.actions.forEach(registry::register)
        done(run(Workspace.CREATE, """{"name": "采样", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "样品", "language": "zh", "template": "sample"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "露头", "language": "zh", "template": "field-point"}"""))
        done(run(Editing.START, """{"layer": "样品"}"""))
        done(run(Editing.START, """{"layer": "露头"}"""))
        add("样品", """"样品编号": "YP10", "样品类型": "土壤", "采样时间": "2026-12-23T17:30:00Z", "采样深度（米）": 0.5, "测试项目": "砷、镉"""", point(0.001, 0.001))
        add("样品", """"样品编号": "YP2", "样品类型": "水"""", point(0.002, 0.001))
        add("样品", """"样品类型": "没编号的"""", point(0.002, 0.002))
        add("样品", """"样品编号": "YP2", "采样深度（米）": 2""", null)
        add("露头", """"点名": "yp10"""", point(0.003, 0.002))
        done(run(Editing.SAVE_ALL))
    }

    private fun add(layer: String, properties: String, shape: String?) =
        done(run(Editing.ADD, """{"layer": "$layer", ${shape?.let { "\"geometry\": $it, " }.orEmpty()}"properties": {$properties}}"""))

    private fun sheet(o: JsonObject): String = ZipInputStream(File(o.getValue("path").jsonPrimitive.content).inputStream()).use { zip ->
        generateSequence { zip.nextEntry }.first { it.name == "xl/worksheets/sheet1.xml" }.let { String(zip.readBytes()) }
    }

    private fun code(r: Outcome) = (r as Outcome.Failed).code

    @Test
    fun aSampleLayerHasItsFields() {
        val info = done(run(Workspace.LAYER_INFO, """{"layer": "样品"}"""))
        assertEquals(listOf("样品编号", "样品类型", "采样时间", "采样深度（米）", "测试项目", "描述"), info.getValue("fields").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
    }

    @Test
    fun labelsAreMadeForThoseWithANumber() {
        val made = done(run(SampleActions.LABELS, """{"layer": "样品", "language": "zh"}"""))
        assertEquals(listOf(3, 1), listOf("samples", "no_number").map { made.getValue(it).jsonPrimitive.int })
        assertEquals(listOf("YP2"), made.getValue("repeated").jsonArray.map { it.jsonPrimitive.content })
        // In the order people read numbers, each code its number and nothing else.
        assertEquals(listOf("YP2", "YP2", "YP10"), coded)
        assertTrue(File(made.getValue("path").jsonPrimitive.content).readBytes().decodeToString(0, 5).startsWith("%PDF"))
        assertEquals(1, exports.list()!!.size, "nothing half written is left")
        for (bad in listOf(""""per_page": 7""", """"skip": 24""", """"skip": -1""")) assertEquals(AnalysisActions.OUT_OF_RANGE, code(run(SampleActions.LABELS, """{"layer": "样品", $bad}""")))
        assertEquals(AnalysisActions.NO_FIELD, code(run(SampleActions.LABELS, """{"layer": "样品", "number": "没有"}""")))
        assertEquals(ReportActions.NO_LAYER, code(run(SampleActions.LABELS, """{"layer": "没有"}""")))
        assertEquals(SampleActions.NO_NUMBERS, code(run(SampleActions.LABELS, """{"layer": "样品", "number": "描述"}""")))
        assertEquals(Workspace.NOTHING_TO_EXPORT, code(run(SampleActions.LABELS, """{"layer": "样品", "fids": []}""")))
    }

    @Test
    fun theFormListsEverySample() {
        val made = done(run(SampleActions.FORM, """{"layer": "样品", "language": "zh", "person": "张 <三>", "date": "2026-12-24"}"""))
        assertEquals(4, made.getValue("samples").jsonPrimitive.int)
        val text = sheet(made)
        // The same moment as the phone's clock shows it, half a metre a number, a whole number without a point.
        assertTrue(">2026-12-24 01:30<" in text && "<v>0.5</v>" in text && "<v>2</v>" in text && "<v>2.0</v>" !in text)
        assertTrue("张 &lt;三&gt;" in text && "没编号的" in text, "one without a number is sent too")
        assertTrue(text.indexOf(">YP2<") < text.indexOf(">YP10<"))
        for (format in listOf("docx", "pdf")) assertTrue(done(run(SampleActions.FORM, """{"layer": "样品", "fields": ["测试项目"], "format": "$format", "language": "en"}""")).getValue("path").jsonPrimitive.content.endsWith(".$format"))
        done(run(Editing.VALUES, """{"layer": "样品", "fid": 1, "values": {"描述": "改了"}}"""))
        assertEquals("unsaved", code(run(SampleActions.FORM, """{"layer": "样品"}""")))
    }

    @Test
    fun aSampleIsFoundByItsNumber() {
        fun found(number: String) = done(run(SampleActions.FIND, """{"number": "$number"}""")).getValue("found").jsonArray.map { f -> f.jsonObject.getValue("layer").jsonPrimitive.content }
        assertEquals(listOf("样品", "露头"), found(" YP10 "))
        assertEquals(2, found("YP2").size)
        assertEquals(emptyList(), found("YP1"))
        // Taken a moment ago and not saved yet.
        add("样品", """"样品编号": "YP11"""", point(0.004, 0.002))
        assertEquals(listOf("样品"), found("YP11"))
    }
}
