package org.geocrew.storage

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/**
 * The text encoding of Shapefiles that do not say theirs (review finding 43):
 * many Chinese ones are in GBK with no `.cpg` file and no code page in the
 * `.dbf` header, and GDAL then reads their Chinese wrong. A `.dbf` that says
 * nothing and whose text is not UTF-8 is taken to be GBK, each on its own.
 */
internal object ShapefileText {
    /** The encoding to read [file] (a `.shp`, or a zip of Shapefiles) in, as GDAL names it, when it does not say: CP936 (GBK), else null. */
    fun undeclared(file: File): String? = if (gbkLayers(file, null).isNotEmpty()) "CP936" else null

    /**
     * Of the layers [layers] of [file] (as GDAL names them; null for all), those to read as GBK. A `.shp` is one layer.
     * In a zip each Shapefile is looked at on its own, by its layer's name (its file's, without the folder and the
     * extension): one in UTF-8, or one that says its encoding, is read as it is. File names in a zip may be in GBK too,
     * written so by older Chinese software, and GDAL then names its layers otherwise: there one Shapefile in GBK counts
     * for all of them, as most likely they all are.
     */
    fun gbkLayers(file: File, layers: Collection<String>?): Set<String> {
        val all = layers?.toSet() ?: setOf(file.nameWithoutExtension)
        return when (file.extension.lowercase()) {
            "shp", "dbf" -> {
                val base = file.nameWithoutExtension
                val siblings = file.parentFile?.listFiles().orEmpty().filter { it.nameWithoutExtension == base }
                val dbf = siblings.firstOrNull { it.extension.equals("dbf", ignoreCase = true) }
                val gbk = dbf != null && siblings.none { it.extension.equals("cpg", ignoreCase = true) } && dbf.inputStream().use(::notUtf8)
                if (gbk) all else emptySet()
            }
            // Read as UTF-8, GBK names fail or come out as U+FFFD.
            "zip" -> listOf(Charsets.UTF_8, Charset.forName("GBK")).firstNotNullOfOrNull { names ->
                runCatching {
                    ZipFile(file, names).use { zip ->
                        val entries = zip.entries().toList().filter { !it.isDirectory }
                        if (entries.any { '�' in it.name }) return@runCatching null
                        val declared = entries.filter { it.name.endsWith(".cpg", ignoreCase = true) }.map { it.name.dropLast(4).lowercase() }.toSet()
                        val gbk = entries.filter { it.name.endsWith(".dbf", ignoreCase = true) && it.name.dropLast(4).lowercase() !in declared }
                            .filter { entry -> zip.getInputStream(entry).use(::notUtf8) }
                            .map { it.name.substringAfterLast('/').dropLast(4) }
                        when {
                            gbk.isEmpty() -> emptySet()
                            names != Charsets.UTF_8 || layers == null -> all
                            else -> all.filter { it in gbk }.toSet()
                        }
                    }
                }.getOrNull()
            }.orEmpty()
            else -> emptySet()
        }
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
        val cells = textCells(upTo(input, (headerLength - 32).coerceAtLeast(0)))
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
                if ((0 until end).none { cell[it] < 0 }) continue
                if (!utf8(cell.copyOf(lastWhole(cell.copyOf(end))))) return true
            }
            at += recordLength
        }
        return false
    }

    // The text (character) fields of a .dbf from its field descriptors: where each starts in a record (after the deletion
    // mark) and how wide it is. A character field's width may run past 255, its high byte where numbers keep decimals.
    private fun textCells(descriptors: ByteArray): List<Pair<Int, Int>> {
        val cells = ArrayList<Pair<Int, Int>>()
        var offset = 1
        var i = 0
        while (i + 32 <= descriptors.size && descriptors[i] != END) {
            val type = (descriptors[i + 11].toInt() and 0xff).toChar()
            val low = descriptors[i + 16].toInt() and 0xff
            val high = descriptors[i + 17].toInt() and 0xff
            val width = if (type == 'N' || type == 'F') low else low + (high shl 8)
            if (type == 'C' && width > 0) cells += offset to width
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
    private fun upTo(input: InputStream, n: Int): ByteArray {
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

    private const val MOST = 1 shl 20
    private const val SPACE: Byte = 0x20
    private const val NUL: Byte = 0
    private const val END: Byte = 0x0D
}
