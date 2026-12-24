package org.geocrew.core.report

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.InflaterInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** What a map for paper is written into: PNG by rows and PDF by pages, read back by Java's own picture reader and unpacked by hand. */
class PrintedMapTest {
    private val glyphs = Glyphs { _, _ -> Glyph(0.5, listOf(listOf(Xy(0.0, 0.0), Xy(0.5, 0.0), Xy(0.5, -1.0)))) }

    @Test
    fun aPngComesOutDotForDotHoweverItsRowsCome() {
        val (wide, high) = 301 to 97
        fun dot(x: Int, y: Int) = when {
            y < 20 -> 0x123456
            y < 50 -> (x * 7 % 256 shl 16) or (y * 5 % 256 shl 8) or (x * y % 256)
            else -> (x.toLong() * 2654435761 xor y * 40503L).toInt() and 0xffffff
        }
        val out = ByteArrayOutputStream()
        val png = PngFile(out, wide, high, dotsPerMetre = 11811)
        var at = 0
        for (n in listOf(1, 40, 0, 56)) {
            // Seen half: what there is of it is written whole.
            png.rows(IntArray(n * wide) { i -> dot(i % wide, at + i / wide) or (0x80 shl 24) }, n)
            at += n
        }
        png.finish()
        val read = ImageIO.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(wide to high, read.width to read.height)
        for (y in 0 until high) for (x in 0 until wide) assertEquals(dot(x, y), read.getRGB(x, y) and 0xffffff, "$x, $y")
        assertTrue("pHYs" in String(out.toByteArray(), Charsets.ISO_8859_1))
        assertFailsWith<IllegalStateException> { PngFile(ByteArrayOutputStream(), 2, 2).finish() }
        assertFailsWith<IllegalArgumentException> { PngFile(ByteArrayOutputStream(), 2, 2).rows(IntArray(6), 3) }
    }

    // Each stream of a PDF with what is written before it.
    private fun streams(pdf: ByteArray): List<Pair<String, ByteArray>> {
        val text = String(pdf, Charsets.ISO_8859_1)
        return Regex("""\d+ 0 obj\n(<<[^\n]*/Length (\d+)>>)\nstream\n""").findAll(text).map { m ->
            val body = pdf.copyOfRange(m.range.last + 1, m.range.last + 1 + m.groupValues[2].toInt())
            m.groupValues[1] to if ("FlateDecode" in m.groupValues[1]) InflaterInputStream(ByteArrayInputStream(body)).readBytes() else body
        }.toList()
    }

    @Test
    fun aPictureSeenInPartHasItsMaskAndAFullOneNone() {
        val photo = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        val seen = ByteArray(40 * 30) { (it % 40 * 6).toByte() }
        val out = ByteArrayOutputStream()
        val pdf = PdfFile(out, glyphs, "图")
        pdf.page(297.0, 420.0) { p ->
            p.picture(Picture(40, 30, alpha = { seen }) { photo }, Box(10.0, 10.0, 50.0, 40.0), opacity = 0.5)
            p.picture(Picture(40, 30) { photo }, Box(60.0, 10.0, 100.0, 40.0))
        }
        pdf.finish()
        val text = String(out.toByteArray(), Charsets.ISO_8859_1)
        val all = streams(out.toByteArray())
        val masks = all.filter { "/DeviceGray" in it.first }
        assertEquals(1, masks.size)
        assertTrue(seen.contentEquals(masks.single().second))
        assertEquals(2, all.count { "/DCTDecode" in it.first })
        assertEquals(1, Regex("/SMask (\\d+) 0 R").findAll(text).count())
        assertTrue("/MediaBox[0 0 841.89 1190.551]" in text && "/ca 0.502" in text)
        // One made with too little of it is not written.
        assertFailsWith<IllegalArgumentException> { PdfFile(ByteArrayOutputStream(), glyphs).page(10.0, 10.0) { it.picture(Picture(40, 30, alpha = { ByteArray(3) }) { photo }, Box(0.0, 0.0, 1.0, 1.0)) } }
    }

    /** A page of a hundred thousand lines is all there, in order, though it is packed as it is drawn. */
    @Test
    fun aBigPageIsWhole() {
        val out = ByteArrayOutputStream()
        val pdf = PdfFile(out, glyphs)
        pdf.page(100.0, 100.0) { p -> p.within(Box(0.0, 0.0, 100.0, 100.0)) { repeat(100_000) { i -> p.line(listOf(Xy(i / 1000.0, 1.0), Xy(2.0, 3.0)), 0.1, 0xff000000.toInt()) } } }
        pdf.finish()
        val drawn = String(streams(out.toByteArray()).maxBy { it.second.size }.second, Charsets.ISO_8859_1)
        assertTrue(drawn.length > 5_000_000)
        assertEquals(100_000, Regex("""\nS\nQ\n""").findAll(drawn).count())
        assertTrue(drawn.startsWith("q\n0 283.465 m\n") && drawn.endsWith("S\nQ\nQ\n"))
        assertEquals((0 until 100_000 step 1000).map { PdfFile.number(it / 1000.0 * PdfFile.POINTS) }, Regex("""(\S+) 280\.63 m""").findAll(drawn).map { it.groupValues[1] }.toList().chunked(1000).map { it[0] })
    }
}
