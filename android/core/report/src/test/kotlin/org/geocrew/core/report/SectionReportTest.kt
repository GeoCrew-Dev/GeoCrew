package org.geocrew.core.report

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.geocrew.core.geology.MeasuredSection
import org.geocrew.core.geology.SectionBed
import org.geocrew.core.geology.SectionLeg
import org.geocrew.core.project.Planes.Plane

class SectionReportTest {
    private val east = Plane(90.0, 60.0)
    private val legs = listOf(SectionLeg(1, "0-1", 90.0, 30.0, 100.0, 812.0, "沟口"), SectionLeg(2, "1-2", 0.0, 0.0, 50.0))

    // By hand: 40 m square across the beds; 60 m more that go by the same attitude, its middle 50 m from there and 55 from the next; then a bed dipping back at the traverse.
    private val beds = listOf(
        SectionBed(11, "1", "0-1", 40.0, "灰岩", "D1", east, "见珊瑚"), SectionBed(12, "2", "0-1", null, "007", null, null), SectionBed(13, "3", "1-2", null, "页岩", "D2", Plane(180.0, 30.0)),
    )

    @Test
    fun theTablesSayWhatWasMeasuredAndWhatItComesTo() {
        val report = SectionReport(MeasuredSection.of(legs, beds).first!!, "P1", zh = true)
        assertEquals(listOf<Any?>("0-1", 90L, 30L, 100.0, 86.6, 50.0, 86.6, 862.0, 86.6, 0.0, "沟口"), report.legs().rows[0])
        assertEquals(listOf<Any?>("1-2", 0L, 0L, 50.0, 50.0, 0.0, 136.6, 862.0, 86.6, 50.0, null), report.legs().rows[1])
        assertEquals("终点高程（米）", report.legs().head[7])
        val rows = report.beds().rows
        assertEquals(listOf<Any?>("1", "D1", "灰岩", "0-1 的 0 米", "0-1 的 40 米", 40.0, 90L, 60L, "本层", 40.0, 40.0, "见珊瑚"), rows[0])
        assertEquals(listOf<Any?>("第 1 层", 60.0, 100.0), rows[1].slice(8..10))
        // North over beds dipping 30° south: sin 30 × 50 the other way.
        assertEquals(listOf<Any?>(-25.0, 75.0), rows[2].slice(9..10))
        assertEquals(4, report.notes().size)
        assertEquals(emptyList(), report.warnings())
        for (sheet in listOf(report.legs(), report.beds())) assertTrue(sheet.rows.all { it.size == sheet.head.size })
        // Walked down through the beds, the thicknesses count as such all the same.
        val back = SectionReport(MeasuredSection.of(listOf(SectionLeg(1, "0-1", 270.0, -30.0, 100.0)), listOf(SectionBed(11, "1", "0-1", null, null, null, east))).first!!, "P1", zh = false)
        assertEquals(listOf<Any?>(100.0, 100.0), back.beds().rows.single().slice(9..10))
        assertEquals("Rise so far (m)", back.legs().head[7])
    }

    @Test
    fun aFileSaysItselfWhatMakesItsNumbersWrong() {
        val wrong = listOf(SectionBed(11, "1", "0-1", 40.0, null, null, east), SectionBed(12, "2", "0-1", 900.0, null, null, east), SectionBed(13, "3", "0-1", null, null, null, east, "含化石"))
        val gap = listOf(SectionLeg(1, "0-1", 90.0, 0.0, 100.0), SectionLeg(2, "3-4", 90.0, 0.0, 50.0))
        val report = SectionReport(MeasuredSection.of(gap, wrong).first!!, "P1", zh = true)
        assertEquals(listOf("1 到 3 之间少一条导线，后面的位置和厚度都不对。", "第 2 层填得不对，没有算进去，它那一段算到了第 3 层里。"), report.warnings())
        assertEquals("含化石 （含没算进去的第 2 层）", report.beds().rows[1].last())
        assertEquals(listOf("注意", "注意"), report.beds().about.map { it.first })
        val said = report.blocks(null, emptyList()) { Picture(1, 1) { byteArrayOf() } }.toList()
        assertEquals(listOf("注意：", "注意："), said.drop(1).take(2).map { (it as Block.Paragraph).name })
    }

    @Test
    fun theColumnHasTheYoungestOnTopAndNoBedTwice() {
        val section = MeasuredSection.of(legs, beds).first!!
        val (up, out) = section.column(lastOnTop = true)
        assertEquals(1, out, "the one walked back through")
        assertEquals(listOf("2", "1"), up.map { it.name })
        assertEquals(listOf(0.0, 60.0, 60.0, 100.0), up.flatMap { listOf(it.top, it.bottom) }.map { Math.round(it * 1e6) / 1e6 })
        assertEquals(listOf("1", "2"), section.column(lastOnTop = false).first.map { it.name })
        // Without any attitude there is no column.
        assertEquals(0 to 1, MeasuredSection.of(legs, listOf(SectionBed(1, "1", "0-1", 5.0, null, null, null))).first!!.column(true).let { it.first.size to it.second })
    }

    @Test
    fun aWorkbookHoldsBothTables() {
        val report = SectionReport(MeasuredSection.of(legs, beds).first!!, "P1", zh = true)
        val out = ByteArrayOutputStream().also { Xlsx.write(listOf(report.legs(), report.beds(), report.beds()), it) }.toByteArray()
        val parts = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(out)).use { zip -> while (true) { val e = zip.nextEntry ?: break; parts[e.name] = zip.readBytes() } }
        for ((name, bytes) in parts) DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(bytes)).also { assertTrue(it.documentElement != null, name) }
        val book = String(parts.getValue("xl/workbook.xml"))
        for (name in listOf("导线表", "分层表", "分层表 2")) assertTrue("name=\"$name\"" in book, book)
        assertTrue("007" in String(parts.getValue("xl/worksheets/sheet2.xml")) && "灰岩" !in String(parts.getValue("xl/worksheets/sheet1.xml")))
        assertFalse("xl/worksheets/sheet4.xml" in parts)
    }
}
