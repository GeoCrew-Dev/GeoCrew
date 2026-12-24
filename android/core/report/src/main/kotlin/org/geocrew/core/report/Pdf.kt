package org.geocrew.core.report

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import org.geocrew.core.geology.FigurePaper
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** One character as a font draws it: how far on the next one stands ([advance]) and its outline ([contours]), in sizes of the text, y downwards from the foot of the line; filled by the nonzero rule. */
class Glyph(val advance: Double, val contours: List<List<Xy>>)

/** Where the characters' shapes come from: the phone's own fonts. [character] is one code point. */
fun interface Glyphs {
    fun of(character: String, bold: Boolean): Glyph
}

/**
 * A picture to put in a report: JPEG or PNG [bytes], read only when it is written, so that a report of many photos never holds them all.
 * [alpha] says for a JPEG how much of each dot is seen, a byte each, along the rows; null for all of it.
 */
class Picture(val width: Int, val height: Int, val png: Boolean = false, val alpha: (() -> ByteArray)? = null, val bytes: () -> ByteArray)

/**
 * A PDF written straight to [out], a page at a time, with nothing of a page
 * kept once it is done: a system's PDF writer keeps every page with its
 * pictures until the end. Photos go in as the JPEG they are. Text is drawn
 * in the shapes [glyphs] gives, each kept once in the file as a character of
 * a font, with what it says beside it, so it can be searched and copied.
 */
class PdfFile(out: OutputStream, private val glyphs: Glyphs, private val title: String = "") {
    private val out = Counted(out)
    private val offsets = ArrayList<Long>()
    private val pages = ArrayList<Int>()
    private val fonts = ArrayList<Font>()
    private val places = HashMap<Pair<String, Boolean>, Placed>()
    private val fades = LinkedHashMap<Int, Int>()
    private val marks = ArrayList<Triple<String, Int, Double>>()
    private val root = reserve()
    private val tree = reserve()

    /** A character's place: which font, which code of it, and its shape. */
    internal class Placed(val font: Int, val code: Int, val glyph: Glyph)

    // A font of up to 256 characters: PDF's Type 3, whose characters are drawings of their own.
    private class Font(val number: Int) {
        val drawings = ArrayList<Int>()
        val advances = ArrayList<Double>()
        val says = ArrayList<String>()
    }

    init {
        // Four bytes over 127 say that the file is not text.
        this.out.write("%PDF-1.4\n%".toByteArray(Charsets.ISO_8859_1))
        this.out.write(byteArrayOf(-30, -29, -49, -45, 10))
    }

    private fun reserve(): Int {
        offsets += -1L
        return offsets.size
    }

    private fun write(number: Int, body: String, stream: ByteArray? = null) {
        offsets[number - 1] = out.count
        out.write("$number 0 obj\n$body\n".toByteArray(Charsets.ISO_8859_1))
        if (stream != null) {
            out.write("stream\n".toByteArray())
            out.write(stream)
            out.write("\nendstream\n".toByteArray())
        }
        out.write("endobj\n".toByteArray())
    }

    private fun writePacked(number: Int, body: String, text: String) {
        val packed = Packed()
        packed.add(text.toByteArray(Charsets.ISO_8859_1))
        write(number, "<<$body/Filter/FlateDecode", packed)
    }

    private fun write(number: Int, body: String, packed: Packed) = packed.done().let { write(number, "$body/Length ${it.size}>>", it) }

    internal fun place(character: String, bold: Boolean): Placed = places.getOrPut(character to bold) {
        val glyph = glyphs.of(character, bold)
        var font = fonts.lastOrNull()
        if (font == null || font.drawings.size == 256) font = Font(reserve()).also { fonts += it }
        val drawing = reserve()
        val all = glyph.contours.flatten()
        fun k(v: Double) = Math.round(v * 1000).toInt()
        val box = if (all.isEmpty()) "0 0 0 0" else "${k(all.minOf { it.x })} ${k(-all.maxOf { it.y })} ${k(all.maxOf { it.x })} ${k(-all.minOf { it.y })}"
        writePacked(
            drawing, "",
            buildString {
                append(k(glyph.advance)).append(" 0 ").append(box).append(" d1\n")
                for (c in glyph.contours) if (c.size > 2) {
                    c.forEachIndexed { i, p -> append(k(p.x)).append(' ').append(k(-p.y)).append(if (i == 0) " m " else " l ") }
                    append("h\n")
                }
                if (all.isNotEmpty()) append("f\n")
            },
        )
        font.drawings += drawing
        font.advances += k(glyph.advance).toDouble()
        font.says += character
        Placed(fonts.size - 1, font.drawings.size - 1, glyph)
    }

    /** How wide [text] is at a size of 1. */
    fun width(text: String, bold: Boolean): Double {
        var sum = 0.0
        text.codePoints().forEach { sum += place(String(Character.toChars(it)), bold).glyph.advance }
        return sum
    }

    // The number of the drawing setting that lets [alpha] of 255 through.
    internal fun fade(alpha: Int): Int = fades.getOrPut(alpha) {
        val number = reserve()
        val part = number(alpha / 255.0)
        write(number, "<</Type/ExtGState/ca $part/CA $part>>")
        number
    }

    internal fun picture(p: Picture): Int {
        require(!p.png) { "a PDF takes photos as JPEG; a PNG is drawn" }
        val bytes = p.bytes()
        val (width, height, parts) = Jpeg.sizeOf(bytes) ?: throw IllegalArgumentException("not a JPEG")
        val mask = p.alpha?.let { alpha ->
            val seen = alpha()
            require(seen.size == width * height) { "${seen.size} bytes for $width by $height dots" }
            reserve().also { m -> write(m, "<</Type/XObject/Subtype/Image/Width $width/Height $height/ColorSpace/DeviceGray/BitsPerComponent 8/Filter/FlateDecode", Packed().apply { add(seen) }) }
        }
        val number = reserve()
        val space = when (parts) { 1 -> "/DeviceGray"; 4 -> "/DeviceCMYK"; else -> "/DeviceRGB" }
        write(number, "<</Type/XObject/Subtype/Image/Width $width/Height $height/ColorSpace$space/BitsPerComponent 8${mask?.let { "/SMask $it 0 R" }.orEmpty()}/Filter/DCTDecode/Length ${bytes.size}>>", bytes)
        return number
    }

    /** Adds a page [width] by [height] mm drawn by [draw]; it is written, and done with, when that returns. */
    fun page(width: Double, height: Double, draw: (PdfPaper) -> Unit) {
        val paper = PdfPaper(this, height)
        draw(paper)
        val content = reserve()
        write(content, "<</Filter/FlateDecode", paper.content())
        val page = reserve()
        val used = buildString {
            append("<<")
            if (paper.fonts.isNotEmpty()) append("/Font<<").append(paper.fonts.joinToString("") { "/F$it ${fonts[it].number} 0 R" }).append(">>")
            if (paper.pictures.isNotEmpty()) append("/XObject<<").append(paper.pictures.joinToString("") { "/I$it $it 0 R" }).append(">>")
            if (paper.fades.isNotEmpty()) append("/ExtGState<<").append(paper.fades.joinToString("") { "/G$it $it 0 R" }).append(">>")
            append(">>")
        }
        write(page, "<</Type/Page/Parent $tree 0 R/MediaBox[0 0 ${number(width * POINTS)} ${number(height * POINTS)}]/Resources$used/Contents $content 0 R>>")
        for ((name, y) in paper.marks) marks += Triple(name, page, (height - y) * POINTS)
        pages += page
    }

    /** Writes what ends the file: the fonts, the pages' list, the marks to jump to. */
    fun finish() {
        check(pages.isNotEmpty()) { "a PDF has a page" }
        for (f in fonts) {
            val last = f.drawings.size - 1
            val says = reserve()
            writePacked(says, "", unicodeOf(f.says))
            // The box is left empty: readers then go by each character's own.
            write(
                f.number,
                "<</Type/Font/Subtype/Type3/FontBBox[0 0 0 0]/FontMatrix[0.001 0 0 0.001 0 0]/FirstChar 0/LastChar $last/Widths[${f.advances.joinToString(" ") { number(it) }}]" +
                    "/Encoding<</Type/Encoding/Differences[0 ${(0..last).joinToString("") { "/g$it" }}]>>/CharProcs<<${f.drawings.withIndex().joinToString("") { (i, d) -> "/g$i $d 0 R" }}>>/Resources<<>>/ToUnicode $says 0 R>>",
            )
        }
        val outlines = if (marks.isEmpty()) null else reserve()
        if (outlines != null) {
            val items = marks.map { reserve() }
            marks.forEachIndexed { i, (name, page, y) ->
                val beside = (if (i > 0) "/Prev ${items[i - 1]} 0 R" else "") + (if (i < items.size - 1) "/Next ${items[i + 1]} 0 R" else "")
                write(items[i], "<</Title ${text(name)}/Parent $outlines 0 R$beside/Dest[$page 0 R/XYZ null ${number(y)} null]>>")
            }
            write(outlines, "<</Type/Outlines/First ${items.first()} 0 R/Last ${items.last()} 0 R/Count ${items.size}>>")
        }
        write(tree, "<</Type/Pages/Count ${pages.size}/Kids[${pages.joinToString(" ") { "$it 0 R" }}]>>")
        write(root, "<</Type/Catalog/Pages $tree 0 R${outlines?.let { "/Outlines $it 0 R" }.orEmpty()}>>")
        val about = reserve()
        write(about, "<</Title ${text(title)}/Producer(GeoCrew)>>")
        val table = out.count
        out.write("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n".toByteArray())
        for (o in offsets) out.write(String.format(Locale.ROOT, "%010d 00000 n \n", o).toByteArray())
        out.write("trailer\n<</Size ${offsets.size + 1}/Root $root 0 R/Info $about 0 R>>\nstartxref\n$table\n%%EOF\n".toByteArray())
        out.flush()
    }

    // What each code says, for searching and copying.
    private fun unicodeOf(says: List<String>): String = buildString {
        append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CMapName /G def\n/CMapType 2 def\n1 begincodespacerange\n<00> <FF>\nendcodespacerange\n")
        for (part in says.withIndex().chunked(100)) {
            append(part.size).append(" beginbfchar\n")
            for ((code, s) in part) append('<').append(hex(code, 2)).append("> <").append(s.map { hex(it.code, 4) }.joinToString("")).append(">\n")
            append("endbfchar\n")
        }
        append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
    }

    private class Counted(private val out: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }

        override fun flush() = out.flush()
    }

    internal companion object {
        /** Points, PDF's measure, to a millimetre. */
        const val POINTS = 72 / 25.4

        fun number(v: Double): String = Math.round(v * 1000).let { t ->
            val part = Math.abs(t) % 1000
            (if (t < 0) "-" else "") + Math.abs(t) / 1000 + if (part == 0L) "" else "." + part.toString().padStart(3, '0').trimEnd('0')
        }

        fun hex(v: Int, digits: Int): String = v.toString(16).uppercase().padStart(digits, '0')

        /** [s] as a PDF writes any text outside a page: UTF-16, marked as that. */
        fun text(s: String): String = "<FEFF" + s.map { hex(it.code, 4) }.joinToString("") + ">"
    }
}

/** Bytes packed as they come (deflate), so that only the packed ones are held. */
internal class Packed {
    private val bytes = ByteArrayOutputStream()
    private val how = Deflater(Deflater.DEFAULT_COMPRESSION)
    private val out = DeflaterOutputStream(bytes, how, 1 shl 14)

    fun add(part: ByteArray) = out.write(part)

    fun done(): ByteArray {
        out.close()
        how.end()
        return bytes.toByteArray()
    }
}

/** A page of a [PdfFile] being drawn: [FigurePaper] as PDF, with pictures and marks to jump to. */
class PdfPaper internal constructor(private val file: PdfFile, private val high: Double) : FigurePaper {
    private val out = StringBuilder()

    // The page so far but for its end, which is in [out]: a map of a hundred thousand features is hundreds of megabytes of drawing.
    private val packed = Packed()
    internal val fonts = LinkedHashSet<Int>()
    internal val pictures = LinkedHashSet<Int>()
    internal val fades = LinkedHashSet<Int>()
    internal val marks = ArrayList<Pair<String, Double>>()

    internal fun content(): Packed {
        spill(0)
        return packed
    }

    private fun spill(over: Int = 1 shl 16) {
        if (out.length <= over) return
        packed.add(out.toString().toByteArray(Charsets.ISO_8859_1))
        out.setLength(0)
    }

    private fun n(v: Double) = PdfFile.number(v)

    private fun x(mm: Double) = n(mm * PdfFile.POINTS)

    private fun y(mm: Double) = n((high - mm) * PdfFile.POINTS)

    private fun colour(c: Int, stroke: Boolean) {
        fun part(shift: Int) = n((c shr shift and 255) / 255.0)
        out.append(part(16)).append(' ').append(part(8)).append(' ').append(part(0)).append(if (stroke) " RG\n" else " rg\n")
    }

    // Runs [draw] seen through as far as [alpha] of 255 says.
    private fun through(alpha: Int, draw: () -> Unit) {
        if (alpha == 0) return
        out.append("q\n")
        if (alpha < 255) {
            val g = file.fade(alpha)
            fades += g
            out.append("/G").append(g).append(" gs\n")
        }
        draw()
        out.append("Q\n")
        spill()
    }

    private fun trace(points: List<Xy>) = points.forEachIndexed { i, p -> out.append(x(p.x)).append(' ').append(y(p.y)).append(if (i == 0) " m\n" else " l\n") }

    override fun area(rings: List<List<Xy>>, color: Int) = through(color ushr 24) {
        colour(color, false)
        for (r in rings) {
            trace(r)
            out.append("h\n")
        }
        out.append("f*\n")
    }

    override fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double>) = through(color ushr 24) {
        if (points.isNotEmpty()) {
            colour(color, true)
            out.append(n(width * PdfFile.POINTS)).append(if (dashes.isEmpty()) " w 1 J 1 j\n" else dashes.joinToString(" ", " w 0 J 1 j [", "] 0 d\n") { n(it * PdfFile.POINTS) })
            trace(points)
            out.append(if (dashes.isEmpty()) "S\n" else "S\n[] 0 d\n")
        }
    }

    override fun circle(centre: Xy, radius: Double, fill: Int?, rim: Int?, width: Double) {
        // Four curves; a quarter's handles are this far along.
        val k = 0.5522847498 * radius
        val (cx, cy) = centre.x to centre.y
        fun path() {
            out.append(x(cx + radius)).append(' ').append(y(cy)).append(" m\n")
            fun curve(ax: Double, ay: Double, bx: Double, by: Double, ex: Double, ey: Double) {
                for ((px, py) in listOf(ax to ay, bx to by, ex to ey)) out.append(x(px)).append(' ').append(y(py)).append(' ')
                out.append("c\n")
            }
            curve(cx + radius, cy + k, cx + k, cy + radius, cx, cy + radius)
            curve(cx - k, cy + radius, cx - radius, cy + k, cx - radius, cy)
            curve(cx - radius, cy - k, cx - k, cy - radius, cx, cy - radius)
            curve(cx + k, cy - radius, cx + radius, cy - k, cx + radius, cy)
            out.append("h\n")
        }
        if (fill != null) through(fill ushr 24) { colour(fill, false); path(); out.append("f\n") }
        if (rim != null) through(rim ushr 24) { colour(rim, true); out.append(n(width * PdfFile.POINTS)).append(" w\n"); path(); out.append("S\n") }
    }

    override fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean, turn: Double, halo: Int?) {
        val points = size * PdfFile.POINTS
        val a = Math.toRadians(turn)
        val matrix = "${n(Math.cos(a))} ${n(-Math.sin(a))} ${n(Math.sin(a))} ${n(Math.cos(a))} ${x(at.x)} ${y(at.y)}"
        val placed = text.codePoints().toArray().map { file.place(String(Character.toChars(it)), bold) }
        // A font of drawings has no outline to widen: the rim is drawn from the shapes themselves.
        if (halo != null) through(halo ushr 24) {
            colour(halo, true)
            out.append(matrix).append(" cm ").append(n(points / 4)).append(" w 1 j\n")
            var on = 0.0
            for (p in placed) {
                for (c in p.glyph.contours) if (c.size > 2) {
                    c.forEachIndexed { i, q -> out.append(n((on + q.x) * points)).append(' ').append(n(-q.y * points)).append(if (i == 0) " m " else " l ") }
                    out.append("h\n")
                }
                on += p.glyph.advance
            }
            out.append("S\n")
        }
        through(color ushr 24) {
            colour(color, false)
            out.append("BT\n").append(matrix).append(" Tm\n")
            var i = 0
            while (i < placed.size) {
                val font = placed[i].font
                fonts += font
                out.append("/F").append(font).append(' ').append(n(points)).append(" Tf <")
                while (i < placed.size && placed[i].font == font) out.append(PdfFile.hex(placed[i++].code, 2))
                out.append("> Tj\n")
            }
            out.append("ET\n")
        }
    }

    override fun width(text: String, size: Double, bold: Boolean): Double = file.width(text, bold) * size

    override fun within(box: Box, draw: () -> Unit) =
        inside(listOf(listOf(Xy(box.minX, box.minY), Xy(box.maxX, box.minY), Xy(box.maxX, box.maxY), Xy(box.minX, box.maxY))), draw)

    override fun inside(rings: List<List<Xy>>, draw: () -> Unit) {
        out.append("q\n")
        for (r in rings) {
            trace(r)
            out.append("h\n")
        }
        out.append("W* n\n")
        draw()
        out.append("Q\n")
    }

    /** Draws photo [picture] in [box], its proportions left to the caller, seen through as far as [opacity] says. */
    fun picture(picture: Picture, box: Box, opacity: Double = 1.0) = through(Math.round(opacity * 255).toInt().coerceIn(0, 255)) {
        val number = file.picture(picture)
        pictures += number
        out.append("q ${n((box.maxX - box.minX) * PdfFile.POINTS)} 0 0 ${n((box.maxY - box.minY) * PdfFile.POINTS)} ${x(box.minX)} ${y(box.maxY)} cm /I$number Do Q\n")
    }

    /** Draws [draw], a figure say, with its top left corner at [at]. */
    fun moved(at: Xy, draw: (FigurePaper) -> Unit) {
        out.append("q 1 0 0 1 ${n(at.x * PdfFile.POINTS)} ${n(-at.y * PdfFile.POINTS)} cm\n")
        draw(this)
        out.append("Q\n")
    }

    /** A place readers list under [name], to jump to: [y] mm down the page. */
    fun mark(name: String, y: Double) {
        marks += name to y
    }
}

/** What a JPEG says of itself. */
object Jpeg {
    /** The width, height and number of colours of the JPEG in [bytes], from its frame header; null for what is no whole one. */
    fun sizeOf(bytes: ByteArray): Triple<Int, Int, Int>? {
        fun at(i: Int) = bytes[i].toInt() and 255
        if (bytes.size < 4 || at(0) != 0xFF || at(1) != 0xD8) return null
        var i = 2
        while (i + 9 < bytes.size) {
            if (at(i) != 0xFF) return null
            val kind = at(i + 1)
            when {
                // Filling, and marks with nothing after them.
                kind == 0xFF -> { i++; continue }
                kind == 0x01 || kind in 0xD0..0xD8 -> { i += 2; continue }
                kind == 0xD9 || kind == 0xDA -> return null
                // Every kind of frame but the tables' marks among them.
                kind in 0xC0..0xCF && kind != 0xC4 && kind != 0xC8 && kind != 0xCC -> return Triple(at(i + 7) * 256 + at(i + 8), at(i + 5) * 256 + at(i + 6), at(i + 9))
            }
            i += 2 + at(i + 2) * 256 + at(i + 3)
        }
        return null
    }
}
