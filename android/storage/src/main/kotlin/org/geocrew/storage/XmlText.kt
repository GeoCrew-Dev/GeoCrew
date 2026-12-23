package org.geocrew.storage

import java.io.File
import java.nio.charset.Charset

/**
 * The encoding of files written in XML (KML, GPX, GML). GDAL's reader knows
 * UTF-8, UTF-16 and Latin-1 only, and refuses the ones older Chinese programs
 * and GPS receivers write, which say `encoding="GB2312"` at their start.
 */
internal object XmlText {
    /** [file] in UTF-8, saying so, in the new folder [folder] under its own name; null, and nothing written, when it is no such file or GDAL reads it as it is. */
    fun inUtf8(file: File, folder: File): File? {
        if (file.extension.lowercase() !in KINDS || !file.isFile) return null
        val start = file.inputStream().use { ShapefileText.upTo(it, START) }
        // One character for each byte: what is before the name of the encoding is ASCII.
        val said = ENCODING.find(String(start, Charsets.ISO_8859_1)) ?: return null
        val name = said.groupValues[1]
        val charset = when {
            KNOWN.any { it.equals(name, ignoreCase = true) } -> return null
            // Files that say GB2312 have characters only its larger successors do.
            name.startsWith("gb", ignoreCase = true) || name.equals("x-gbk", ignoreCase = true) || name.equals("cp936", ignoreCase = true) -> Charset.forName("GB18030")
            else -> runCatching { Charset.forName(name) }.getOrNull() ?: return null
        }
        folder.mkdirs()
        return File(folder, file.name).also { made ->
            made.outputStream().use { out ->
                out.write(String(start, 0, said.range.last + 1, Charsets.ISO_8859_1).replaceRange(said.groups[1]!!.range, "UTF-8").toByteArray(Charsets.ISO_8859_1))
                file.inputStream().use { rest ->
                    ShapefileText.upTo(rest, said.range.last + 1)
                    val writer = out.writer(Charsets.UTF_8)
                    rest.reader(charset).copyTo(writer)
                    writer.flush()
                }
            }
        }
    }

    private val KINDS = setOf("kml", "gpx", "gml", "xml")
    private val KNOWN = listOf("UTF-8", "UTF8", "UTF-16", "US-ASCII", "ISO-8859-1")
    private val ENCODING = Regex("""^\s*<\?xml\s[^>]*?encoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""")
    private const val START = 256
}
