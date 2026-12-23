package org.geocrew.storage

import java.io.File
import java.nio.file.Files
import org.geocrew.core.files.Gbk

/**
 * The text encoding of MapInfo files that do not say theirs: many programs
 * write `Charset "Neutral"` whatever the text is in, and GDAL then takes it as
 * it is, so Chinese in GBK comes in as nonsense, field names too. A table that
 * says Neutral, or nothing, and whose text does not look like UTF-8 is taken to
 * be GBK, as a Shapefile is ([ShapefileText]).
 */
internal object MapInfoText {
    /**
     * [file] (a `.mif` or `.tab`) as GDAL reads it right, in the new folder
     * [folder]: the same file saying it is in GBK, its other files linked to.
     * Null, and nothing written, when [file] is something else or needs none of it.
     */
    fun saidToBeGbk(file: File, folder: File): File? {
        val kind = file.extension.lowercase()
        if (kind != "mif" && kind != "tab") return null
        val start = file.inputStream().use { ShapefileText.upTo(it, ShapefileText.MOST) }
        // One character for each byte, whatever they stand for.
        val header = String(start, 0, minOf(start.size, HEADER), Charsets.ISO_8859_1)
        val said = CHARSET.find(header)
        if (said != null && !said.groupValues[1].equals("Neutral", ignoreCase = true)) return null
        val siblings = file.parentFile?.listFiles().orEmpty().filter { it != file && it.nameWithoutExtension == file.nameWithoutExtension }
        fun sibling(extension: String) = siblings.firstOrNull { it.extension.equals(extension, ignoreCase = true) }
        val values = if (kind == "mif") sibling("mid")?.inputStream()?.use { pieces(ShapefileText.upTo(it, ShapefileText.MOST)) }
        else sibling("dat")?.inputStream()?.use { ShapefileText.ofDat(it, fieldsOf(header)).toList().asSequence() }
        if (!Gbk.likely(pieces(start) + values.orEmpty())) return null
        val saying = when {
            // A .tab says it up to twice, on a line of its own too.
            said != null -> header.replace(CHARSET, GBK).replace(ALONE, "!charset WindowsSimpChinese")
            // Nothing said: in a .mif it goes after the first line, the version, in a .tab after the table's type.
            kind == "mif" -> header.replaceFirst("\n", "\n$GBK\n")
            else -> header.replaceFirst(TYPE, "Type NATIVE $GBK")
        }
        folder.mkdirs()
        for (s in siblings) if (s.isFile) Files.createSymbolicLink(File(folder, s.name).toPath(), s.absoluteFile.toPath())
        return File(folder, file.name).also { made ->
            made.outputStream().use { out ->
                out.write(saying.toByteArray(Charsets.ISO_8859_1))
                file.inputStream().use { rest ->
                    ShapefileText.upTo(rest, HEADER)
                    rest.copyTo(out)
                }
            }
        }
    }

    // The bits of text in [bytes] between the marks that part them, so that one cut at its field's width is told from one in another encoding.
    private fun pieces(bytes: ByteArray): Sequence<ByteArray> = sequence {
        var from = 0
        for (i in 0..bytes.size) {
            if (i < bytes.size && bytes[i] !in MARKS) continue
            if (i > from) yield(bytes.copyOfRange(from, i))
            from = i + 1
        }
    }

    // Which fields of a .tab with [header] are text, in their order.
    private fun fieldsOf(header: String): List<Boolean> =
        header.substringAfter("Fields ", "").lineSequence().drop(1).takeWhile { ';' in it }.map { TEXT.containsMatchIn(it) }.toList()

    private val CHARSET = Regex("""Charset\s+"([^"]*)"""", RegexOption.IGNORE_CASE)
    private val ALONE = Regex("""!charset\s+Neutral""", RegexOption.IGNORE_CASE)
    private val TYPE = Regex("""Type\s+NATIVE""", RegexOption.IGNORE_CASE)
    private val TEXT = Regex("""\sChar\s*\(""", RegexOption.IGNORE_CASE)
    private const val GBK = "Charset \"WindowsSimpChinese\""
    private const val HEADER = 1 shl 16
    private val MARKS = "\"\r\n\t ,;()".map { it.code.toByte() }.toSet()
}
