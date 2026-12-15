package org.geocrew.storage

import android.util.Xml
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.Charset
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.edit.Attachment
import org.xmlpull.v1.XmlPullParser

/**
 * The photos a KMZ carries, brought in as attachments of the features that
 * show them (ADR 0004). A placemark shows a picture in its description
 * (`<img src="files/a.jpg">`) or names it in its ExtendedData; the picture is
 * taken from the KMZ by that path, relative to the KML, and kept in the
 * project's attachment folder. Pictures on the web are not fetched, and a
 * path that is absolute or goes up with `..` is not followed. Unpacking keeps
 * file.unzip's rules: at most [MAX_ENTRIES] entries, [RESERVE] bytes of the
 * storage left free, counted as the bytes are written, and nothing written
 * under a name from the KMZ.
 */
internal object KmzPhotos {
    const val MAX_ENTRIES = 20_000
    const val RESERVE = 200L * 1024 * 1024

    /** What a placemark shows: its name and description, as GDAL reads them, and the pictures it points to. */
    data class Placemark(val name: String?, val description: String?, val pictures: List<String>)

    fun isKmz(file: File) = file.extension.equals("kmz", ignoreCase = true)

    /** Opens [file] with its entries' names read as UTF-8, or as GBK where they are not (zips made on Chinese Windows). */
    fun open(file: File): ZipFile {
        val utf8 = ZipFile(file, Charsets.UTF_8)
        try {
            utf8.entries().toList()
            return utf8
        } catch (e: IllegalArgumentException) {
            utf8.close()
        }
        return ZipFile(file, Charset.forName("GBK"))
    }

    /** The KMZ's KML: doc.kml at the top, as readers look for it, or else the first KML in it. */
    fun mainKml(zip: ZipFile): ZipEntry? =
        zip.getEntry("doc.kml")?.takeIf { !it.isDirectory }
            ?: zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.endsWith(".kml", ignoreCase = true) }

    /**
     * Writes [entry] to [out], as long as that leaves [RESERVE] free there and
     * in [then], where it is to be kept; false, with nothing left behind, where it would not.
     */
    fun extract(zip: ZipFile, entry: ZipEntry, out: File, then: File? = null): Boolean {
        val budget = minOf(free(out.parentFile), then?.let(::free) ?: Long.MAX_VALUE) - RESERVE
        if (budget <= 0) return false
        var written = 0L
        try {
            zip.getInputStream(entry).use { input ->
                out.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        written += n
                        if (written > budget) throw IOException("no room")
                        output.write(buffer, 0, n)
                    }
                }
            }
            return true
        } catch (e: IOException) {
            out.delete()
            if (written > budget) return false
            throw e
        }
    }

    private fun free(folder: File?): Long {
        var f = folder
        while (f != null && !f.exists()) f = f.parentFile
        return f?.usableSpace ?: 0L
    }

    /** The placemarks of the KML in [input], in the order they come. */
    fun placemarks(input: InputStream): List<Placemark> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)
        val found = ArrayList<Placemark>()
        var depth = -1 // the Placemark's, while in one
        var name: String? = null
        var description: String? = null
        val pictures = ArrayList<String>()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            if (event == XmlPullParser.START_TAG) {
                val tag = parser.name.substringAfter(':')
                when {
                    tag == "Placemark" && depth < 0 -> {
                        depth = parser.depth
                        name = null
                        description = null
                        pictures.clear()
                    }
                    depth < 0 -> {}
                    tag == "name" && parser.depth == depth + 1 -> name = text(parser)
                    tag == "description" && parser.depth == depth + 1 -> description = text(parser).also { pictures += picturesIn(it) }
                    tag == "value" || tag == "SimpleData" -> pictures += picturesIn(text(parser))
                }
            } else if (event == XmlPullParser.END_TAG && depth >= 0 && parser.depth == depth && parser.name.substringAfter(':') == "Placemark") {
                found += Placemark(name, description, pictures.distinct())
                depth = -1
            }
        }
        return found
    }

    // An element's text; HTML written into it without CDATA reads as elements, and gives what its src and href say.
    private fun text(parser: XmlPullParser): String {
        val start = parser.depth
        val text = StringBuilder()
        while (true) {
            when (parser.next()) {
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.START_TAG -> for (i in 0 until parser.attributeCount) {
                    val attribute = parser.getAttributeName(i).lowercase()
                    if (attribute == "src" || attribute == "href") text.append(" $attribute=\"").append(parser.getAttributeValue(i)).append('"')
                }
                XmlPullParser.END_TAG -> if (parser.depth == start) return text.toString()
                XmlPullParser.END_DOCUMENT -> return text.toString()
            }
        }
    }

    private val SOURCE = Regex("""(?i)\b(?:src|href)\s*=\s*["']([^"']+)["']""")

    /** The pictures [text] points to: an img's src or a link's href, or the whole of it where it is one path to a picture. */
    fun picturesIn(text: String): List<String> {
        val whole = text.trim()
        val named = SOURCE.findAll(text).map { it.groupValues[1].trim() }.toList() +
            listOfNotNull(whole.takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) && '<' !in it && '"' !in it })
        return named.filter { AttachmentFiles.typeOf(it.substringBefore('?').substringBefore('#')).startsWith("image/") }
    }

    /**
     * Where [picture], written in the KML at [kml] (its path in the KMZ), is in
     * the KMZ; null for a picture on the web or elsewhere on a device, and for a
     * path that is absolute or has `..` in it.
     */
    fun resolve(kml: String, picture: String): String? {
        val path = picture.trim().replace('\\', '/').substringBefore('#').substringBefore('?')
        if (path.isEmpty() || path.startsWith("/") || SCHEME.containsMatchIn(path)) return null
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        if (".." in parts) return null
        val folder = kml.substringBeforeLast('/', "")
        return (if (folder.isEmpty()) parts else listOf(folder) + parts).joinToString("/")
    }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    /** [path]'s entry in [zip]: as written, with %20 and the like decoded, or in another case. */
    fun entry(zip: ZipFile, path: String, byLowerCase: Map<String, ZipEntry>): ZipEntry? {
        val decoded = runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrNull()
        return listOfNotNull(path, decoded).firstNotNullOfOrNull { zip.getEntry(it)?.takeIf { e -> !e.isDirectory } }
            ?: listOfNotNull(path, decoded).firstNotNullOfOrNull { byLowerCase[it.lowercase()] }
    }

    /** How many of the pictures were brought in, and how many were left out. */
    data class Counts(val taken: Int, val leftOut: Int)

    /**
     * Gives the features of [layer], just imported from the KML at [kml] in
     * [zip], the pictures their placemarks show. A feature is matched to the
     * next placemark of the same name and description: GDAL reads placemarks
     * in the order they come.
     */
    fun attach(project: Project, layer: String, zip: ZipFile, kml: String, marks: MutableList<Placemark>, kept: HashMap<String, AttachmentFiles.Stored?>, scratch: File): Counts {
        val store = project.target(layer).store
        val byLowerCase = if (zip.size() > MAX_ENTRIES) emptyMap() else zip.entries().asSequence().filter { !it.isDirectory }.associateBy { it.name.lowercase() }
        var taken = 0
        var leftOut = 0
        for (feature in store.features().sortedBy { it.fid }) {
            val name = value(feature.properties, "name")
            val description = value(feature.properties, "description")
            val at = marks.indexOfFirst { same(it.name, name) && same(it.description, description) }
                .takeIf { it >= 0 } ?: if (description.isNullOrBlank()) marks.indexOfFirst { same(it.name, name) } else -1
            if (at < 0) continue
            val mark = marks.removeAt(at)
            val attachments = ArrayList<Attachment>()
            for (picture in mark.pictures) {
                val path = resolve(kml, picture)
                // A picture on the web is not fetched, and is not counted as left out: it was never in the KMZ.
                if (path == null) {
                    if (!SCHEME.containsMatchIn(picture.trim()) || picture.trim().startsWith("file:", ignoreCase = true)) leftOut++
                    continue
                }
                val stored = kept.getOrPut(path) {
                    val entry = if (zip.size() > MAX_ENTRIES) null else entry(zip, path, byLowerCase)
                    entry?.let { e ->
                        val out = File(scratch, UUID.randomUUID().toString())
                        try {
                            if (extract(zip, e, out, project.attachments)) AttachmentFiles.store(project.attachments, out, AttachmentFiles.typeOf(path)) else null
                        } catch (broken: IOException) {
                            null // a picture the KMZ holds broken is left out; the rest still come
                        } finally {
                            out.delete()
                        }
                    }
                }
                if (stored == null) {
                    leftOut++
                    continue
                }
                val shown = runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path)
                attachments += Attachment(UUID.randomUUID().toString(), stored.file, stored.type, stored.size, shown.substringAfterLast('/'), stored.thumb)
                taken++
            }
            if (attachments.isNotEmpty()) store.setAttachments(feature.fid, attachments)
        }
        return Counts(taken, leftOut)
    }

    private fun value(properties: kotlinx.serialization.json.JsonObject, key: String): String? =
        properties.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value?.let { (it as? JsonPrimitive)?.contentOrNull }

    // GDAL may trim or fold the white space in a name or description: compare what is left.
    private fun same(a: String?, b: String?): Boolean {
        fun norm(s: String?) = s?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        return norm(a) == norm(b)
    }
}
