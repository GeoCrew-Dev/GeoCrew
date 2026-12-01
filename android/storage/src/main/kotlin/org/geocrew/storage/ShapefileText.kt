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
 * nothing and whose text is not UTF-8 is taken to be GBK.
 */
internal object ShapefileText {
    /** The encoding to read [file] (a `.shp`, or a zip of Shapefiles) in, as GDAL names it, when it does not say: CP936 (GBK), else null. */
    fun undeclared(file: File): String? {
        val gbk = when (file.extension.lowercase()) {
            "shp", "dbf" -> {
                val base = file.nameWithoutExtension
                val siblings = file.parentFile?.listFiles().orEmpty().filter { it.nameWithoutExtension == base }
                val dbf = siblings.firstOrNull { it.extension.equals("dbf", ignoreCase = true) }
                dbf != null && siblings.none { it.extension.equals("cpg", ignoreCase = true) } && dbf.inputStream().use(::notUtf8)
            }
            // File names in the zip may be in GBK too, written so by older Chinese software: read as UTF-8 they fail or come out as U+FFFD.
            "zip" -> listOf(Charsets.UTF_8, Charset.forName("GBK")).firstNotNullOfOrNull { names ->
                runCatching {
                    ZipFile(file, names).use { zip ->
                        val entries = zip.entries().toList().filter { !it.isDirectory }
                        if (entries.any { '\uFFFD' in it.name }) return@runCatching null
                        val stems = entries.filter { it.name.endsWith(".cpg", ignoreCase = true) }.map { it.name.dropLast(4).lowercase() }.toSet()
                        entries.filter { it.name.endsWith(".dbf", ignoreCase = true) && it.name.dropLast(4).lowercase() !in stems }
                            .any { entry -> zip.getInputStream(entry).use(::notUtf8) }
                    }
                }.getOrNull()
            } ?: false
            else -> false
        }
        return if (gbk) "CP936" else null
    }

    /**
     * Whether a `.dbf` read from [input] gives no code page in its header
     * (byte 29, the language driver id) and has text that is not UTF-8; the
     * first [MOST] bytes of rows are looked at.
     */
    fun notUtf8(input: InputStream): Boolean {
        val header = upTo(input, 32)
        if (header.size < 32 || header[29].toInt() != 0) return false
        val headerLength = (header[8].toInt() and 0xff) or ((header[9].toInt() and 0xff) shl 8)
        upTo(input, (headerLength - 32).coerceAtLeast(0))
        val rows = upTo(input, MOST)
        // Only bytes above 127 tell: plain ASCII reads the same either way. A character cut at the end is not counted.
        if (rows.none { it < 0 }) return false
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val whole = if (rows.size == MOST) rows.copyOf(lastWhole(rows)) else rows
        return try {
            decoder.decode(ByteBuffer.wrap(whole))
            false
        } catch (_: CharacterCodingException) {
            true
        }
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
}
