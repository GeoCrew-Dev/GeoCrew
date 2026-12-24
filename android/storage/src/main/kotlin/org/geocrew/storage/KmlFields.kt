package org.geocrew.storage

import android.util.Xml
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Columns
import org.geocrew.core.project.HtmlText
import org.geocrew.core.project.LongWork
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/**
 * The values a KML's placemarks have besides their names and descriptions
 * (`<ExtendedData>`: `<Data name="岩性">`, as 奥维 and GeoCrew itself write
 * them, or a schema's `<SimpleData>`). GDAL's KML driver leaves them all out,
 * and its other one mixes up fields with Chinese names. So they are read here,
 * and the KML is given to GDAL as a copy in which each placemark's name says
 * which one it is, to put its own name and its values back by.
 */
internal object KmlFields {
    class Mark(val name: String?, val values: Map<String, String>)

    /** The KML to read in place of the one it was made from, and what its placemarks are called and have. */
    class Marked(val file: File, private val marks: List<Mark>) {
        /** [features], with [fields], as GDAL reads them from [file]: with their own names, and the values they have as fields: numbers where all of a field's are ([Columns]), text otherwise. */
        fun dressed(fields: List<Field>, features: List<Feature>): Pair<List<Field>, List<Feature>> {
            val nameField = fields.firstOrNull { it.name.equals("name", ignoreCase = true) }?.name ?: return fields to features
            val own = features.map { f ->
                (f.properties[nameField] as? JsonPrimitive)?.contentOrNull?.let(SIGN::find)?.groupValues?.get(1)?.toIntOrNull()?.let(marks::getOrNull)
            }
            // Only what this layer's placemarks have, in the order it comes; one called like a field that is there takes a number.
            val taken = fields.mapTo(HashSet()) { it.name.lowercase() }
            val called = LinkedHashMap<String, String>()
            for (m in own) for (key in m?.values?.keys.orEmpty()) {
                if (key !in called) called[key] = generateSequence(1) { it + 1 }.map { if (it == 1) key else "$key $it" }.first { taken.add(it.lowercase()) }
            }
            val types = called.keys.associateWith { key -> Columns.typeOf(own.mapNotNull { it?.values?.get(key) }) }
            fun valueOf(key: String, value: String): JsonPrimitive = when (types.getValue(key)) {
                FieldType.REAL -> JsonPrimitive(value.trim().toDouble())
                FieldType.INTEGER, FieldType.INTEGER64 -> JsonPrimitive(value.trim().toLong())
                else -> JsonPrimitive(value)
            }
            return fields + called.map { (key, name) -> Field(name, types.getValue(key)) } to features.zip(own) { f, m ->
                if (m == null) f else f.copy(
                    properties = JsonObject(f.properties + (nameField to (m.name?.let(::JsonPrimitive) ?: JsonNull)) + m.values.map { (key, value) -> called.getValue(key) to valueOf(key, value) }),
                )
            }
        }
    }

    /** What was read, with the descriptions that are web pages, as Google Earth shows them, made text to read ([HtmlText]). */
    fun readable(read: Pair<List<Field>, List<Feature>>): Pair<List<Field>, List<Feature>> {
        val (fields, features) = read
        val field = fields.firstOrNull { it.name.equals("description", ignoreCase = true) }?.name ?: return read
        return fields to features.map { f ->
            val was = (f.properties[field] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@map f
            val now = HtmlText.plain(was)
            if (now == was) f else f.copy(properties = JsonObject(f.properties + (field to if (now.isEmpty()) JsonNull else JsonPrimitive(now))))
        }
    }

    /** [kml] marked, in the new folder [folder] under its own name; null, and nothing written, when none of its placemarks has such values, or it is not written as XML should be. */
    fun marked(kml: File, folder: File): Marked? {
        val marks = try {
            kml.inputStream().use(::read)
        } catch (_: XmlPullParserException) {
            return null
        } catch (_: IOException) {
            return null
        }
        if (marks.all { it.values.isEmpty() }) return null
        folder.mkdirs()
        val to = File(folder, kml.name)
        to.outputStream().buffered().use { out -> kml.inputStream().use { mark(it, out) } }
        return Marked(to, marks)
    }

    // The placemarks of the KML in [input], in the order they start.
    private fun read(input: InputStream): List<Mark> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)
        val found = ArrayList<Mark>()
        var depth = -1 // the Placemark's, while in one
        var name: String? = null
        var data: String? = null // the Data's name, while in one
        var values = LinkedHashMap<String, String>()
        fun put(key: String?, value: String) {
            if (!key.isNullOrBlank() && value.isNotBlank()) values[key.trim()] = value
        }
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) return found
            val tag = parser.name?.substringAfter(':')
            if (event == XmlPullParser.START_TAG) {
                when {
                    depth < 0 -> if (tag == "Placemark") {
                        depth = parser.depth
                        name = null
                        values = LinkedHashMap()
                    }
                    tag == "name" && parser.depth == depth + 1 -> name = KmzPhotos.text(parser).trim().ifEmpty { null }
                    tag == "Data" -> data = parser.getAttributeValue(null, "name")
                    tag == "value" && data != null -> put(data, KmzPhotos.text(parser))
                    tag == "SimpleData" -> parser.getAttributeValue(null, "name").let { put(it, KmzPhotos.text(parser)) }
                }
            } else if (event == XmlPullParser.END_TAG && depth >= 0) {
                if (tag == "Data") data = null
                if (parser.depth == depth) {
                    LongWork.check()
                    found += Mark(name, values)
                    depth = -1
                }
            }
        }
    }

    // Copies [from] to [to], each placemark given a name that is its number, and its own name and values put where no reader looks for them.
    private fun mark(from: InputStream, to: OutputStream) {
        val input = BufferedInputStream(from, 1 shl 16)
        val tag = ByteArrayOutputStream()
        var number = 0
        var inside = false
        while (true) {
            val b = input.read()
            if (b < 0) return
            if (b != '<'.code) {
                to.write(b)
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
            if (text == CDATA || text == COMMENT) {
                to.write(tag.toByteArray())
                rest(input, to, if (text == CDATA) ']' else '-')
                continue
            }
            val named = TAG.matchAt(text, 0)
            if (named == null) {
                to.write(tag.toByteArray())
                continue
            }
            val (end, prefix, name) = named.destructured
            LongWork.check()
            val written = when {
                name == "Placemark" && end.isNotEmpty() -> text.also { inside = false }
                name == "Placemark" && !text.endsWith("/>") -> text.also { inside = true } + "<${prefix}name>gc-${number++}-</${prefix}name>"
                name == "Placemark" -> text.also { number++ }
                inside -> "<$end${prefix}gc$name" + text.substring(named.range.last + 1)
                else -> text
            }
            to.write(written.toByteArray(Charsets.ISO_8859_1))
        }
    }

    // Copies on to the end of a CDATA section or comment: two of [mark], or more, and ">".
    private fun rest(input: InputStream, to: OutputStream, mark: Char) {
        var marks = 0
        while (true) {
            val b = input.read()
            if (b < 0) return
            to.write(b)
            if (b == '>'.code && marks >= 2) return
            marks = if (b == mark.code) marks + 1 else 0
        }
    }

    private const val CDATA = "<![CDATA["
    private const val COMMENT = "<!--"
    private val SIGN = Regex("^\\s*gc-(\\d+)-\\s*$")
    private val TAG = Regex("""<(/?)((?:[\w.-]+:)?)(Placemark|name|ExtendedData)(?=[\s/>])""")

    // No tag is this long: what looks like one is let through.
    private const val MOST = 1 shl 16
}
