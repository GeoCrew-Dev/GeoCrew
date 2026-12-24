package org.geocrew.core.files

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TablesTest {
    private val folder: File = createTempDirectory("tables").toFile()

    @AfterTest
    fun tearDown() {
        folder.deleteRecursively()
    }

    private fun file(name: String, bytes: ByteArray) = File(folder, name).apply { writeBytes(bytes) }
    private fun csv(text: String, charset: Charset = Charsets.UTF_8, mark: ByteArray = ByteArray(0)) = Tables.of(file("表.csv", mark + text.toByteArray(charset))).single()
    private fun problem(name: String, bytes: ByteArray) = assertFailsWith<Tables.Unreadable> { Tables.of(file(name, bytes)) }.problem

    @Test
    fun aCsvIsReadAsItIsWritten() {
        val table = csv("编号,岩性,备注\r\n007,灰岩,\"有裂隙,\"\"溶蚀\"\"\r\n第二行\"\r\n008,,5\" 管\r\n\r\n")
        assertEquals("表", table.name)
        assertEquals(listOf("编号", "岩性", "备注"), table.columns)
        assertEquals(listOf(listOf("007", "灰岩", "有裂隙,\"溶蚀\"\r\n第二行"), listOf("008", null, "5\" 管")), table.rows)
    }

    /** Excel in Chinese saves a CSV in GBK, and its "Unicode text" in UTF-16 with tabs. */
    @Test
    fun aCsvIsReadInWhatItIsWrittenIn() {
        val text = "编号,岩性\n1,砂岩\n"
        val rows = listOf(listOf("1", "砂岩"))
        assertEquals(rows, csv(text).rows)
        assertEquals(rows, csv(text, Charset.forName("GBK")).rows)
        assertEquals(rows, csv(text, mark = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())).rows)
        assertEquals(rows, csv(text.replace(',', '\t'), Charsets.UTF_16LE, byteArrayOf(0xFF.toByte(), 0xFE.toByte())).rows)
        assertEquals(listOf("编号", "岩性"), csv(text, Charset.forName("GBK")).columns)
        assertEquals(rows, csv(text.replace(',', ';')).rows)
        assertEquals(rows, csv("sep=|\n" + text.replace(',', '|')).rows)
    }

    @Test
    fun theHeaderIsUnderTheTitle() {
        val table = csv("某矿区钻孔一览表,,,\n制表：甲,,,\n孔号,深度,,深度\nZK1,120.5,,3\nZK2,,,\n,,,\n")
        assertEquals(listOf("孔号", "深度", "深度 2"), table.columns, "the empty column goes")
        assertEquals(2, table.above)
        assertEquals(listOf(listOf("ZK1", "120.5", "3"), listOf("ZK2", null, null)), table.rows)
        // More cells than the header has.
        assertEquals(listOf("a", "2"), csv("a\n1,x\n").columns)
        assertEquals(Tables.Problem.NOT_TABLE, problem("空.csv", " \n\n".toByteArray()))
        assertEquals(emptyList(), csv("孔号,深度\n").rows)
    }

    /** What an instrument writes, values from the first line on: none of them is lost to being taken for a header. */
    @Test
    fun aTableWithoutAHeaderKeepsItsFirstRow() {
        val table = csv("ZK1,12.5,2.6\nZK2,30,2.7\n")
        assertEquals(false, table.headed)
        assertEquals(listOf("1", "2", "3"), table.columns)
        assertEquals(listOf(listOf("ZK1", "12.5", "2.6"), listOf("ZK2", "30", "2.7")), table.rows)
        // One row alone is a table too, then.
        assertEquals(1, csv("1,108.75,34.02\n").rows.size)
        // Years are what columns are called, and so is a word with a number in it.
        assertEquals(listOf("矿区", "2021", "2022"), csv("矿区,2021,2022\n甲,3,4\n").columns)
        assertEquals(true, csv("孔号,0-10m,10-20m\nZK1,3,4\n").headed)
    }

    /** As some programs write a workbook: its parts under names with a slash before them, or in capitals. */
    @Test
    fun aWorkbookWithSlashesBeforeItsNamesIsRead() {
        val book = zip(
            "/[Content_Types].xml" to "<Types/>",
            "/xl/workbook.xml" to """<workbook xmlns:r="x"><sheets><sheet name="甲" sheetId="1" r:id="r1"/></sheets></workbook>""",
            "/xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="r1" Target="worksheets/Sheet1.xml"/></Relationships>""",
            "/xl/worksheets/sheet1.xml" to """<worksheet><sheetData><row><c r="A1" t="inlineStr"><is><t>孔号</t></is></c></row><row><c r="A2" t="inlineStr"><is><t>ZK1</t></is></c></row></sheetData></worksheet>""",
        )
        assertEquals(listOf(listOf<String?>("ZK1")), Tables.of(file("甲.xlsx", book)).single().rows)
    }

    private fun zip(vararg entries: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> for ((name, text) in entries) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    @Test
    fun aWorkbookGivesItsSheets() {
        val workbook = zip(
            "xl/workbook.xml" to """<?xml version="1.0"?><workbook xmlns:r="x"><sheets><sheet name="样品" sheetId="1" r:id="rId1"/><sheet name="藏" sheetId="2" state="hidden" r:id="rId1"/><sheet name="空" sheetId="3" r:id="rId2"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Target="/xl/worksheets/sheet2.xml"/></Relationships>""",
            "xl/styles.xml" to """<styleSheet><numFmts><numFmt numFmtId="176" formatCode="yyyy&quot;年&quot;m&quot;月&quot;d&quot;日&quot;"/><numFmt numFmtId="177" formatCode="[Red]0.00&quot;米&quot;"/><numFmt numFmtId="178" formatCode="[h]:mm"/></numFmts>
                <cellStyleXfs><xf numFmtId="14"/></cellStyleXfs><cellXfs><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="176"/><xf numFmtId="177"/><xf numFmtId="22"/><xf numFmtId="178"/></cellXfs></styleSheet>""",
            "xl/sharedStrings.xml" to """<sst><si><t>编号</t></si><si><r><t>采</t></r><r><t>样</t></r><rPh><t>cai</t></rPh></si><si><t>007</t></si></sst>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData>
                <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="inlineStr"><is><t>品位</t></is></c><c r="AA1" t="str"><f>A1</f><v>时间 &lt;1</v></c></row>
                <row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2" s="1"><v>46380</v></c><c r="C2" s="3"><v>1.1000000000000001</v></c><c r="AA2" s="4"><v>46380.5</v></c></row>
                <row r="3"><c r="B3" s="2"><v>46380</v></c><c r="C3"><v>1.2E-4</v></c><c r="AA3" s="5"><v>0.25</v></c></row>
                <row r="4"><c r="A4"><v>12</v></c><c r="B4" t="e"><v>#N/A</v></c><c r="C4" t="b"><v>1</v></c><c r="AA4" s="4"><v>46380</v></c></row>
                </sheetData></worksheet>""",
            "xl/worksheets/sheet2.xml" to "<worksheet><sheetData/></worksheet>",
        )
        val table = Tables.of(file("样品.xlsx", workbook)).single()
        assertEquals("样品", table.name)
        assertEquals(listOf("编号", "采样", "品位", "时间 <1"), table.columns)
        assertEquals(
            listOf(listOf("007", "2026-12-24", "1.1", "2026-12-24 12:00:00"), listOf(null, "2026-12-24", "0.00012", "06:00:00"), listOf("12", null, "TRUE", "2026-12-24 00:00:00")),
            table.rows,
        )
        assertEquals(Tables.Problem.NOT_TABLE, problem("坏.xlsx", "abc".toByteArray()))
        assertEquals(Tables.Problem.LOCKED, problem("锁.xlsx", byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte())))
        assertEquals(Tables.Problem.OLD_EXCEL, problem("旧.xls", ByteArray(4)))
        assertEquals(Tables.Problem.NOT_TABLE, problem("断.xlsx", zip("xl/workbook.xml" to "<workbook><sheets>")))
    }

    // A dBASE table: columns (name, type, length) and rows, each value as wide as its column.
    private fun dbf(charset: Charset, columns: List<Triple<String, Char, Int>>, rows: List<List<String>>, gone: Int = -1): ByteArray {
        val out = ByteArrayOutputStream()
        val head = 32 + 32 * columns.size + 1
        val size = 1 + columns.sumOf { it.third }
        out.write(byteArrayOf(3, 126, 12, 24, rows.size.toByte(), 0, 0, 0, head.toByte(), (head shr 8).toByte(), size.toByte(), 0) + ByteArray(20))
        for ((name, type, length) in columns) out.write(name.toByteArray(charset).copyOf(11) + type.code.toByte() + ByteArray(4) + length.toByte() + ByteArray(15))
        out.write(0x0D)
        for ((i, row) in rows.withIndex()) {
            out.write(if (i == gone) '*'.code else ' '.code)
            for ((c, value) in row.withIndex()) value.toByteArray(charset).let { v -> out.write(v + ByteArray(columns[c].third - v.size) { ' '.code.toByte() }) }
        }
        return out.toByteArray()
    }

    @Test
    fun aDbfIsReadInWhatItIsWrittenIn() {
        val columns = listOf(Triple("编号", 'C', 6), Triple("深度", 'N', 8), Triple("日期", 'D', 8), Triple("见水", 'L', 1))
        val rows = listOf(listOf("12", "   10.50", "20261224", "T"), listOf("删掉的", "1", "", "F"), listOf("灰岩", "********", "", "?"))
        for (charset in listOf(Charset.forName("GBK"), Charsets.UTF_8)) {
            val table = Tables.of(file("钻孔.dbf", dbf(charset, columns, rows.map { r -> r.map { if (it == "删掉的") "删" else it } }, gone = 1))).single()
            assertEquals(listOf("编号", "深度", "日期", "见水"), table.columns)
            assertEquals(listOf(listOf("12", "10.5", "2026-12-24", "1"), listOf("灰岩", null, null, null)), table.rows)
            assertEquals(setOf(0), table.words)
        }
        file("钻孔.cpg", "UTF-8".toByteArray())
        assertEquals("ʯ", Tables.of(file("钻孔.dbf", dbf(Charsets.UTF_8, columns.take(1), listOf(listOf("ʯ"))))).single().rows.single().single(), "it says so")
        assertEquals(Tables.Problem.NOT_TABLE, problem("短.dbf", ByteArray(10)))
        assertEquals(Tables.Problem.NOT_TABLE, problem("乱.dbf", ByteArray(100) { 1 }))
    }
}
