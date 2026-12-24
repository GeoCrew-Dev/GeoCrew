package org.geocrew.core.project

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

class MapDrawingTest {
    /** Paper that keeps what is drawn on it; every character is as wide as half its height. */
    private class Kept : Paper {
        class Text(val text: String, val at: Xy, val size: Double, val turn: Double)

        val areas = ArrayList<Pair<List<List<Xy>>, Int>>()
        val lines = ArrayList<Triple<List<Xy>, Double, Int>>()
        val texts = ArrayList<Text>()
        val clips = ArrayList<Box>()
        val dashed = ArrayList<Pair<Int, List<Double>>>()
        val halos = ArrayList<Int?>()

        override fun area(rings: List<List<Xy>>, color: Int) { areas.add(rings to color) }
        override fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double>) { lines.add(Triple(points, width, color)); if (dashes.isNotEmpty()) dashed.add(color to dashes) }
        override fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean, turn: Double, halo: Int?) { texts.add(Text(text, at, size, turn)); halos.add(halo) }
        override fun width(text: String, size: Double, bold: Boolean): Double = text.length * size / 2
        override fun within(box: Box, draw: () -> Unit) { clips.add(box); draw() }
        fun said(text: String) = texts.filter { it.text == text }
    }

    private val red = 0xffcc0000.toInt()

    // 1:10 000 round (500000, 3000000), upright: 1 mm is 10 m, the frame 180 mm by 225 mm.
    private val sheet = MapSheet(false, 10_000, Xy(500_000.0, 3_000_000.0))
    private fun g(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun look(kind: String, outline: List<Xy> = emptyList()) = PrintLook(kind, red, 1.0, 0.5, 0.5, outline)
    private fun drawn(vararg features: PrintFeature, legend: List<Pair<String, PrintLook>> = emptyList(), title: String = "图", north: Double = 0.0) = Kept().also {
        MapDrawing(it, sheet, PrintWords(title, listOf("CGCS2000"), legend) { n -> "另有 $n 项" }, north).draw(listOf(features.asSequence()))
    }

    @Test
    fun whatIsOffTheSheetIsNotInTheFile() {
        // A line that goes 100 km off to each side, bending in the middle of the sheet, and one that never comes near.
        val on = PrintFeature(g("""{"type":"LineString","coordinates":[[400000,3000000],[500000,3000000],[500000,3100000]]}"""), look(Shapes.LINE))
        val off = PrintFeature(g("""{"type":"LineString","coordinates":[[510000,3000000],[511000,3000500]]}"""), look(Shapes.LINE))
        val point = PrintFeature(g("""{"type":"Point","coordinates":[520000,3000000]}"""), look(Shapes.POINT), "远处")
        val paper = drawn(on, off, point)
        val mine = paper.lines.filter { it.third == red }.map { it.first }
        val c = sheet.place(sheet.centre)
        assertEquals(listOf(listOf(Xy(sheet.frame.minX - 5, c.y), c, Xy(c.x, sheet.frame.minY - 5))), mine)
        assertTrue(paper.said("远处").isEmpty())
        assertEquals(listOf(sheet.frame), paper.clips)
        // Whatever is drawn is by the sheet.
        for (p in paper.lines.flatMap { it.first } + paper.areas.flatMap { it.first.flatten() }) assertTrue(p.x in 0.0..sheet.width && p.y in 0.0..sheet.height, "$p")
    }

    /** An area bigger than the sheet with a hole in its middle: filled all over but for the hole. */
    @Test
    fun anAreaPastTheSheetIsCutToItWithItsHoleKept() {
        val f = PrintFeature(
            g("""{"type":"Polygon","coordinates":[[[400000,2900000],[600000,2900000],[600000,3100000],[400000,3100000],[400000,2900000]],[[499900,2999900],[500100,2999900],[500100,3000100],[499900,3000100],[499900,2999900]]]}"""),
            look(Shapes.AREA), "面",
        )
        val paper = drawn(f)
        val (rings, color) = paper.areas.first()
        assertEquals(0x80cc0000.toInt(), color)
        val around = Box(sheet.frame.minX - 5, sheet.frame.minY - 5, sheet.frame.maxX + 5, sheet.frame.maxY + 5)
        assertEquals(around, Shapes.box(rings[0]))
        val c = sheet.place(sheet.centre)
        assertEquals(Box(c.x - 10, c.y - 10, c.x + 10, c.y + 10), Shapes.box(rings[1])) // 200 m is 20 mm
        // The name beside the hole, not in it.
        val name = paper.said("面").single()
        assertTrue(name.at.x + 2 < c.x - 10 || name.at.x > c.x + 10, "${name.at}")
        // Its far edges do not run along the frame's inside.
        assertEquals(1, paper.lines.count { it.third == red })
    }

    @Test
    fun namesDoNotLieOnOneAnotherAndRunAlongTheirLines() {
        fun point(x: Int, name: String) = PrintFeature(g("""{"type":"Point","coordinates":[$x,3000000]}"""), look(Shapes.POINT), name)
        // Three points 5 m, half a millimetre, apart: one name to the right, one to the left, no room for the third.
        val crowded = drawn(point(500_000, "D001"), point(500_005, "D002"), point(500_010, "D003"))
        val names = listOf("D001", "D002", "D003").flatMap(crowded::said)
        assertEquals(2, names.size)
        assertTrue(abs(names[0].at.x - names[1].at.x) >= 4)
        // A line drawn from right to left, up at 45 degrees: its name upright.
        val line = drawn(PrintFeature(g("""{"type":"LineString","coordinates":[[500500,3000500],[499500,2999500]]}"""), look(Shapes.LINE), "断层"))
        assertEquals(-45.0, line.said("断层").single().turn, 1e-9)
        val down = drawn(PrintFeature(g("""{"type":"LineString","coordinates":[[500000,3000500],[500000,2999500]]}"""), look(Shapes.LINE), "断层"))
        assertEquals(90.0, abs(down.said("断层").single().turn), 1e-9)
    }

    /** The block on A3 is a frame of eight cells under the legend, on the paper; what was left empty has its cell still, for a pen. */
    @Test
    fun theTitleBlockIsUnderTheMapWithACellForEach() {
        val a3 = MapSheet(true, 10_000, Xy(500_000.0, 3_000_000.0), SheetSize.A3, block = true)
        val said = listOf("图名" to "一个长得一格里放不下的图名" + "，很长".repeat(30), "图号" to "H-1", "比例尺" to "1:10 000", "坐标系" to "CGCS2000", "单位" to "", "制图" to "甲", "审核" to "", "日期" to "2026-12-24")
        val cells = said.map { (what, value) -> BlockCell(what, value) }
        val paper = Kept().also { MapDrawing(it, a3, PrintWords("图", emptyList(), emptyList(), cells) { "$it" }, 0.0).draw(emptyList()) }
        for ((what, _) in said) assertEquals(1, paper.said(what).size, what)
        assertEquals(1, paper.said("H-1").size)
        assertTrue(paper.said(said[0].second).isEmpty() && paper.texts.any { it.text.startsWith("一个长得") && it.text.endsWith("…") })
        val boxes = paper.lines.filter { it.second == 0.18 }.map { checkNotNull(Shapes.box(it.first)) }
        assertEquals(8, boxes.size)
        for (b in boxes) assertTrue(b.minY > a3.frame.maxY + 40 && b.maxY < a3.height - 4 && b.maxX <= a3.frame.maxX + 1e-9, "$b")
        // Each value within its own cell.
        val (name, cell) = paper.texts.single { it.text.startsWith("一个长得") } to boxes[0]
        assertTrue(name.at.x > cell.minX && name.at.x + name.text.length * name.size / 2 <= cell.maxX)
        // Without one asked for there is none, whatever it would say.
        assertTrue(Kept().also { MapDrawing(it, sheet, PrintWords("图", emptyList(), emptyList(), cells) { "$it" }, 0.0).draw(emptyList()) }.said("图号").isEmpty())
    }

    /** Where the CRS stands says which zone it is: cut off before that it is as good as none. The narrowest there is, A4 upright. */
    @Test
    fun theCrsIsWholeInTheBlockOnTheNarrowestPaper() {
        val a4 = MapSheet(false, 10_000, Xy(500_000.0, 3_000_000.0), block = true)
        for (crs in listOf("国家 2000 · 3 度带 · 中央经线 114°E", "CGCS2000 / 3-degree Gauss-Kruger CM 114E", "WGS 84 / UTM zone 49N")) for (what in listOf("坐标系", "CRS")) {
            val cells = listOf(BlockCell("图名", "图", 2), BlockCell(what, crs, 2), BlockCell("图号", "H-1"), BlockCell("比例尺", "1:10 000"), BlockCell("单位", "队", 2), BlockCell("制图", ""), BlockCell("审核", ""), BlockCell("日期", "2026-12-24", 2))
            val paper = Kept().also { MapDrawing(it, a4, PrintWords("图", emptyList(), emptyList(), cells) { "$it" }, 0.0).draw(emptyList()) }
            assertEquals(1, paper.said(crs).size, crs)
            val boxes = paper.lines.filter { it.second == 0.18 }.map { checkNotNull(Shapes.box(it.first)) }
            assertEquals(8, boxes.size)
            for (b in boxes) assertTrue(b.maxY < a4.height - 4 && b.maxX <= a4.frame.maxX + 1e-9, "$b")
        }
    }

    /** 2 km by 1 km in a corner: this sheet's ground where it lies in it, and no name written where the small map covers it. */
    @Test
    fun theSmallMapSaysWhereTheSheetLies() {
        val whole = Box(499_000.0, 2_999_500.0, 501_000.0, 3_000_500.0)
        val here = Box(500_500.0, 3_000_000.0, 501_000.0, 3_000_500.0)
        val f = sheet.frame
        // Just inside the frame's upper right corner, where the small map goes.
        val hidden = sheet.ground.let { on -> PrintFeature(g("""{"type":"Point","coordinates":[${on.maxX - 100},${on.maxY - 50}]}"""), look(Shapes.POINT), "D9") }
        val paper = Kept().also {
            MapDrawing(it, sheet, PrintWords("图", emptyList(), emptyList()) { "$it" }, 0.0, Locator(whole, listOf(listOf(Xy(499_000.0, 3_000_000.0), Xy(501_000.0, 3_000_000.0))), listOf(Xy(500_000.0, 3_000_000.0)), listOf(here), here))
                .draw(listOf(sequenceOf(hidden)))
        }
        val corner = Box(f.maxX - 36, f.minY, f.maxX, f.minY + 18) // a fifth of 180 mm, half as high
        assertEquals(corner, paper.clips[1])
        assertTrue(paper.said("D9").isEmpty())
        // The north-east quarter of it, but for the small edge left round the whole.
        val (ring, _) = paper.areas.last { it.second ushr 24 == 77 }
        val box = checkNotNull(Shapes.box(ring.single()))
        val (cx, cy) = (corner.minX + corner.maxX) / 2 to (corner.minY + corner.maxY) / 2
        assertEquals(cx + 9 * 0.94, box.minX, 1e-6)
        assertEquals(cx + 18 * 0.94, box.maxX, 1e-6)
        assertEquals(cy, box.maxY, 1e-6)
        assertEquals(cy - 9 * 0.94, box.minY, 1e-6)
    }

    /** What is no layer comes where it is told to: under all, between two, over the last. */
    @Test
    fun rastersAreDrawnBetweenTheLayers() {
        val order = ArrayList<String>()
        fun layer(name: String) = sequence { order += name; yield(PrintFeature(null, look(Shapes.POINT))) }
        MapDrawing(Kept(), sheet, PrintWords("图", emptyList(), emptyList()) { "$it" }, 0.0)
            .draw(listOf(layer("下"), layer("上")), mapOf(0 to { _ -> order += "底" }, 1 to { _ -> order += "中" }, 2 to { _ -> order += "顶" }))
        assertEquals(listOf("底", "下", "中", "上", "顶", "上", "下"), order)
    }

    /** Strike and dip from true north: a bed dipping east strikes up and down the sheet, turned as north is. */
    @Test
    fun attitudesAreDrawnFromTrueNorth() {
        val east = PrintFeature(g("""{"type":"Point","coordinates":[500000,3000000]}"""), look(Shapes.POINT), attitude = 90 to 35)
        val c = sheet.place(sheet.centre)
        fun strike(north: Double) = drawn(east, north = north).lines.first { it.third == red }.first
        val (a, b) = strike(0.0)
        assertEquals(c.x, a.x, 1e-9)
        assertEquals(11 * 25.4 / 160, abs(a.y - c.y), 1e-9)
        assertEquals(c.x, b.x, 1e-9)
        val turned = strike(2.0).first { it.y < c.y }
        assertEquals(2.0, Math.toDegrees(Math.atan2(turned.x - c.x, c.y - turned.y)), 1e-9, "the strike's north end goes right with true north")
        assertEquals(1, drawn(east).said("35").size)
        assertEquals(2, drawn(PrintFeature(east.geometry, look(Shapes.POINT), attitude = null to 0)).lines.count { it.third == red })
    }

    /** Lines broken as the phone's are, edges and rims in their own colours, and the legend's the same, its strokes short enough to show twice. */
    @Test
    fun dashesOutlinesAndMovedNamesAreDrawnAndInTheLegend() {
        val blue = 0xff0000cc.toInt()
        val line = PrintLook(Shapes.LINE, red, 1.0, 0.5, 0.5, dashes = listOf(2.0, 1.0))
        val area = PrintLook(Shapes.AREA, red, 1.0, 0.5, 0.5, stroke = blue)
        val point = PrintLook(Shapes.POINT, red, 1.0, 0.5, 0.5, stroke = blue)
        val paper = drawn(
            PrintFeature(g("""{"type":"LineString","coordinates":[[499900,3000000],[500000,3000000]]}"""), line, "断层", labelHalo = null, labelOffset = Xy(1.0, -2.0)),
            PrintFeature(g("""{"type":"Polygon","coordinates":[[[500100,3000000],[500200,3000000],[500200,3000100],[500100,3000000]]]}"""), area),
            PrintFeature(g("""{"type":"Point","coordinates":[500300,3000000]}"""), point),
            legend = listOf("断层" to line, "地层" to area, "点" to point),
        )
        assertEquals(listOf(listOf(2.0, 1.0), listOf(2.0, 1.0)), paper.dashed.filter { it.first == red }.map { it.second })
        assertEquals(4, paper.lines.count { it.third == blue }, "round the area and the point, on the map and in the legend")
        val name = paper.texts.indexOfFirst { it.text == "断层" }
        assertEquals(null, paper.halos[name])
        val middle = sheet.place(Xy(499_950.0, 3_000_000.0))
        assertEquals(middle.x + 1 - paper.width("断层", 2.0) / 2, paper.texts[name].at.x, 1e-9)
        assertTrue(paper.texts[name].at.y < middle.y - 1, "above its line")
    }

    @Test
    fun geometriesThatAreNoneAreLeftOut() {
        val paper = drawn(
            PrintFeature(null, look(Shapes.POINT), "空"),
            PrintFeature(g("""{"type":"LineString","coordinates":[]}"""), look(Shapes.LINE), "空"),
            PrintFeature(g("""{"type":"LineString","coordinates":[[500000,3000000],[500000,3000000]]}"""), look(Shapes.LINE), "空"),
            PrintFeature(g("""{"type":"Polygon","coordinates":[]}"""), look(Shapes.AREA), "空"),
            PrintFeature(g("""{"type":"Polygon","coordinates":[[]]}"""), look(Shapes.AREA), "空"),
            PrintFeature(g("""{"type":"GeometryCollection","geometries":[{"type":"Point","coordinates":[500100,3000000]}]}"""), look(Shapes.POINT), "有"),
        )
        assertTrue(paper.said("空").isEmpty())
        assertEquals(1, paper.said("有").size)
    }

    @Test
    fun theFootSaysTheScaleAndTheLegendSaysWhatDidNotFit() {
        val one = drawn(legend = listOf("地质点" to look(Shapes.POINT)))
        assertEquals(1, one.said("1:10 000").size)
        assertEquals(1, one.said("500 m").size)
        assertEquals(1, one.said("CGCS2000").size)
        assertEquals(1, one.said("地质点").size)
        assertEquals(2, one.said("500000").size, "an easting above and below")
        assertEquals(2, one.said("3000000").size)
        // Three columns of seven beside the notes.
        val full = drawn(legend = List(21) { "层$it" to look(Shapes.AREA) })
        assertEquals(21, full.texts.count { it.text.startsWith("层") })
        val over = drawn(legend = List(30) { "层$it" to look(Shapes.AREA) })
        assertEquals(20, over.texts.count { it.text.startsWith("层") })
        assertEquals(1, over.said("另有 10 项").size)
        // A title too long for the sheet is cut.
        val long = drawn(title = "很长".repeat(200))
        val title = long.texts.single { it.text.startsWith("很长") }
        assertTrue(title.text.endsWith("…") && title.at.x > 0 && title.at.x + title.text.length * title.size / 2 < sheet.width)
        for (t in over.texts) assertTrue(t.at.y < sheet.height - 3 && t.at.x >= 0, "${t.text} at ${t.at}")
    }

    /** A contour of 300 000 vertices, most closer than paper shows: drawn, with far fewer. */
    @Test
    fun verticesTooCloseToTellApartAreNotAllInTheFile() {
        val far = (0..300_000).joinToString(",") { "[${499_500 + it * 0.003},${3_000_000 + (it % 2) * 0.01}]" }
        val paper = drawn(PrintFeature(g("""{"type":"LineString","coordinates":[$far]}"""), look(Shapes.LINE)))
        val line = paper.lines.single { it.third == red }.first
        assertTrue(line.size in 1000..2300, "${line.size}") // 90 mm, at 0.04 mm or more
        assertEquals(sheet.place(Xy(500_400.0, 3_000_000.0)).x, line.last().x, 1e-6)
    }

    /** Areas of random corners, many crossing themselves and most sticking out: what is cut is inside just where the area is, asked of 200 places in the box each. */
    @Test
    fun whatIsCutIsTheAreaWithinTheBox() {
        val random = java.util.Random(20261223)
        val box = Box(0.0, 0.0, 10.0, 7.0)
        // By how many sides lie to the right of it: odd is inside, as a hole or a loop is filled.
        fun inside(ring: List<Xy>, p: Xy) = (ring + ring.take(1)).zipWithNext().count { (a, b) -> (a.y > p.y) != (b.y > p.y) && a.x + (p.y - a.y) * (b.x - a.x) / (b.y - a.y) > p.x } % 2 == 1
        repeat(300) { n ->
            val ring = List(3 + random.nextInt(12)) { Xy(random.nextDouble() * 24 - 7, random.nextDouble() * 20 - 6) }
            val cut = MapDrawing.cut(ring, box)
            for (p in cut) assertTrue(p.x in -1e-9..10 + 1e-9 && p.y in -1e-9..7 + 1e-9, "$p of $n")
            repeat(200) {
                val p = Xy(random.nextDouble() * 10, random.nextDouble() * 7)
                assertEquals(inside(ring, p), inside(cut, p), "$p of $n")
            }
        }
        // Sides along the box's own, a ring round all of it, and one that only touches a corner.
        assertEquals(70.0, area(MapDrawing.cut(listOf(Xy(-5.0, -5.0), Xy(20.0, -5.0), Xy(20.0, 20.0), Xy(-5.0, 20.0)), box)), 1e-9)
        assertEquals(70.0, area(MapDrawing.cut(listOf(Xy(0.0, 0.0), Xy(10.0, 0.0), Xy(10.0, 7.0), Xy(0.0, 7.0)), box)), 1e-9)
        assertEquals(0.0, area(MapDrawing.cut(listOf(Xy(10.0, 7.0), Xy(12.0, 7.0), Xy(12.0, 9.0)), box)), 1e-9)
    }

    private fun area(ring: List<Xy>) = abs((ring + ring.take(1)).zipWithNext().sumOf { (a, b) -> a.x * b.y - b.x * a.y } / 2)
}
