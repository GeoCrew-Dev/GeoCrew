package org.geocrew.core.report

import java.io.OutputStream
import java.io.Writer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.geocrew.core.geology.SvgPaper

/**
 * Writes a report as a Word document: Office Open XML (ECMA-376), a zip of
 * XML files and the pictures, each read and written one after the other, so
 * that only one is in memory.
 */
object Docx {
    // English metric units, Word's measure for pictures, to a millimetre; and twentieths of a point, for the page.
    private const val EMU = 36_000
    private const val TWIPS = 1440 / 25.4

    private fun twips(mm: Double) = Math.round(mm * TWIPS)

    private fun escaped(s: String) = SvgPaper.escaped(s)

    /** Writes [blocks] to [out], [title] in its properties; [look] is asked now and then whether to go on. */
    fun write(blocks: Sequence<Block>, out: OutputStream, title: String, look: () -> Unit = {}) {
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
                """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
                    """<Default Extension="xml" ContentType="application/xml"/><Default Extension="jpg" ContentType="image/jpeg"/><Default Extension="png" ContentType="image/png"/>""" +
                    """<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>""" +
                    """<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>""" +
                    """<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>""" +
                    """<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>""",
            )
        }
        entry("_rels/.rels") {
            it.write(
                """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                    """<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>""" +
                    """<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>""",
            )
        }
        entry("docProps/core.xml") {
            it.write("""<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>${escaped(title)}</dc:title></cp:coreProperties>""")
        }
        entry("word/styles.xml") { it.write(STYLES) }
        entry("word/footer1.xml") {
            it.write("""<w:ftr xmlns:w="$W"><w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText xml:space="preserve"> PAGE </w:instrText></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r></w:p></w:ftr>""")
        }
        val pictures = ArrayList<Picture>()
        entry("word/document.xml") { w ->
            w.write("""<w:document xmlns:w="$W" xmlns:r="$R" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="$A" xmlns:pic="$PIC"><w:body>""")
            // The pages since they last changed: upright, or on their side for a wide drawing; and whether more than headings is on them.
            var wide: Pair<Double, Double>? = null
            var more = false
            for (b in blocks) {
                look()
                val next = (b as? Block.Drawing)?.let { ReportPage.wide(it.figure) }
                if (wide != null || (next != null && more)) {
                    w.write("<w:p><w:pPr>${pages(wide)}</w:pPr></w:p>")
                    wide = null
                    more = false
                    // That began a new page already.
                    if (b == Block.NewPage) continue
                }
                if (next != null) wide = next
                if (b !is Block.Heading) more = true
                block(w, b, pictures)
            }
            w.write("${pages(wide)}</w:body></w:document>")
        }
        // Photos are packed already: they go in as they are. Not by setLevel, which spoils what follows on some phones (Android 12's zlib).
        pictures.forEachIndexed { i, p ->
            look()
            val bytes = p.bytes()
            zip.putNextEntry(
                ZipEntry("word/media/image${i + 1}.${if (p.png) "png" else "jpg"}").apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(bytes) }.value
                },
            )
            zip.write(bytes)
            zip.closeEntry()
        }
        entry("word/_rels/document.xml.rels") { w ->
            w.write("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$R/styles" Target="styles.xml"/><Relationship Id="rId2" Type="$R/footer" Target="footer1.xml"/>""")
            pictures.forEachIndexed { i, p -> w.write("""<Relationship Id="rIdP${i + 1}" Type="$R/image" Target="media/image${i + 1}.${if (p.png) "png" else "jpg"}"/>""") }
            w.write("</Relationships>")
        }
        zip.finish()
    }

    // A run of text, its line breaks kept.
    private fun run(text: String, bold: Boolean = false): String = text.split('\n').joinToString("<w:r><w:br/></w:r>") {
        """<w:r>${if (bold) "<w:rPr><w:b/></w:rPr>" else ""}<w:t xml:space="preserve">${escaped(it)}</w:t></w:r>"""
    }

    // What the pages before it are like, up to the last that said so: A4, or [wide].
    private fun pages(wide: Pair<Double, Double>?): String {
        val margin = twips(ReportPage.MARGIN)
        val size = if (wide == null) """w:w="${twips(ReportPage.WIDTH)}" w:h="${twips(ReportPage.HEIGHT)}"""" else """w:w="${twips(wide.first)}" w:h="${twips(wide.second)}" w:orient="landscape""""
        return """<w:sectPr><w:footerReference w:type="default" r:id="rId2"/><w:pgSz $size/><w:pgMar w:top="$margin" w:right="$margin" w:bottom="$margin" w:left="$margin" w:header="720" w:footer="560" w:gutter="0"/></w:sectPr>"""
    }

    private fun paragraph(style: String?, runs: String, more: String = ""): String =
        "<w:p>${if (style == null && more.isEmpty()) "" else "<w:pPr>${style?.let { """<w:pStyle w:val="$it"/>""" }.orEmpty()}$more</w:pPr>"}$runs</w:p>"

    private fun block(w: Writer, b: Block, pictures: MutableList<Picture>) {
        when (b) {
            is Block.Heading -> w.write(paragraph("Heading${b.level.coerceIn(1, 4)}", run(b.text)))
            is Block.Paragraph -> w.write(paragraph(if (b.small) "Note" else null, (if (b.name.isEmpty()) "" else run(b.name, bold = true)) + run(b.text)))
            is Block.Table -> table(w, b)
            is Block.Pictures -> {
                // A table with no lines holds them side by side.
                val wide = (ReportPage.INSIDE - (b.across - 1) * ReportPage.GAP) / b.across
                w.write("""<w:tbl><w:tblPr><w:tblW w:w="${twips(ReportPage.INSIDE)}" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="${twips(ReportPage.GAP)}" w:type="dxa"/></w:tblCellMar></w:tblPr><w:tblGrid>""")
                repeat(b.across) { w.write("""<w:gridCol w:w="${twips(ReportPage.INSIDE / b.across)}"/>""") }
                w.write("</w:tblGrid>")
                for (row in b.pictures.chunked(b.across)) {
                    w.write("<w:tr><w:trPr><w:cantSplit/></w:trPr>")
                    for (i in 0 until b.across) {
                        w.write("""<w:tc><w:tcPr><w:tcW w:w="${twips(ReportPage.INSIDE / b.across)}" w:type="dxa"/></w:tcPr>""")
                        val cell = row.getOrNull(i)
                        if (cell == null) {
                            w.write("<w:p/>")
                        } else {
                            val (p, says) = cell
                            val scale = minOf((wide - ReportPage.GAP / 2) / p.width, ReportPage.TALLEST / p.height)
                            w.write(paragraph(null, inline(p, p.width * scale, p.height * scale, pictures), "<w:keepNext/>"))
                            w.write(paragraph("Note", run(says)))
                        }
                        w.write("</w:tc>")
                    }
                    w.write("</w:tr>")
                }
                // Word joins two tables with nothing between them.
                w.write("</w:tbl>" + paragraph("Gap", ""))
            }
            is Block.Drawing -> w.write(paragraph(null, inline(b.picture, b.figure.width, b.figure.height, pictures), """<w:jc w:val="center"/>"""))
            Block.NewPage -> w.write("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
        }
    }

    private fun table(w: Writer, t: Block.Table) {
        val shares = t.columns.sum()
        val widths = t.columns.map { twips(it / shares * ReportPage.INSIDE) }
        w.write("""<w:tbl><w:tblPr><w:tblStyle w:val="Lines"/><w:tblW w:w="${widths.sum()}" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid>""")
        for (c in widths) w.write("""<w:gridCol w:w="$c"/>""")
        w.write("</w:tblGrid>")
        fun row(cells: List<String>, head: Boolean) {
            w.write("<w:tr>" + if (head) "<w:trPr><w:cantSplit/><w:tblHeader/></w:trPr>" else "")
            widths.forEachIndexed { i, c ->
                w.write("""<w:tc><w:tcPr><w:tcW w:w="$c" w:type="dxa"/>${if (head) """<w:shd w:val="clear" w:color="auto" w:fill="ECECEC"/>""" else ""}</w:tcPr>""")
                w.write(paragraph("Cell", run(cells.getOrElse(i) { "" }, bold = head)))
                w.write("</w:tc>")
            }
            w.write("</w:tr>")
        }
        if (t.head.isNotEmpty()) row(t.head, true)
        for (r in t.rows) row(r, false)
        w.write("</w:tbl>" + paragraph("Gap", ""))
    }

    // A picture in a line of text, [wide] by [high] mm.
    private fun inline(p: Picture, wide: Double, high: Double, pictures: MutableList<Picture>): String {
        pictures += p
        val n = pictures.size
        val cx = Math.round(wide * EMU)
        val cy = Math.round(high * EMU)
        return """<w:r><w:drawing><wp:inline distT="0" distB="0" distL="0" distR="0"><wp:extent cx="$cx" cy="$cy"/><wp:docPr id="$n" name="$n"/><a:graphic><a:graphicData uri="$PIC">""" +
            """<pic:pic><pic:nvPicPr><pic:cNvPr id="$n" name="$n"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="rIdP$n"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""" +
            """<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"""
    }

    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val PIC = "http://schemas.openxmlformats.org/drawingml/2006/picture"

    // Word's own names for headings, so that its outline and contents find them; the fonts are what Word uses for Chinese.
    private val STYLES = buildString {
        append("""<w:styles xmlns:w="$W"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="宋体"/><w:sz w:val="21"/><w:szCs w:val="21"/></w:rPr></w:rPrDefault>""")
        append("""<w:pPrDefault><w:pPr><w:spacing w:after="60" w:line="288" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>""")
        append("""<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>""")
        listOf(36, 28, 24, 22).forEachIndexed { i, size ->
            append("""<w:style w:type="paragraph" w:styleId="Heading${i + 1}"><w:name w:val="heading ${i + 1}"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:spacing w:before="${240 - 50 * i}" w:after="80"/><w:outlineLvl w:val="$i"/></w:pPr>""")
            append("""<w:rPr><w:rFonts w:eastAsia="黑体"/><w:b/><w:sz w:val="$size"/><w:szCs w:val="$size"/></w:rPr></w:style>""")
        }
        append("""<w:style w:type="paragraph" w:styleId="Note"><w:name w:val="Note"/><w:basedOn w:val="Normal"/><w:rPr><w:color w:val="5A5A5A"/><w:sz w:val="17"/><w:szCs w:val="17"/></w:rPr></w:style>""")
        append("""<w:style w:type="paragraph" w:styleId="Cell"><w:name w:val="Cell"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="0" w:line="252" w:lineRule="auto"/></w:pPr><w:rPr><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr></w:style>""")
        append("""<w:style w:type="paragraph" w:styleId="Gap"><w:name w:val="Gap"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="0" w:line="120" w:lineRule="exact"/></w:pPr></w:style>""")
        append("""<w:style w:type="table" w:styleId="Lines"><w:name w:val="Lines"/><w:tblPr><w:tblBorders>""")
        for (side in listOf("top", "left", "bottom", "right", "insideH", "insideV")) append("""<w:$side w:val="single" w:sz="4" w:space="0" w:color="8A8A8A"/>""")
        append("""</w:tblBorders><w:tblCellMar><w:left w:w="80" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr></w:style></w:styles>""")
    }
}
