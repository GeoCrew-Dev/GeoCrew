package org.geocrew.storage

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * The text encoding of Shapefiles that do not say theirs (review finding 43):
 * many Chinese ones are in GBK with no `.cpg` file and no code page in the
 * `.dbf` header, and GDAL then reads their Chinese wrong. A `.dbf` that says
 * nothing and whose text is not UTF-8 is taken to be GBK, each on its own.
 */
internal object ShapefileText {
    /** The encoding to read Shapefile [file] in, as GDAL names it, when it does not say: CP936 (GBK), else null; null too for another file. In a zip: [ZippedShapefiles.inGbk]. */
    fun undeclared(file: File): String? {
        if (file.extension.lowercase() !in setOf("shp", "dbf")) return null
        val siblings = file.parentFile?.listFiles().orEmpty().filter { it.nameWithoutExtension == file.nameWithoutExtension }
        val dbf = siblings.firstOrNull { it.extension.equals("dbf", ignoreCase = true) } ?: return null
        return if (siblings.none { it.extension.equals("cpg", ignoreCase = true) } && dbf.inputStream().use(::notUtf8)) "CP936" else null
    }

    /**
     * Whether a `.dbf` read from [input] gives no code page in its header
     * (byte 29, the language driver id) and has text that is not UTF-8; the
     * first [MOST] bytes of rows are looked at. Each text cell is looked at on
     * its own, its trailing spaces left out, and a character cut at its end
     * does not count: programs cut text to the field's width byte by byte.
     */
    fun notUtf8(input: InputStream): Boolean {
        val header = upTo(input, 32)
        if (header.size < 32 || header[29].toInt() != 0) return false
        val headerLength = (header[8].toInt() and 0xff) or ((header[9].toInt() and 0xff) shl 8)
        val recordLength = (header[10].toInt() and 0xff) or ((header[11].toInt() and 0xff) shl 8)
        return notUtf8(input, recordLength, cells(upTo(input, (headerLength - 32).coerceAtLeast(0))).mapNotNull { (type, offset, width) -> if (type == 'C') offset to width else null })
    }

    // Whether the rows [input] is at, of [recordLength] bytes each, have text that is not UTF-8 in [cells] (where each starts and how wide it is).
    private fun notUtf8(input: InputStream, recordLength: Int, cells: List<Pair<Int, Int>>): Boolean {
        val rows = upTo(input, MOST)
        // Only bytes above 127 tell: plain ASCII reads the same either way.
        if (rows.none { it < 0 }) return false
        if (cells.isEmpty() || recordLength <= 1) return !utf8(rows.copyOf(if (rows.size == MOST) lastWhole(rows) else rows.size))
        var at = 0
        while (at + recordLength <= rows.size) {
            for ((offset, width) in cells) {
                // Fields said to run past the record (a damaged header) are not looked at.
                if (offset >= recordLength) continue
                val cell = rows.copyOfRange(at + offset, minOf(at + offset + width, at + recordLength))
                var end = cell.size
                while (end > 0 && (cell[end - 1] == SPACE || cell[end - 1] == NUL)) end--
                if (broken(cell.copyOf(end))) return true
            }
            at += recordLength
        }
        return false
    }

    /**
     * Whether the `.DAT` of a MapInfo table read from [input] has text that is
     * not UTF-8, as [notUtf8] looks at a `.dbf`, which it is laid out like. It
     * writes its binary numbers as character fields too, so [text] says which
     * of its fields are text, in their order.
     */
    fun datNotUtf8(input: InputStream, text: List<Boolean>): Boolean {
        val header = upTo(input, 32)
        if (header.size < 32) return false
        val headerLength = (header[8].toInt() and 0xff) or ((header[9].toInt() and 0xff) shl 8)
        val recordLength = (header[10].toInt() and 0xff) or ((header[11].toInt() and 0xff) shl 8)
        val cells = cells(upTo(input, (headerLength - 32).coerceAtLeast(0))).filterIndexed { i, _ -> text.getOrNull(i) == true }.map { (_, offset, width) -> offset to width }
        return cells.isNotEmpty() && notUtf8(input, recordLength, cells)
    }

    /** Whether [cell], text alone, is not UTF-8; a character cut at its end does not count. */
    fun broken(cell: ByteArray): Boolean = cell.any { it < 0 } && !utf8(cell.copyOf(lastWhole(cell)))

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

    private fun utf8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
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

    // How many bytes of [bytes] end on a whole UTF-8 character: a lead byte near the end whose character runs past it is left out.
    private fun lastWhole(bytes: ByteArray): Int {
        for (back in 1..minOf(3, bytes.size)) {
            val b = bytes[bytes.size - back].toInt() and 0xff
            if (b and 0xc0 == 0x80) continue // a continuation byte
            val length = when {
                b and 0x80 == 0 -> 1
                b and 0xe0 == 0xc0 -> 2
                b and 0xf0 == 0xe0 -> 3
                else -> 4
            }
            return if (length > back) bytes.size - back else bytes.size
        }
        return bytes.size
    }

    const val MOST = 1 shl 20
    private const val SPACE: Byte = 0x20
    private const val NUL: Byte = 0
    private const val END: Byte = 0x0D
}
