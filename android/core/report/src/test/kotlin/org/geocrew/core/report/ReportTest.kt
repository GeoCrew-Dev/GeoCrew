package org.geocrew.core.report

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.geology.Figure
import org.geocrew.core.project.Shapes.Xy
import org.w3c.dom.Document

class ReportTest {
    // Every character a box, a Chinese one as wide as it is high, a letter half of that.
    private val glyphs = Glyphs { c, bold ->
        val wide = if (c[0].code > 0x2e80) 1.0 else 0.5
        Glyph(wide, if (c == " ") emptyList() else listOf(listOf(Xy(0.1, 0.0), Xy(wide - 0.1, 0.0), Xy(wide - 0.1, if (bold) -0.8 else -0.7), Xy(0.1, -0.7))))
    }

    private fun jpeg(width: Int, height: Int, grey: Boolean = false): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(width, height, if (grey) BufferedImage.TYPE_BYTE_GRAY else BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()

    private fun pdf(blocks: List<Block>, title: String = "记录簿"): ByteArray = ByteArrayOutputStream().also { PdfReport.write(blocks.asSequence(), it, glyphs, title) }.toByteArray()

    /** The objects of a PDF by the places its table gives, each as its text up to a stream, and its stream unpacked. */
    private class Read(val bytes: ByteArray) {
        val text = String(bytes, Charsets.ISO_8859_1)
        val objects: Map<Int, Pair<String, String?>>

        init {
            val table = Regex("""startxref\n(\d+)\n%%EOF""").find(text)!!.groupValues[1].toInt()
            assertTrue(text.startsWith("xref\n0 ", table))
            val lines = text.substring(table).lines()
            val count = lines[1].substringAfter(' ').toInt()
            objects = (1 until count).associateWith { n ->
                val at = lines[2 + n].substringBefore(' ').toInt()
                assertTrue(text.startsWith("$n 0 obj\n", at), "object $n is not where the table says")
                val body = text.substring(at, text.indexOf("\nendobj\n", at))
                val stream = body.indexOf("stream\n")
                val head = if (stream < 0) body else body.substring(0, stream)
                val size = Regex("""/Length (\d+)""").find(head)?.groupValues?.get(1)?.toInt()
                val data = if (stream < 0) null else bytes.copyOfRange(at + stream + 7, at + stream + 7 + size!!)
                head to data?.let { if ("/FlateDecode" in head) String(InflaterInputStream(ByteArrayInputStream(it)).readBytes(), Charsets.ISO_8859_1) else String(it, Charsets.ISO_8859_1) }
            }
        }

        val pages: List<Int> = Regex("""/Kids\[([^\]]*)\]""").find(text)!!.groupValues[1].split(" 0 R").mapNotNull { it.trim().toIntOrNull() }

        /** What page [n] says, by what each character's code stands for. */
        fun says(n: Int): String {
            val head = objects.getValue(pages[n]).first
            val fonts = Regex("""/F(\d+) (\d+) 0 R""").findAll(head).associate { m ->
                val font = objects.getValue(m.groupValues[2].toInt()).first
                val map = objects.getValue(Regex("""/ToUnicode (\d+)""").find(font)!!.groupValues[1].toInt()).second!!
                m.groupValues[1] to Regex("""<(..)> <([0-9A-F]+)>""").findAll(map).drop(1).associate { c -> c.groupValues[1] to c.groupValues[2].chunked(4).map { it.toInt(16).toChar() }.joinToString("") }
            }
            val content = objects.getValue(Regex("""/Contents (\d+)""").find(head)!!.groupValues[1].toInt()).second!!
            return Regex("""/F(\d+) [\d.]+ Tf <([0-9A-F]*)> Tj|ET""").findAll(content).joinToString("") { m ->
                if (m.value == "ET") "\n" else m.groupValues[2].chunked(2).joinToString("") { fonts.getValue(m.groupValues[1]).getValue(it) }
            }
        }
    }

    @Test
    fun whatAPageSaysCanBeReadBack() {
        val read = Read(pdf(listOf(Block.Heading(1, "2026年12月24日"), Block.Paragraph("灰岩，中厚层状。\n产状 120°∠35° 𠮷", name = "描述："), Block.Table(listOf(1.0, 3.0), listOf("项", "值"), listOf(listOf("As", "<0.05"))))))
        assertEquals(1, read.pages.size)
        val says = read.says(0)
        for (s in listOf("2026年12月24日", "描述：", "灰岩，中厚层状。", "产状 120°∠35° 𠮷", "<0.05")) assertTrue(s in says, "$s in $says")
        // The day is listed to jump to, and the file has its title.
        assertTrue("/Outlines" in read.text && PdfFile.text("2026年12月24日") in read.text && PdfFile.text("记录簿") in read.text)
    }

    @Test
    fun moreThanTwoHundredFiftySixCharactersTakeMoreFonts() {
        val all = (0x4e00 until 0x4e00 + 700).map { it.toChar() }.joinToString("")
        val read = Read(pdf(listOf(Block.Paragraph(all))))
        assertEquals(all, read.pages.indices.joinToString("") { read.says(it) }.replace(Regex("[\n\\d]"), ""))
        assertEquals(3, Regex("/Subtype/Type3").findAll(read.text).count())
    }

    @Test
    fun aLongReportGoesOverManyPagesAndLosesNothing() {
        val long = "很长的描述".repeat(900)
        val rows = List(150) { listOf("D%03d".format(it), "第 $it 行，" + "岩性描述".repeat(it % 7)) }
        val read = Read(pdf(listOf(Block.Paragraph(long), Block.Table(listOf(1.0, 4.0), listOf("点号", "描述"), rows), Block.Table(listOf(1.0, 1.0), emptyList(), listOf(listOf("一格", long))))))
        val says = read.pages.indices.map { read.says(it) }
        assertTrue(says.size > 5)
        // The words come back whole; the page number at each foot aside.
        val body = says.withIndex().joinToString("") { (i, s) -> s.trimEnd().removeSuffix("${i + 1}") }.replace("\n", "")
        assertTrue(body.startsWith(long))
        assertTrue(body.endsWith(long))
        for (r in rows) assertTrue(r[0] in body)
        // A table's head stands on each page it goes on to.
        assertTrue(Regex("点号").findAll(body).count() >= 3)
        // Nothing is written past the page's margins.
        for (p in read.pages) {
            val content = read.objects.getValue(Regex("""/Contents (\d+)""").find(read.objects.getValue(p).first)!!.groupValues[1].toInt()).second!!
            for (m in Regex("""([\d.-]+) ([\d.-]+) Tm""").findAll(content)) assertTrue(m.groupValues[2].toDouble() in 25.0..(297 - 20) * 72 / 25.4, m.value)
        }
    }

    @Test
    fun photosAreReadOneAtATimeAsTheyAreWritten() {
        val photo = jpeg(400, 300)
        assertEquals(Triple(400, 300, 3), Jpeg.sizeOf(photo))
        assertEquals(Triple(30, 60, 1), Jpeg.sizeOf(jpeg(30, 60, grey = true)))
        assertNull(Jpeg.sizeOf("no picture".toByteArray()))
        assertNull(Jpeg.sizeOf(photo.copyOf(100)))
        var written = 0L
        val reads = ArrayList<Long>()
        val out = object : java.io.OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        val pictures = List(40) { i -> Picture(400, 300) { reads += written; photo } to "照片 $i，朝向 120°" }
        PdfReport.write(sequenceOf(Block.Pictures(2, pictures)), out, glyphs, "")
        assertEquals(40, reads.size)
        // Those on later pages are read only once the earlier are written.
        assertTrue(reads.last() - reads.first() > 30L * photo.size, "$reads")
        reads.clear()
        written = 0
        Docx.write(sequenceOf(Block.Pictures(2, pictures)), out, "")
        assertEquals(40, reads.size)
        assertTrue(reads.zipWithNext().all { (a, b) -> b - a >= photo.size })
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(bytes)).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() } }

    private fun parse(bytes: ByteArray): Document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(bytes))

    @Test
    fun aWordFileHoldsAllOfItAndEveryPictureItNames() {
        val drawing = Block.Drawing(Figure(80.0, 60.0) { }, Picture(8, 6, png = true) { byteArrayOf(1, 2, 3) })
        val blocks = listOf(
            Block.Heading(1, "a < b & \"c\""), Block.Paragraph("一行\n二行\u0001", name = "描述："), Block.Table(listOf(1.0, 2.0), listOf("甲", "乙"), listOf(listOf("1", ">2"), listOf("3"))),
            Block.Pictures(3, List(4) { Picture(400, 300) { jpeg(400, 300) } to "照片$it" }), drawing, Block.NewPage,
        )
        val files = unzip(ByteArrayOutputStream().also { Docx.write(blocks.asSequence(), it, "记录簿") }.toByteArray())
        val document = parse(files.getValue("word/document.xml"))
        for ((name, bytes) in files) if (name.endsWith(".xml") || name.endsWith(".rels")) parse(bytes)
        val says = document.getElementsByTagName("w:t").let { t -> List(t.length) { t.item(it).textContent } }
        for (s in listOf("a < b & \"c\"", "描述：", "一行", "二行", ">2", "照片3")) assertTrue(s in says, "$s in $says")
        val links = parse(files.getValue("word/_rels/document.xml.rels")).getElementsByTagName("Relationship").let { r -> List(r.length) { r.item(it).attributes }.associate { it.getNamedItem("Id").nodeValue to it.getNamedItem("Target").nodeValue } }
        val shown = document.getElementsByTagName("a:blip").let { t -> List(t.length) { t.item(it).attributes.getNamedItem("r:embed").nodeValue } }
        assertEquals(5, shown.size)
        for (id in shown) assertNotNull(files["word/" + links.getValue(id)], id)
        // Every row of a table has its cells, those with nothing too, each with a paragraph as Word insists.
        val cells = document.getElementsByTagName("w:tc")
        for (i in 0 until cells.length) assertEquals("w:p", cells.item(i).lastChild.nodeName)
        val type = String(files.getValue("[Content_Types].xml"))
        for (n in files.keys.filter { it.startsWith("word/media") }.map { it.substringAfterLast('.') }) assertTrue("Extension=\"$n\"" in type)
    }

    @Test
    fun aDrawingWiderThanThePageGetsOneOnItsSide() {
        fun drawing(w: Double, h: Double) = Block.Drawing(Figure(w, h) { inks -> line(listOf(Xy(0.0, 0.0), Xy(w, h)), 1.0, inks.ink) }, Picture(8, 6, png = true) { byteArrayOf(1) })
        val blocks = listOf(Block.Heading(1, "剖面"), drawing(250.0, 80.0), Block.Paragraph("表"), Block.NewPage, drawing(180.0, 252.0), drawing(420.0, 260.0))
        val read = Read(pdf(blocks))
        val pages = read.pages.map { n -> read.objects.getValue(n).let { o -> o.first to read.objects.getValue(Regex("""Contents (\d+) 0 R""").find(o.first)!!.groupValues[1].toInt()).second.orEmpty() } }
        val points = 72 / 25.4
        assertEquals(listOf(297.0 to 210.0, 210.0 to 297.0, 210.0 to 297.0, 460.0 to 310.0), pages.map { p -> Regex("""MediaBox\[0 0 ([0-9.]+) ([0-9.]+)]""").find(p.first)!!.destructured.let { (w, h) -> Math.round(w.toDouble() / points).toDouble() to Math.round(h.toDouble() / points).toDouble() } })
        // Where each drawing's own corner is put: on the page, not off its left side.
        val at = pages.mapNotNull { p -> Regex("""q 1 0 0 1 (-?[0-9.]+) """).find(p.second)?.groupValues?.get(1)?.toDouble()?.div(points) }
        for ((a, b) in at.zip(listOf(23.5, 15.0, 20.0))) assertEquals(b, a, 0.1)
        // In Word the heading goes with it, and no page is left empty between or after.
        val document = parse(unzip(ByteArrayOutputStream().also { Docx.write(blocks.asSequence(), it, "") }.toByteArray()).getValue("word/document.xml"))
        val sizes = document.getElementsByTagName("w:pgSz").let { t -> List(t.length) { Math.round(t.item(it).attributes.getNamedItem("w:w").nodeValue.toInt() / 56.693).toInt() } }
        assertEquals(listOf(297, 210, 460), sizes)
        assertEquals("w:sectPr", document.getElementsByTagName("w:body").item(0).lastChild.nodeName)
    }

    @Test
    fun aReportWithNothingIsStillAFile() {
        assertEquals(1, Read(pdf(emptyList(), "")).pages.size)
        assertTrue("word/document.xml" in unzip(ByteArrayOutputStream().also { Docx.write(emptySequence(), it, "") }.toByteArray()))
    }
}
