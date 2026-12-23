package org.geocrew.storage

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * The names of a KML's fields. GDAL reads the values placemarks have without a
 * schema (`<Data name="岩性">`, as 奥维, Google Earth's users and GeoCrew itself
 * write them) into fields whose names have "_" for every byte that is not an
 * ASCII letter or digit: two Chinese names of one length are one field then,
 * and only the last value of them is left. Such a KML is read from a copy in
 * which they have plain names, and each field gets its own name back.
 */
internal object KmlFields {
    /** A KML to read in place of the one it was made from, and what each of its plain field names stands for. */
    class Plain(val file: File, private val names: Map<String, String>) {
        fun called(field: String): String = names[field] ?: field
    }

    /** [kml] with plain field names, in the new folder [folder] under its own name; null, and nothing written, when all of them are. */
    fun plain(kml: File, folder: File): Plain? {
        val names = LinkedHashMap<String, String>()
        kml.inputStream().use { pass(it, null, names) }
        if (names.isEmpty()) return null
        folder.mkdirs()
        val to = File(folder, kml.name)
        to.outputStream().buffered().use { out -> kml.inputStream().use { pass(it, out, names) } }
        return Plain(to, names.entries.associate { (name, plain) -> plain to name })
    }

    // Copies [from] to [to], if given, each Data's name that is not plain replaced by its own of [names], which takes those it does not have yet.
    private fun pass(from: InputStream, to: OutputStream?, names: MutableMap<String, String>) {
        val input = BufferedInputStream(from, 1 shl 16)
        val tag = ByteArrayOutputStream()
        // Copies on to the end of a CDATA section or comment: two of [mark], or more, and ">".
        fun rest(mark: Char) {
            var marks = 0
            while (true) {
                val b = input.read()
                if (b < 0) return
                to?.write(b)
                if (b == '>'.code && marks >= 2) return
                marks = if (b == mark.code) marks + 1 else 0
            }
        }
        while (true) {
            val b = input.read()
            if (b < 0) return
            if (b != '<'.code) {
                to?.write(b)
                continue
            }
            tag.reset()
            tag.write(b)
            // To its end, or to where it turns out to be something else.
            while (tag.size() < MOST) {
                val next = input.read()
                if (next < 0) break
                tag.write(next)
                if (next == '>'.code || next == '['.code && tag.size() == CDATA.length || next == '-'.code && tag.size() == COMMENT.length) break
            }
            // One character for each byte.
            val text = tag.toString("ISO-8859-1")
            when (text) {
                CDATA, COMMENT -> {
                    to?.write(tag.toByteArray())
                    rest(if (text == CDATA) ']' else '-')
                }
                else -> {
                    val written = NAME.matchAt(text, 0)?.let { it.groups[1] ?: it.groups[2] }
                    val name = written?.let { meant(it.value) }
                    if (written == null || name == null || PLAIN.matches(name)) {
                        to?.write(tag.toByteArray())
                    } else {
                        val plain = names.getOrPut(name) { "gcfield_${names.size + 1}" }
                        to?.write(text.replaceRange(written.range, plain).toByteArray(Charsets.ISO_8859_1))
                    }
                }
            }
        }
    }

    // The name [written] in an attribute, one character for each byte of its UTF-8; null when it is not that, or blank.
    private fun meant(written: String): String? = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(written.toByteArray(Charsets.ISO_8859_1))).toString()
            .replace(ENTITY) { m ->
                val e = m.groupValues[1]
                when {
                    e.startsWith("#x") -> e.drop(2).toIntOrNull(16)
                    e.startsWith("#") -> e.drop(1).toIntOrNull()
                    else -> ENTITIES[e]?.code
                }?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: m.value
            }
            .trim().ifEmpty { null }
    } catch (_: CharacterCodingException) {
        null
    }

    private const val CDATA = "<![CDATA["
    private const val COMMENT = "<!--"
    private val NAME = Regex("""<(?:[\w.-]+:)?Data\s(?:[^>]*?\s)?name\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val PLAIN = Regex("[A-Za-z0-9_]+")
    private val ENTITY = Regex("&(#x[0-9A-Fa-f]{1,6}|#[0-9]{1,7}|[a-z]{2,4});")
    private val ENTITIES = mapOf("lt" to '<', "gt" to '>', "amp" to '&', "quot" to '"', "apos" to '\'')

    // No tag is this long: what looks like one is let through.
    private const val MOST = 1 shl 16
}
