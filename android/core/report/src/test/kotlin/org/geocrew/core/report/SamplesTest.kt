package org.geocrew.core.report

import org.geocrew.core.geology.NumberOrder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.geocrew.core.geology.FigurePaper
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

class SamplesTest {
    /** Keeps what is drawn: a character as wide as it is high, half that for a letter. */
    private class Kept : FigurePaper {
        val texts = ArrayList<Triple<String, Xy, Double>>()
        val areas = ArrayList<List<List<Xy>>>()
        val lines = ArrayList<List<Xy>>()
        override fun area(rings: List<List<Xy>>, color: Int) { areas += rings }
        override fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double>) { lines += points }
        override fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean, turn: Double, halo: Int?) { texts += Triple(text, at, size) }
        override fun width(text: String, size: Double, bold: Boolean) = text.sumOf { (if (it.code > 0x2e80) 1.0 else 0.5) } * size
        override fun within(box: Box, draw: () -> Unit) = draw()
        override fun circle(centre: Xy, radius: Double, fill: Int?, rim: Int?, width: Double) = Unit
        override fun inside(rings: List<List<Xy>>, draw: () -> Unit) = draw()
    }

    private val code = List(21) { row -> BooleanArray(21) { (it + row) % 3 == 0 } }

    private fun drawn(labels: List<SampleLabel>, sheet: LabelSheet, skip: Int = 0) = SampleLabels.pages(labels, sheet, skip).map { f -> Kept().also { f.draw(it) } }.toList()

    @Test
    fun labelsFillThePagesInOrder() {
        val labels = (1..50).map { SampleLabel("YP%03d".format(it), listOf("岩石"), code) }
        val pages = drawn(labels, LabelSheet.TWENTY_FOUR, skip = 2)
        // The two places used before stay empty: 22 on the first page, 24 on the second, 4 on the third.
        assertEquals(listOf(22, 24, 4), pages.map { p -> p.texts.count { it.first.startsWith("YP") } })
        val first = pages[0].texts.first()
        assertEquals("YP001", first.first)
        assertTrue(first.second.x > 140, "the third place of the first row")
        // One page's ground and 22 codes, each filled at once.
        assertEquals(23, pages[0].areas.size)
        assertEquals(1, drawn(labels.take(24), LabelSheet.TWENTY_FOUR).size, "a full page is not followed by an empty one")
        assertFailsWith<IllegalArgumentException> { SampleLabels.pages(labels, LabelSheet.TEN, 10) }
    }

    @Test
    fun theProjectStandsAtTheFootClearOfWhatIsOverIt() {
        for (sheet in LabelSheet.entries) {
            val page = drawn(listOf(SampleLabel("YP001", List(12) { "第 $it 行" }, code, "河滩勘察")), sheet).single()
            val foot = page.texts.single { it.first == "河滩勘察" }
            assertTrue(page.texts.filter { it !== foot }.all { it.second.y <= foot.second.y - foot.third }, "$sheet: ${page.texts}")
            assertTrue(page.texts.size > 2)
        }
    }

    @Test
    fun nothingOnALabelLeavesIt() {
        val long = SampleLabel("2026-HBSD-TRHJ-0001-B-0012-平行样", listOf("土壤", "砷、镉、铅、汞、铬、铜、镍、锌、六价铬、石油烃、挥发性有机物、半挥发性有机物", "2026-12-24 09:30", "D001", "很多行", "再一行", "又一行"), code)
        for (sheet in LabelSheet.entries) {
            val page = drawn(List(sheet.count) { long }, sheet).single()
            assertTrue(page.areas.drop(1).flatten().flatten().all { it.x in 3.9..206.1 && it.y in 3.9..293.1 }, "$sheet: a printer leaves the edge blank")
            for ((text, at, size) in page.texts) {
                val column = (at.x / sheet.width).toInt()
                val row = ((at.y - sheet.top) / sheet.height).toInt()
                assertTrue(at.x + page.width(text, size, false) <= (column + 1) * sheet.width - 3.9, "$sheet: $text goes past its label")
                assertTrue(at.y <= sheet.top + (row + 1) * sheet.height - 3, "$sheet: $text goes below its label")
            }
            // The whole number is there, however long: what a label is for.
            val number = page.texts.take(6).takeWhile { it.first != "土壤" }.joinToString("") { it.first }
            assertEquals(long.number, number)
            // What did not fit says so.
            assertTrue(page.texts.none { it.first.startsWith("砷") } || page.texts.any { it.first.endsWith("…") })
        }
    }

    @Test
    fun numbersComeInTheOrderPeopleReadThem() {
        assertEquals(listOf("YP2", "YP10", "YP010b", "ZK1-3", "ZK1-12", "ZK2-1"), listOf("ZK1-12", "YP10", "ZK2-1", "YP010b", "ZK1-3", "YP2").sortedWith(NumberOrder))
        // Longer than any number holds.
        assertEquals(listOf("9", "99999999999999999999999", "100000000000000000000000"), listOf("100000000000000000000000", "9", "99999999999999999999999").sortedWith(NumberOrder))
        assertEquals(listOf("", "01", "1"), listOf("1", "", "01").sortedWith(NumberOrder), "the same number written two ways has an order too")
    }

    private fun parts(bytes: ByteArray) = ZipInputStream(ByteArrayInputStream(bytes)).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() } }

    @Test
    fun theFormAsExcelKeepsNumbersAsNumbersAndTextAsText() {
        val form = SampleForm("送样单", listOf("工程" to "测区 <1>", "送样人" to ""), listOf("样品编号", "深度", "砷"), listOf(listOf("007", 1.5, "<0.05"), listOf("YP2", null, "12")), zh = true)
        val parts = parts(ByteArrayOutputStream().also { Xlsx.write(form.sheet(), it) }.toByteArray())
        for ((name, bytes) in parts) if (name.endsWith(".xml") || name.endsWith(".rels")) DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        val sheet = String(parts.getValue("xl/worksheets/sheet1.xml"))
        fun cell(place: String) = Regex("""<c r="$place" s="\d"([^>]*?)(/>|>(.*?)</c>)""").find(sheet)!!
        assertTrue("""t="inlineStr"""" in cell("B5").groupValues[1] && ">007<" in cell("B5").value)
        assertEquals("<v>1.5</v>", cell("C5").groupValues[3])
        assertTrue(">&lt;0.05<" in cell("D5").value)
        assertEquals("", cell("C6").groupValues[3], "nothing measured is an empty cell, not 0")
        assertTrue("""t="inlineStr"""" in cell("D6").groupValues[1], "a text field's 12 stays text")
        assertEquals("<v>2</v>", cell("A6").groupValues[3])
        assertTrue("测区 &lt;1&gt;" in cell("B2").value)
        assertTrue("'送样单'!\$4:\$4" in String(parts.getValue("xl/workbook.xml")))
    }

    @Test
    fun aSheetsNameIsOneExcelTakes() {
        assertEquals("a_b_c", Xlsx.sheetName("a/b:c"))
        assertEquals("Sheet1", Xlsx.sheetName("''"))
        assertEquals(31, Xlsx.sheetName("很长".repeat(30)).length)
        assertEquals(listOf("A", "Z", "AA", "AZ", "BA"), listOf(0, 25, 26, 51, 52).map(Xlsx::column))
    }

    @Test
    fun theFormAsWordHasRoomToSign() {
        val form = SampleForm("Samples sent", listOf("Project" to "P", "Sent by" to "", "Phone" to ""), listOf("Sample number"), listOf(listOf("S001")), zh = false)
        val tables = form.blocks().filterIsInstance<Block.Table>().toList()
        assertEquals(listOf(listOf("Project", "P", "Sent by", ""), listOf("Phone", "", "", "")), tables[0].rows)
        assertEquals(listOf("No.", "Sample number"), tables[1].head)
        assertEquals(listOf(listOf("1", "S001")), tables[1].rows)
        assertEquals("Received by (signature)", tables[2].rows[0][2])
    }
}
