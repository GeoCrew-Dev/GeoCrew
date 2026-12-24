package org.geocrew.android

import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.MapDrawing
import org.geocrew.core.project.MapSheet
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Box

class MapPdfTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private val ground = Box(500_000.0, 3_000_000.0, 501_000.0, 3_001_000.0)
    private fun point(fid: Int, properties: String, x: Int = 500_100) = """{"id": $fid, "geometry": {"type": "Point", "coordinates": [$x, 3000100]}, "properties": {$properties}}"""
    private fun printed(layer: String, features: List<String>, fields: String = "", zoom: Double = 15.0) =
        printedLayer(json(layer), json("""{"fields": [$fields], "features": [${features.joinToString()}]}"""), ground, zoom, { "${it.from}-${it.to}" }, { it.name ?: it.where })

    @Test
    fun aPlaceIsDrawnInItsOwnZone() {
        assertEquals("EPSG:4547", paperCrs(114.3, 30.5), "CGCS2000 3 degree, 114 E")
        assertEquals("EPSG:4543", paperCrs(101.6, 37.2))
        assertEquals("EPSG:32631", paperCrs(2.3, 48.8), "Paris: UTM 31 north")
        assertEquals("EPSG:32756", paperCrs(151.2, -33.9), "Sydney: UTM 56 south")
        assertEquals("EPSG:32752", paperCrs(130.8, -12.5), "Darwin: as far east as China, but south")
        assertEquals("EPSG:32660", paperCrs(180.0, 10.0))
        assertNull(paperCrs(10.0, 88.0))
    }

    /** Ground laid out on a plane by hand, turned 1.5 degrees, as a zone's edge is. */
    @Test
    fun theSheetHoldsWhatThePhoneShowsAndNorthIsAsTheGridHasIt() = runBlocking {
        val r = Math.toRadians(1.5)
        suspend fun move(p: Position, to: String): Position {
            val e = (p.x - 114) * 96_000
            val n = (p.y - 30) * 111_000
            return Position(500_000 + e * cos(r) + n * sin(r), 3_320_000 - e * sin(r) + n * cos(r), to)
        }
        // Some 1.9 km by 3.3 km, as a phone on its end shows.
        val corners = listOf(114.00 to 30.03, 114.02 to 30.03, 114.00 to 30.00, 114.02 to 30.00)
        val (plan, problem) = planPdf(corners, 14.0, { "名 $it" }, ::move)
        assertNull(problem)
        assertNotNull(plan)
        assertEquals("EPSG:4547" to "名 EPSG:4547", plan.srs to plan.srsName)
        assertEquals(1.5, plan.north, 1e-6)
        assertEquals(false, plan.sheet.landscape)
        for (c in corners) move(Position(c.first, c.second, ""), "").let { assertTrue(plan.sheet.ground.contains(Shapes.Xy(it.x, it.y))) }

        assertEquals(null to R.string.pdf_too_wide, planPdf(listOf(100.0 to 20.0, 130.0 to 40.0), 3.0, { null }, ::move))
        assertEquals(null to R.string.pdf_too_wide, planPdf(listOf(110.0 to 25.0, 120.0 to 35.0), 5.0, { null }, ::move), "no scale small enough")
        assertEquals(null to R.string.pdf_outside, planPdf(corners, 14.0, { null }) { _, _ -> null })
    }

    /** What a style says since each class can have a look of its own is on paper as on the phone. */
    @Test
    fun dashesOutlinesAndWordedLabelsAreOnPaperToo() {
        val layer = """{"name": "断层", "geometry": "LINESTRING", "style": {"color": "#000000", "width": 2, "field": "类型", "stroke": "#1e88e5", "label_expr": "x", "label_halo": "#ffff00", "label_offset": [6.4, -3.2],
            "classes": [{"value": "推测", "color": "#e53935", "width": 4, "line": "dash"}]}}"""
        fun line(type: String, label: String) = """{"id": 1, "geometry": {"type": "LineString", "coordinates": [[500100, 3000100], [500200, 3000100]]}, "properties": {"类型": "$type"}$label}"""
        val out = printed(layer, listOf(line("推测", """, "label": "F1 推测""""), line("实测", "")), fields = """{"name": "点名", "type": "string"}""")
        val dashed = out.features[0]
        assertEquals(listOf(4.0, 2.0).map { it * 4 * 25.4 / 160 }, dashed.look.dashes)
        assertEquals(emptyList(), out.features[1].look.dashes)
        assertEquals("F1 推测" to null, dashed.label to out.features[1].label)
        assertEquals(0xffffff00.toInt(), dashed.labelHalo)
        assertEquals(android.graphics.Color.WHITE, dashed.labelColor, "with a halo of its own, the letters are as chosen")
        assertEquals(6.4 * 25.4 / 160, dashed.labelOffset.x, 1e-6)
        assertEquals(0xff1e88e5.toInt(), dashed.look.stroke)
    }

    @Test
    fun onlyWhatIsOnTheSheetIsKeptAndTheLegendListsWhatItShows() {
        val layer = """{"name": "岩石", "geometry": "POINT", "opacity": "0.5", "style": {"color": "#757575", "size": 6, "field": "岩性", "classes": [
            {"value": "页岩", "color": "#1e88e5"}, {"value": "砂岩", "color": "#e53935", "scale": 1.5}, {"value": "灰岩", "color": "#43a047"}]}}"""
        val out = printed(
            layer,
            listOf(
                point(1, """"岩性": "砂岩""""), point(2, """"岩性": "没有这一类""""), point(3, """"岩性": "灰岩"""", x = 900_000), point(4, """"岩性": "页岩""""),
                """{"id": 5, "geometry": null, "properties": {"岩性": "灰岩"}}""", """{"id": 6, "geometry": {"type": "Point", "coordinates": []}, "properties": {}}""",
            ),
        )
        assertEquals(3, out.features.size)
        assertEquals(listOf("岩石 · 页岩", "岩石 · 砂岩", "岩石"), out.legend.map { it.first }, "in the style's order, without the limestone off the sheet")
        val sandstone = out.features[0].look
        assertEquals(0x80e53935.toInt(), sandstone.color)
        assertEquals(9 * 25.4 / 160, sandstone.size, 1e-6, "6 dp, one and a half times")
        assertEquals(Shapes.POINT, sandstone.kind)

        val graded = printed("""{"name": "厚度", "geometry": "POINT", "style": {"color": "#757575", "field": "厚", "ranges": [{"from": 0, "to": 5, "color": "#1e88e5"}, {"from": 5, "to": 9, "color": "#e53935"}]}}""", listOf(point(1, """"厚": 7"""), point(2, """"厚": "不详"""")))
        assertEquals(listOf("厚度 · 5.0-9.0", "厚度"), graded.legend.map { it.first })
        assertEquals(emptyList(), printed(layer, emptyList()).legend)

        // By rules: each feature by the one layer.features says it meets.
        val ruled = printed(
            """{"name": "点", "geometry": "POINT", "style": {"color": "#757575", "size": 6, "rules": [{"where": "\"厚\" > 5", "color": "#1e88e5", "name": "厚的"}, {"where": "\"厚\" > 2", "color": "#e53935", "scale": 2}]}}""",
            listOf("""{"id": 1, "rule": 1, "geometry": {"type": "Point", "coordinates": [500100, 3000100]}, "properties": {"厚": 3}}""", point(2, """"厚": 1""")),
        )
        assertEquals(listOf("点 · \"厚\" > 2", "点"), ruled.legend.map { it.first })
        assertEquals(0xffe53935.toInt(), ruled.features[0].look.color)
        assertEquals(12 * 25.4 / 160, ruled.features[0].look.size, 1e-6)
    }

    @Test
    fun namesAreAsTheMapShowsThemButDarkOnPaper() {
        val features = listOf(point(1, """"编号": "D001", "备注": "第一行\n第二行""""), point(2, """"编号": null"""))
        val fields = """{"name": "编号", "type": "string"}, {"name": "备注", "type": "string"}"""
        fun labels(style: String, zoom: Double = 15.0) = printed("""{"name": "点", "geometry": "POINT", "style": $style}""", features, fields, zoom).features
        assertEquals(listOf("D001", null), labels("""{"label": "编号"}""").map { it.label })
        assertEquals("第一行", labels("""{"label": "备注"}""").first().label)
        assertEquals(MapDrawing.INK, labels("""{"label": "编号"}""").first().labelColor, "white by itself")
        assertEquals(0xff1a237e.toInt(), labels("""{"label": "编号", "label_color": "#1a237e"}""").first().labelColor)
        assertEquals(listOf(null, null), labels("""{"label": ""}""").map { it.label })
        assertEquals(null, labels("""{"label": "编号", "label_zoom": 14}""", zoom = 12.0).first().label, "the map does not show it so far out")
    }

    @Test
    fun attitudesAreDrawnWhereTheMapDrawsThem() {
        val fields = """{"name": "倾向", "type": "real"}, {"name": "倾角", "type": "real"}"""
        val out = printed("""{"name": "产状", "geometry": "POINT", "style": {"attitude": true}}""", listOf(point(1, """"倾向": 90, "倾角": 35"""), point(2, """"倾向": null, "倾角": 35"""), point(3, """"倾角": 0""")), fields).features
        assertEquals(listOf(90 to 35, null, null to 0), out.map { it.attitude })
        assertTrue(out[0].reach > out[2].reach && out[1].reach == 0.0)
    }

    @Test
    fun theScalesOfferedAreRoundTheOneThatFits() {
        assertEquals("1:10 000", ratioText(10_000))
        assertEquals(listOf(1000, 2000, 2500, 5000, 10_000, 20_000, 25_000, 50_000, 100_000), scalesNear(10_000))
        assertEquals(100, scalesNear(100).first())
        assertEquals(MapSheet.SCALES.last(), scalesNear(MapSheet.SCALES.last()).last())
    }
}
