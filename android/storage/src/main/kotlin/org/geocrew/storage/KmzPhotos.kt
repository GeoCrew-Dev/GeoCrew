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
import kotlin.math.abs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.geocrew.core.edit.Attachment
import org.geocrew.core.edit.Feature
import org.geocrew.core.project.KmlLinks
import org.geocrew.core.project.LongWork
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

/**
 * The photos a KMZ carries, brought in as attachments of the features that
 * show them (ADR 0004). A placemark shows a picture in its description
 * (`<img src="files/a.jpg">`) or names it in its ExtendedData; the picture is
 * taken from the KMZ by that path, relative to the KML, and kept in the
 * project's attachment folder. Pictures on the web are not fetched, and a
 * path that is absolute or goes up with `..` is not followed. Unpacking keeps
 * file.unzip's rules: at most [MAX_ENTRIES] entries, [RESERVE] bytes of the
 * storage left free, counted as the bytes are written, and nothing written
 * under a name from the KMZ. A KMZ whose KML only links to others it holds
 * is read through all of them.
 */
internal object KmzPhotos {
    const val MAX_ENTRIES = 20_000
    const val RESERVE = 200L * 1024 * 1024

    /** What a placemark shows: its name and description, as GDAL reads them, the pictures it points to, and where it starts (longitude, latitude). */
    data class Placemark(val name: String?, val description: String?, val pictures: List<String>, val at: Pair<Double, Double>? = null)

    /** A KMZ with no KML in it. */
    class NoKml(message: String) : IOException(message)

    fun isKmz(file: File) = file.extension.equals("kmz", ignoreCase = true)

    /** Opens [file] with its entries' names read as UTF-8, or as GBK where they are not (zips made on Chinese Windows). */
    fun open(file: File): ZipFile {
        // Some readers throw on a name that is not in the charset, others put U+FFFD in its place.
        for (charset in listOf(Charsets.UTF_8, Charset.forName("GBK"))) {
            val zip = try {
                ZipFile(file, charset)
            } catch (e: IllegalArgumentException) {
                continue
            }
            val readable = try {
                zip.entries().asSequence().none { '\uFFFD' in it.name }
            } catch (e: IllegalArgumentException) {
                false
            }
            if (readable) return zip
            zip.close()
        }
        // In neither: the KML at least may have a name that reads.
        return try {
            ZipFile(file, Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            throw IOException("the names in ${file.name} cannot be read", e)
        }
    }

    /** A KML taken out of a KMZ: its entry there, and the file it is in now. */
    class Unpacked(val entry: ZipEntry, val file: File)

    /**
     * The KMLs read from a KMZ, the main one first and then those its
     * NetworkLinks lead to within the KMZ ([KmlLinks]); how many links lead to
     * the web, which are not fetched, and how many to what could not be read.
     */
    class Kmls(val all: List<Unpacked>, val onWeb: Int, val leftOut: Int)

    /**
     * [block] with [file] open, its KMLs taken out to a folder of their own,
     * and that folder, which is gone afterwards. They are unpacked one after
     * the other with all of them kept until the end, so [RESERVE] is left free
     * by all of them together. Throws [NoKml], or an [IOException] when the KMZ
     * cannot be read or there is no room for its main KML.
     */
    inline fun <T> withKmls(file: File, block: (ZipFile, Kmls, File) -> T): T {
        val scratch = File.createTempFile("geocrew-kmz", "").also { it.delete(); it.mkdirs() }
        try {
            return open(file).use { zip -> block(zip, takeOut(file, zip, scratch), scratch) }
        } finally {
            scratch.deleteRecursively()
        }
    }

    fun takeOut(file: File, zip: ZipFile, scratch: File): Kmls {
        val main = mainKml(zip) ?: throw NoKml("${file.name} holds no KML")
        val byLowerCase = namesOf(zip)
        val taken = LinkedHashMap<String, Unpacked>()
        val found = KmlLinks.follow(
            main.name,
            target = { from, link ->
                val written = link.trim()
                val path = resolve(from, written)
                when {
                    path != null -> entry(zip, path, byLowerCase)?.takeIf { it.name.endsWith(".kml", ignoreCase = true) }
                        ?.let { KmlLinks.Target.Inside(it.name) } ?: KmlLinks.Target.Nowhere(path)
                    SCHEME.containsMatchIn(written) && !written.startsWith("file:", ignoreCase = true) -> KmlLinks.Target.Web(written)
                    else -> KmlLinks.Target.Nowhere(written)
                }
            },
            read = { path ->
                val entry = if (path == main.name) main else zip.getEntry(path)
                val out = File(scratch, "${taken.size}.kml")
                // What a linked KML cannot give does not keep the others from coming; the main one's trouble is the KMZ's.
                val fits = try {
                    extract(zip, entry, out)
                } catch (e: IOException) {
                    if (entry === main) throw e
                    false
                }
                if (!fits) {
                    if (entry === main) throw IOException("there is no room to unpack ${file.name}")
                    null
                } else {
                    // One in GBK, which GDAL cannot read, is turned into UTF-8.
                    XmlText.inUtf8(out, File(scratch, "utf-8"))?.let { made -> if (!made.renameTo(out)) throw IOException("cannot write ${out.name}") }
                    taken[path] = Unpacked(entry, out)
                    out.inputStream().use(::linksIn)
                }
            },
        )
        val files = found?.files.orEmpty()
        return Kmls(files.map(taken::getValue), found?.onWeb ?: 0, found?.leftOut ?: 0)
    }

    /** Where the NetworkLinks of the KML in [input] lead, as written there; those before the place where it stops being XML, if it does. */
    fun linksIn(input: InputStream): List<String> {
        val found = ArrayList<String>()
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, null)
            var depth = -1 // the NetworkLink's, while in one
            var link = -1 // its Link's (Url's, in KML 2.0): an icon of its style has an href too
            while (true) {
                when (parser.next()) {
                    XmlPullParser.END_DOCUMENT -> return found
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.substringAfter(':')
                        when {
                            depth < 0 -> if (tag == "NetworkLink") depth = parser.depth
                            parser.depth == depth + 1 -> link = if (tag == "Link" || tag == "Url") parser.depth else -1
                            link >= 0 && tag == "href" -> text(parser).trim().takeIf { it.isNotEmpty() }?.let { found += it }
                        }
                    }
                    XmlPullParser.END_TAG -> if (parser.depth == depth) depth = -1
                }
            }
        } catch (e: XmlPullParserException) {
            return found
        } catch (e: IOException) {
            return found // the end came before its time
        }
    }

    /** The placemarks of [kml] in [zip]; none when it is not written as XML should be: the features come without pictures then. */
    fun marksOf(zip: ZipFile, kml: ZipEntry): List<Placemark> = try {
        zip.getInputStream(kml).use(::placemarks)
    } catch (e: XmlPullParserException) {
        emptyList()
    } catch (e: IOException) {
        emptyList()
    }

    /** Whether the KMZ [file] has a KML in it. */
    fun holdsKml(file: File): Boolean = open(file).use { mainKml(it) != null }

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

    /** Whether [folder] has room for [size] bytes more, with [RESERVE] left free. */
    fun hasRoom(folder: File, size: Long): Boolean = free(folder) - RESERVE >= size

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
        var at: Pair<Double, Double>? = null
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
                        at = null
                        pictures.clear()
                    }
                    depth < 0 -> {}
                    tag == "name" && parser.depth == depth + 1 -> name = text(parser)
                    tag == "description" && parser.depth == depth + 1 -> description = text(parser).also { pictures += picturesIn(it) }
                    tag == "coordinates" && at == null -> at = firstPosition(text(parser))
                    tag == "value" || tag == "SimpleData" -> pictures += picturesIn(text(parser))
                }
            } else if (event == XmlPullParser.END_TAG && depth >= 0 && parser.depth == depth && parser.name.substringAfter(':') == "Placemark") {
                found += Placemark(name, description, pictures.distinct(), at)
                depth = -1
            }
        }
        return found
    }

    // The first position of a coordinates element: "114.3,30.6,25 114.4,30.7,26".
    private fun firstPosition(coordinates: String): Pair<Double, Double>? {
        val n = coordinates.trim().split(Regex("\\s+"), 2).first().split(',')
        return (n.getOrNull(0)?.toDoubleOrNull() ?: return null) to (n.getOrNull(1)?.toDoubleOrNull() ?: return null)
    }

    // An element's text; HTML written into it without CDATA reads as elements, and gives what its src and href say.
    fun text(parser: XmlPullParser): String {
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
        val folder = kml.replace('\\', '/').removePrefix("./").substringBeforeLast('/', "")
        return (if (folder.isEmpty()) parts else listOf(folder) + parts).joinToString("/")
    }

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

    /** The files in [zip] by their names in lower case, with "/" where Windows software wrote "\" and without a "./" before them; none of a zip with more than [MAX_ENTRIES]. */
    fun namesOf(zip: ZipFile): Map<String, ZipEntry> =
        if (zip.size() > MAX_ENTRIES) emptyMap() else zip.entries().asSequence().filter { !it.isDirectory }.associateBy { it.name.lowercase().replace('\\', '/').removePrefix("./") }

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
     * [zip], the pictures their placemarks show, each feature matched to its
     * placemark by [marks].
     */
    fun attach(project: Project, layer: String, zip: ZipFile, kml: String, marks: Marks, kept: HashMap<String, AttachmentFiles.Stored?>, scratch: File, made: MutableList<File>): Counts {
        val store = project.target(layer).store
        val byLowerCase = namesOf(zip)
        var taken = 0
        var leftOut = 0
        val found = marks.match(store.features().sortedBy { it.fid }).toList()
        for ((i, match) in found.withIndex()) {
            LongWork.at(i, found.size)
            val (fid, mark) = match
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
                            if (extract(zip, e, out, project.attachments)) AttachmentFiles.store(project.attachments, out, AttachmentFiles.typeOf(path), made) else null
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
            if (attachments.isNotEmpty()) store.setAttachments(fid, attachments)
        }
        return Counts(taken, leftOut)
    }

    private fun value(properties: JsonObject, key: String): String? =
        properties.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value?.let { (it as? JsonPrimitive)?.contentOrNull }

    // GDAL may trim or fold the white space in a name or description: what is left is compared.
    private fun folded(s: String?) = s?.trim()?.replace(SPACES, " ").orEmpty()

    private val SPACES = Regex("\\s+")

    // The first position in a geometry's coordinates, however deep the arrays.
    private fun start(geometry: JsonElement?): Pair<Double, Double>? {
        val o = geometry as? JsonObject ?: return null
        var e: JsonElement? = o["coordinates"] ?: return start((o["geometries"] as? JsonArray)?.firstOrNull())
        while (e is JsonArray && e.firstOrNull() is JsonArray) e = e.first()
        val n = (e as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull } ?: return null
        return (n.getOrNull(0) ?: return null) to (n.getOrNull(1) ?: return null)
    }

    /**
     * The placemarks no feature has been given yet. Many may share a name and
     * even a description (every point named 照片), so a feature gets the one of
     * its name that starts where it does, of several there one with its
     * description too. One found nowhere so gets the only one left of its name
     * and description, and none when several could be it: a photo on the wrong
     * point is worse than one left out.
     */
    class Marks(all: List<Placemark>) {
        private class Mark(val placemark: Placemark) {
            val name = folded(placemark.name)
            val description = folded(placemark.description)
            var used = false
        }

        // In the file's order, those with pictures and those without: one without is still some feature's.
        private val marks = all.map(::Mark)
        private val byPlace = HashMap<Triple<String, Long, Long>, MutableList<Mark>>().apply {
            for (m in marks) m.placemark.at?.let { (x, y) -> getOrPut(Triple(m.name, cell(x), cell(y))) { ArrayList() } += m }
        }
        private val byName = marks.groupBy { it.name }

        private fun cell(degrees: Double) = Math.floor(degrees / NEAR).toLong()

        /** Each of [features] that has a placemark with pictures, by fid, with it. */
        fun match(features: List<Feature>): List<Pair<Long, Placemark>> {
            val found = ArrayList<Pair<Long, Placemark>>()
            val rest = ArrayList<Feature>()
            for (f in features) {
                val at = start(f.geometry)
                val name = folded(value(f.properties, "name"))
                val near = if (at == null) emptyList() else {
                    val (x, y) = at
                    (-1L..1L).flatMap { dx -> (-1L..1L).flatMap { dy -> byPlace[Triple(name, cell(x) + dx, cell(y) + dy)].orEmpty() } }
                        .filter { m -> !m.used && m.placemark.at!!.let { abs(it.first - x) <= NEAR && abs(it.second - y) <= NEAR } }
                }
                val description = folded(value(f.properties, "description"))
                val mark = near.firstOrNull { it.description == description } ?: near.firstOrNull()
                if (mark == null) rest += f else take(f, mark, found)
            }
            for (f in rest) {
                val description = folded(value(f.properties, "description"))
                val left = byName[folded(value(f.properties, "name"))].orEmpty().filter { !it.used && (description.isEmpty() || it.description == description) }
                left.singleOrNull()?.let { take(f, it, found) }
            }
            return found
        }

        private fun take(f: Feature, mark: Mark, found: MutableList<Pair<Long, Placemark>>) {
            mark.used = true
            if (mark.placemark.pictures.isNotEmpty()) found += f.fid to mark.placemark
        }
    }

    // How far apart, in degrees, a feature and its placemark may start: about 0.1 m, for what writing and reading rounds.
    private const val NEAR = 1e-6
}
