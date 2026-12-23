package org.geocrew.storage

import java.io.File
import java.io.InputStream
import org.geocrew.core.files.Gbk

/**
 * The text encoding of Shapefiles that do not say theirs (review finding 43):
 * many Chinese ones are in GBK with no `.cpg` file and no code page in the
 * `.dbf` header, and GDAL then reads their Chinese wrong. A `.dbf` that says
 * nothing and whose text does not look like UTF-8 ([Gbk.likely]) is taken to
 * be GBK, each on its own.
 */
internal object ShapefileText {
    /** The encoding to read Shapefile [file] in, as GDAL names it, when it does not say: CP936 (GBK), else null; null too for another file. In a zip: [ZippedShapefiles.inGbk]. */
    fun undeclared(file: File): String? {
        if (file.extension.lowercase() !in setOf("shp", "dbf")) return null
        val siblings = file.parentFile?.listFiles().orEmpty().filter { it.nameWithoutExtension == file.nameWithoutExtension }
        val dbf = siblings.firstOrNull { it.extension.equals("dbf", ignoreCase = true) } ?: return null
        return if (siblings.none { it.extension.equals("cpg", ignoreCase = true) } && dbf.inputStream().use(::inGbk)) "CP936" else null
    }

    /**
     * Whether a `.dbf` read from [input] gives no code page in its header
     * (byte 29, the language driver id) and has names of fields or text in
     * GBK; the first [MOST] bytes of rows are looked at. Each text cell is
     * looked at on its own, its trailing spaces left out: programs cut text
     * to the field's width byte by byte.
     */
    fun inGbk(input: InputStream): Boolean {
        val header = upTo(input, 32)
        if (header.size < 32 || header[29].toInt() != 0) return false
        val fields = upTo(input, (headerLength(header) - 32).coerceAtLeast(0))
        return Gbk.likely(names(fields) + rows(input, recordLength(header), cells(fields).filter { (type) -> type == 'C' }))
    }

    /**
     * The text in the `.DAT` of a MapInfo table read from [input], a `.dbf` in
     * how it is laid out. It writes its binary numbers as character fields
     * too, so [text] says which of its fields are text, in their order.
     */
    fun ofDat(input: InputStream, text: List<Boolean>): Sequence<ByteArray> {
        val header = upTo(input, 32)
        if (header.size < 32) return emptySequence()
        val cells = cells(upTo(input, (headerLength(header) - 32).coerceAtLeast(0))).filterIndexed { i, _ -> text.getOrNull(i) == true }
        return rows(input, recordLength(header), cells)
    }

    private fun headerLength(header: ByteArray) = (header[8].toInt() and 0xff) or ((header[9].toInt() and 0xff) shl 8)

    private fun recordLength(header: ByteArray) = (header[10].toInt() and 0xff) or ((header[11].toInt() and 0xff) shl 8)

    // The text in [cells] of the rows [input] is at, of [recordLength] bytes each.
    private fun rows(input: InputStream, recordLength: Int, cells: List<Triple<Char, Int, Int>>): Sequence<ByteArray> = sequence {
        if (cells.isEmpty() || recordLength <= 1) return@sequence
        val rows = upTo(input, MOST)
        // Only bytes above 127 tell: plain ASCII reads the same either way.
        if (rows.none { it < 0 }) return@sequence
        var at = 0
        while (at + recordLength <= rows.size) {
            for ((_, offset, width) in cells) {
                // Fields said to run past the record (a damaged header) are not looked at.
                if (offset >= recordLength) continue
                val cell = rows.copyOfRange(at + offset, minOf(at + offset + width, at + recordLength))
                var end = cell.size
                while (end > 0 && (cell[end - 1] == SPACE || cell[end - 1] == NUL)) end--
                yield(cell.copyOf(end))
            }
            at += recordLength
        }
    }

    // What the fields of a .dbf are called, from their descriptors: up to eleven bytes each, to the first NUL.
    private fun names(descriptors: ByteArray): Sequence<ByteArray> = sequence {
        var i = 0
        while (i + 32 <= descriptors.size && descriptors[i] != END) {
            var end = i
            while (end < i + 11 && descriptors[end] != NUL) end++
            yield(descriptors.copyOfRange(i, end))
            i += 32
        }
    }

    // The fields of a .dbf from its field descriptors: the type of each, where it starts in a record (after the deletion
    // mark) and how wide it is. A character field's width may run past 255, its high byte where numbers keep decimals.
    private fun cells(descriptors: ByteArray): List<Triple<Char, Int, Int>> {
        val cells = ArrayList<Triple<Char, Int, Int>>()
        var offset = 1
        var i = 0
        while (i + 32 <= descriptors.size && descriptors[i] != END) {
            val type = (descriptors[i + 11].toInt() and 0xff).toChar()
            val low = descriptors[i + 16].toInt() and 0xff
            val high = descriptors[i + 17].toInt() and 0xff
            val width = if (type == 'N' || type == 'F') low else low + (high shl 8)
            cells += Triple(type, offset, width)
            offset += width
            i += 32
        }
        return cells
    }

    // Up to [n] bytes of [input], fewer at its end (InputStream.readNBytes needs Android 13).
    fun upTo(input: InputStream, n: Int): ByteArray {
        val bytes = ByteArray(n)
        var read = 0
        while (read < n) {
            val got = input.read(bytes, read, n - read)
            if (got < 0) break
            read += got
        }
        return if (read == n) bytes else bytes.copyOf(read)
    }

    const val MOST = 1 shl 20
    private const val SPACE: Byte = 0x20
    private const val NUL: Byte = 0
    private const val END: Byte = 0x0D
}
