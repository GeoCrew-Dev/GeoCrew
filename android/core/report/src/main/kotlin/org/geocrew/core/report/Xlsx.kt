package org.geocrew.core.report

import java.io.OutputStream
import java.io.Writer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.geocrew.core.geology.SvgPaper

/** A sheet of a workbook: [title] over it, then lines of a name and what is said of it ([about]), then a table: its [head] and [rows], each a text, a number or nothing. */
class Sheet(val name: String, val title: String, val about: List<Pair<String, String>>, val head: List<String>, val rows: List<List<Any?>>)

/** Writes sheets as an Excel workbook: Office Open XML (ECMA-376), a zip of XML files. Numbers are numbers there; text stays text, however much it looks like one (007, <0.05). */
object Xlsx {
    private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    // The styles by their places in cellXfs: the title, a name, the table's head, its text, its numbers.
    private const val TITLE = 1
    private const val NAME = 2
    private const val HEAD = 3
    private const val TEXT = 4
    private const val NUMBER = 5

    /** The column's letters: 0 is A, 26 AA. */
    internal fun column(at: Int): String = if (at < 26) ('A' + at).toString() else column(at / 26 - 1) + ('A' + at % 26)

    /** A name Excel takes for a sheet: at most 31 characters, none of []:*?/\, no apostrophe at an end. */
    internal fun sheetName(name: String): String = name.replace(Regex("""[\[\]:*?/\\\u0000-\u001f]"""), "_").trim().take(31).trim('\'', ' ').ifEmpty { "Sheet1" }

    fun write(sheet: Sheet, out: OutputStream, look: () -> Unit = {}) = write(listOf(sheet), out, look)

    /** Writes [sheets] as one workbook, in that order; of names Excel takes for the same the later get a number. */
    fun write(sheets: List<Sheet>, out: OutputStream, look: () -> Unit = {}) {
        require(sheets.isNotEmpty()) { "a workbook has a sheet" }
        val names = ArrayList<String>()
        for (s in sheets) {
            val name = sheetName(s.name)
            names += generateSequence(1) { it + 1 }.map { if (it == 1) name else name.take(27) + " $it" }.first { n -> names.none { it.equals(n, ignoreCase = true) } }
        }
        // The table's head is printed on every page.
        val heads = sheets.map { (if (it.title.isEmpty()) 0 else 1) + it.about.size + 1 }
        val zip = ZipOutputStream(out)
        fun entry(name: String, write: (Writer) -> Unit) {
            zip.putNextEntry(ZipEntry(name))
            val w = zip.writer(Charsets.UTF_8).buffered()
            w.write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" + "\n")
            write(w)
            w.flush()
            zip.closeEntry()
        }
        entry("[Content_Types].xml") {
            it.write(
                """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>""" +
                    """<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""" +
                    sheets.indices.joinToString("") { i -> """<Override PartName="/xl/worksheets/sheet${i + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""" } +
                    """<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""",
            )
        }
        entry("_rels/.rels") { it.write("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$R/officeDocument" Target="xl/workbook.xml"/></Relationships>""") }
        entry("xl/_rels/workbook.xml.rels") {
            it.write("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
            for (i in sheets.indices) it.write("""<Relationship Id="rId${i + 1}" Type="$R/worksheet" Target="worksheets/sheet${i + 1}.xml"/>""")
            it.write("""<Relationship Id="rId${sheets.size + 1}" Type="$R/styles" Target="styles.xml"/></Relationships>""")
        }
        entry("xl/workbook.xml") {
            it.write("""<workbook xmlns="$MAIN" xmlns:r="$R"><sheets>""")
            for ((i, name) in names.withIndex()) it.write("""<sheet name="${SvgPaper.escaped(name)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>""")
            it.write("</sheets><definedNames>")
            for ((i, name) in names.withIndex()) {
                it.write("""<definedName name="_xlnm.Print_Titles" localSheetId="$i">'${SvgPaper.escaped(name.replace("'", "''"))}'!${'$'}${heads[i]}:${'$'}${heads[i]}</definedName>""")
            }
            it.write("</definedNames></workbook>")
        }
        entry("xl/styles.xml") { it.write(STYLES) }
        for ((i, s) in sheets.withIndex()) entry("xl/worksheets/sheet${i + 1}.xml") { w -> sheet(w, s, heads[i], look) }
        zip.finish()
    }

    private fun sheet(w: Writer, s: Sheet, head: Int, look: () -> Unit) {
        val across = maxOf(1, s.head.size)
        w.write("""<worksheet xmlns="$MAIN"><sheetPr><pageSetUpPr fitToPage="1"/></sheetPr><sheetFormatPr defaultRowHeight="15"/><cols>""")
        for (i in 0 until across) {
            // As wide as its longest text, a Chinese character counting as two, within reason.
            val longest = maxOf(widthOf(s.head.getOrNull(i).orEmpty()), s.rows.maxOfOrNull { widthOf(it.getOrNull(i)?.toString().orEmpty()) } ?: 0)
            w.write("""<col min="${i + 1}" max="${i + 1}" width="${(longest + 2).coerceIn(8, 40)}" customWidth="1"/>""")
        }
        w.write("</cols><sheetData>")
        var row = 1
        if (s.title.isNotEmpty()) {
            w.write("""<row r="1" ht="26" customHeight="1">${cell(0, 1, s.title, TITLE)}</row>""")
            row++
        }
        for ((name, says) in s.about) {
            w.write("""<row r="$row">${cell(0, row, name, NAME)}${cell(1, row, says, 0)}</row>""")
            row++
        }
        check(row == head)
        for (cells in listOf(s.head) + s.rows) {
            look()
            w.write("""<row r="$row">""")
            for (i in 0 until across) w.write(cell(i, row, cells.getOrNull(i), if (row == head) HEAD else TEXT))
            w.write("</row>")
            row++
        }
        w.write("</sheetData>")
        if (s.title.isNotEmpty() && across > 1) w.write("""<mergeCells count="1"><mergeCell ref="A1:${column(across - 1)}1"/></mergeCells>""")
        w.write("""<pageMargins left="0.5" right="0.5" top="0.6" bottom="0.6" header="0.3" footer="0.3"/><pageSetup paperSize="9" orientation="${if (across > 6) "landscape" else "portrait"}" fitToHeight="0"/><headerFooter><oddFooter>&amp;C&amp;P / &amp;N</oddFooter></headerFooter></worksheet>""")
    }

    private fun widthOf(text: String): Int = text.lineSequence().maxOf { line -> line.sumOf { (if (it.code > 0x2e80) 2 else 1).toInt() } }

    private fun cell(at: Int, row: Int, v: Any?, style: Int): String {
        val place = column(at) + row
        return when {
            v == null || v == "" -> """<c r="$place" s="$style"/>"""
            v is Number && v.toDouble().isFinite() -> """<c r="$place" s="${if (style == TEXT) NUMBER else style}"><v>$v</v></c>"""
            else -> """<c r="$place" s="$style" t="inlineStr"><is><t xml:space="preserve">${SvgPaper.escaped(v.toString().take(32_767))}</t></is></c>"""
        }
    }

    private const val LINE = """style="thin"><color rgb="FF8A8A8A"/>"""
    private const val STYLES = """<styleSheet xmlns="$MAIN"><fonts count="3"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="16"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts>""" +
        """<fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFECECEC"/></patternFill></fill></fills>""" +
        """<borders count="2"><border><left/><right/><top/><bottom/><diagonal/></border><border><left $LINE</left><right $LINE</right><top $LINE</top><bottom $LINE</bottom><diagonal/></border></borders>""" +
        """<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="6"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>""" +
        """<xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>""" +
        """<xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1"/>""" +
        """<xf numFmtId="0" fontId="2" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf>""" +
        """<xf numFmtId="49" fontId="0" fillId="0" borderId="1" xfId="0" applyNumberFormat="1" applyBorder="1" applyAlignment="1"><alignment vertical="center" wrapText="1"/></xf>""" +
        """<xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1"><alignment vertical="center"/></xf></cellXfs></styleSheet>"""
}
