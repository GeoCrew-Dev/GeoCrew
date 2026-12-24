package org.geocrew.core.project.maps

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder

/**
 * What a WMTS or WMS server offers, as it says itself: its [title] and its
 * [layers], the first [MOST_LAYERS] of them ([more] when there are others).
 */
class MapService(val title: String, val layers: List<Layer>, val more: Boolean) {
    /** Why a layer cannot be shown. */
    enum class Why {
        /** Cut or drawn only in systems this app cannot turn into the map's. */
        GRID,

        /** Only in formats that are not pictures it can draw. */
        FORMAT,
    }

    /**
     * A layer to pick: [name] is the server's, [title] for people, [groups] what
     * it stands under. [why] it cannot be shown, null when it can; [crs] then
     * says the systems it has.
     */
    class Layer internal constructor(val name: String, val title: String, val groups: List<String>, val credit: String, val why: Why?, val crs: List<String>, private val make: () -> MapSource?) {
        /** The layer as a map of the user's, called [name], with [id]; null when it cannot be shown. */
        fun source(id: String, name: String, credit: List<Credit>): MapSource? = if (why != null) null else make()?.copy(id = id, name = name, credit = credit)
    }

    /** Why a server's answer told nothing. */
    enum class Wrong {
        /** A web page, or some other thing. */
        NOT_A_SERVICE,

        /** The server says it will not. */
        REFUSED,

        /** It breaks off, or makes no sense. */
        BROKEN,

        /** It has no layers. */
        EMPTY,
    }

    class Unreadable(val wrong: Wrong) : IOException("the service's description will not do: ${wrong.name.lowercase()}")

    /** The answer goes past what any service's would: made to do harm, or no description at all. */
    class TooMuch(what: String) : IOException(what)

    companion object {
        const val MOST_LAYERS = 5_000
        private const val MOST_GRIDS = 500
        private const val MOST_LEVELS = 60

        // How many formats, grids or dimensions of one layer are kept: a description is up to 100 MB, and may be of nothing else.
        private const val MOST_WORDS = 500

        private fun MutableCollection<String>.keep(word: String) {
            if (size < MOST_WORDS) add(word)
        }

        /** What to ask a server at the address [typed] for its description, the likeliest first; [typed] itself when it asks for one already. */
        fun addresses(typed: String): List<String> {
            val (path, query) = split(typed.trim())
            if (path.endsWith(".xml", ignoreCase = true) || query.any { it.first.equals("request", ignoreCase = true) && it.second.equals("GetCapabilities", ignoreCase = true) }) return listOf(typed.trim())
            val rest = query.filter { it.first.lowercase() !in SERVICE_PARTS }
            fun kvp(service: String) = join(path, listOf("SERVICE" to service, "REQUEST" to "GetCapabilities") + rest)
            val arcgis = Regex("""/(MapServer|ImageServer)/?$""", RegexOption.IGNORE_CASE).containsMatchIn(path)
            return when {
                arcgis -> listOf(join(path.trimEnd('/') + "/WMTS/1.0.0/WMTSCapabilities.xml", rest))
                "wmts" in path.lowercase() -> listOf(kvp("WMTS"), kvp("WMS"))
                else -> listOf(kvp("WMS"), kvp("WMTS"))
            }
        }

        /**
         * Reads the description in [input], which came from [asked] (its keys as {key}, {key2}); [keys] are those keys, taken
         * out again where the server's own addresses repeat them. [stop] ends it early.
         */
        fun read(input: InputStream, asked: String, keys: List<String> = emptyList(), stop: () -> Boolean = { false }): MapService {
            val xml = XmlScan(input, stop)
            while (true) {
                when (xml.next()) {
                    XmlScan.Event.OPEN -> return when (xml.name) {
                        "Capabilities" -> Wmts(xml, asked, keys).read()
                        "WMS_Capabilities", "WMT_MS_Capabilities" -> Wms(xml, asked, keys).read()
                        "ExceptionReport", "ServiceExceptionReport" -> throw Unreadable(Wrong.REFUSED)
                        else -> throw Unreadable(Wrong.NOT_A_SERVICE)
                    }
                    XmlScan.Event.END, XmlScan.Event.TEXT -> throw Unreadable(Wrong.NOT_A_SERVICE)
                    XmlScan.Event.CLOSE -> Unit
                }
            }
        }

        // The parts of a request a service gives a meaning to; any others an address has (map=, tk=) go along with every request.
        private val SERVICE_PARTS = setOf(
            "service", "request", "version", "layer", "layers", "style", "styles", "format", "tilematrixset", "tilematrix", "tilerow", "tilecol",
            "srs", "crs", "bbox", "width", "height", "transparent", "exceptions", "bgcolor", "updatesequence", "acceptversions", "sections",
        )

        internal fun split(url: String): Pair<String, List<Pair<String, String>>> {
            val bare = url.substringBefore('#')
            val query = bare.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map { it.substringBefore('=') to it.substringAfter('=', "") }
            return bare.substringBefore('?') to query
        }

        internal fun join(path: String, query: List<Pair<String, String>>): String = path + if (query.isEmpty()) "" else query.joinToString("&", prefix = "?") { (k, v) -> "$k=$v" }

        internal fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

        /** The picture format to ask for among those a layer has; null when it has none this app draws. */
        internal fun picture(formats: List<String>): String? {
            val drawn = formats.filter { f -> f.substringBefore(';').trim().lowercase().let { it in PICTURES || it.startsWith("image/png") } }
            return drawn.firstOrNull { it.equals("image/png", ignoreCase = true) } ?: drawn.firstOrNull { it.startsWith("image/png", ignoreCase = true) } ?: drawn.firstOrNull()
        }

        // "tiles" is what Tianditu calls its pictures; the last is ArcGIS's, one or the other as the tile needs.
        private val PICTURES = setOf("image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif", "tiles", "image/jpgpng")
    }

    /** What both kinds of service need: the address it was asked at, and how its own addresses are put right. */
    private abstract class Reading(val xml: XmlScan, val asked: String, val keys: List<String>) {
        private val extra = split(asked).second.filter { it.first.lowercase() !in SERVICE_PARTS }
        private val host = runCatching { URI(BRACES.replace(asked, "0")) }.getOrNull()

        /**
         * An address the server gives for its requests: servers behind another often give one that only holds inside
         * (localhost, 10.x), or http where they are asked by https. What the address asked had besides goes along.
         */
        fun put(href: String, own: List<Pair<String, String>> = emptyList()): String {
            val absolute = when {
                href.isBlank() -> asked.substringBefore('?')
                "://" in href -> href
                else -> runCatching { host?.resolve(href.replace("{", "%7B").replace("}", "%7D"))?.toString()?.replace("%7B", "{")?.replace("%7D", "}") }.getOrNull() ?: href
            }
            val (path, query) = split(absolute)
            val inside = Regex("""^[a-zA-Z]+://([^/:{}]+)(:\d+)?""").find(path)
            val said = inside?.groupValues?.get(1)?.lowercase().orEmpty()
            val here = host?.host?.lowercase().orEmpty()
            val fixed = when {
                inside == null -> path
                said != here && here.isNotEmpty() && isInside(said) && !isInside(here) -> asked.substringBefore("://") + "://" + host!!.rawAuthority + path.substring(inside.value.length)
                path.startsWith("http://", ignoreCase = true) && asked.startsWith("https://", ignoreCase = true) ->
                    // Asked by https, its port as asked when it is the same server.
                    "https://" + (if (said == here) host!!.rawAuthority else said + inside.groupValues[2].takeIf { it != ":80" }.orEmpty()) + path.substring(inside.value.length)
                else -> path
            }
            val names = (query + own).map { it.first.lowercase() }.toSet()
            val fresh = query.filter { q -> own.none { it.first.equals(q.first, ignoreCase = true) } }
            var whole = join(fixed, fresh + own + extra.filter { it.first.lowercase() !in names })
            for ((i, key) in keys.withIndex()) {
                val place = if (i == 0) "{key}" else "{key${i + 1}}"
                if (key.length >= SHORTEST_KEY) whole = whole.replace("=" + encode(key), "=$place").replace("=$key", "=$place")
            }
            return whole
        }

        private fun isInside(host: String) = host == "localhost" || '.' !in host || host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") ||
            Regex("""172\.(1[6-9]|2\d|3[01])\..*""").matches(host)

        /** Goes on to the end of the document, [on] told of each thing; a document cut short is no description. */
        fun walk(on: (XmlScan.Event) -> Unit) {
            while (true) {
                val event = xml.next()
                if (event == XmlScan.Event.END) break
                on(event)
                if (xml.path.isEmpty()) return
            }
            if (xml.path.isNotEmpty()) throw Unreadable(Wrong.BROKEN)
        }

        fun titleOf(said: String): String = said.ifBlank { host?.host.orEmpty() }

        companion object {
            private val BRACES = Regex("""\{[^}]*\}""")
            private const val SHORTEST_KEY = 6
        }
    }

    private class Wmts(xml: XmlScan, asked: String, keys: List<String>) : Reading(xml, asked, keys) {
        private class Found {
            var name = ""
            var title = ""
            var style: String? = null
            var styleHere = ""
            var styleDefault = false
            val formats = ArrayList<String>()
            val grids = ArrayList<String>()
            var rest: Pair<String, String>? = null
            var lower: List<Double>? = null
            var upper: List<Double>? = null
            val dimensions = LinkedHashMap<String, String>()
            var dimension = ""
            var ending = ""
        }

        private class Matrix {
            var id = ""
            var scale = Double.NaN
            var corner: List<Double>? = null
            var width = 256
            var height = 256
            var columns = 0
            var rows = 0
        }

        private class Set(var id: String = "", var crs: String = "", val levels: ArrayList<Matrix> = ArrayList())

        private var title = ""
        private var provider = ""
        private var kvp: String? = null
        private var getHref: String? = null
        private var getEncodings = ArrayList<String>()

        fun read(): MapService {
            val layers = ArrayList<Found>()
            val sets = HashMap<String, Set>()
            var layer: Found? = null
            var set: Set? = null
            var matrix: Matrix? = null
            var more = false
            var operation = ""
            walk { event ->
                val at = xml.path
                when (event) {
                    XmlScan.Event.OPEN -> when (xml.name) {
                        "Operation" -> operation = xml.attributes["name"].orEmpty()
                        "Get" -> if (operation == "GetTile") {
                            getHref = xml.attributes["href"]
                            getEncodings = ArrayList()
                        }
                        "Layer" -> if (at.size == 3) layer = Found()
                        "Style" -> layer?.let {
                            it.styleDefault = xml.attributes["isDefault"].toBoolean()
                            it.styleHere = ""
                        }
                        "ResourceURL" -> layer?.let { l ->
                            val format = xml.attributes["format"].orEmpty()
                            val template = xml.attributes["template"]
                            if (xml.attributes["resourceType"].equals("tile", ignoreCase = true) && template != null && picture(listOf(format)) != null) {
                                if (l.rest == null || format.equals("image/png", ignoreCase = true)) l.rest = format to template
                            }
                        }
                        "TileMatrixSet" -> if (at.size == 3) set = Set()
                        "TileMatrix" -> if (set != null && at.size == 4) matrix = Matrix()
                    }
                    XmlScan.Event.TEXT -> {
                        val text = xml.text
                        val here = at.lastOrNull()
                        val above = at.getOrNull(at.size - 2)
                        val l = layer
                        val m = matrix
                        val s = set
                        when {
                            m != null -> when (here) {
                                "Identifier" -> m.id = text
                                "ScaleDenominator" -> m.scale = text.toDoubleOrNull() ?: Double.NaN
                                "TopLeftCorner" -> m.corner = numbers(text)
                                "TileWidth" -> m.width = text.toIntOrNull() ?: 0
                                "TileHeight" -> m.height = text.toIntOrNull() ?: 0
                                "MatrixWidth" -> m.columns = text.toLongOrNull()?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0
                                "MatrixHeight" -> m.rows = text.toLongOrNull()?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0
                            }
                            s != null -> when (here) {
                                "Identifier" -> s.id = text
                                "SupportedCRS" -> s.crs = text
                            }
                            l != null -> when {
                                at.size == 4 && here == "Identifier" -> l.name = text
                                at.size == 4 && here == "Title" -> if (l.title.isEmpty()) l.title = text
                                at.size == 4 && here == "Format" -> l.formats.keep(text)
                                above == "Style" && here == "Identifier" -> l.styleHere = text
                                above == "TileMatrixSetLink" && here == "TileMatrixSet" -> l.grids.keep(text)
                                above == "WGS84BoundingBox" && here == "LowerCorner" -> l.lower = numbers(text)
                                above == "WGS84BoundingBox" && here == "UpperCorner" -> l.upper = numbers(text)
                                above == "Dimension" && here == "Identifier" -> l.dimension = text
                                above == "Dimension" && here == "Default" -> if (l.dimensions.size < MOST_WORDS) l.dimensions[l.dimension] = text
                            }
                            above == "ServiceIdentification" && here == "Title" -> title = text
                            here == "ProviderName" -> provider = text
                            here == "Value" && getHref != null -> getEncodings.keep(text)
                        }
                    }
                    XmlScan.Event.CLOSE -> when (xml.name) {
                        "Get" -> {
                            // The address for requests by name and value; one that says nothing of itself is taken for that too.
                            if (getHref != null && kvp == null && (getEncodings.isEmpty() || getEncodings.any { it.equals("KVP", ignoreCase = true) })) kvp = getHref
                            getHref = null
                        }
                        "Operation" -> operation = ""
                        "Style" -> layer?.let { if (it.style == null || it.styleDefault) it.style = it.styleHere }
                        "Layer" -> if (at.size == 2) layer?.let {
                            if (it.name.isNotEmpty()) if (layers.size < MOST_LAYERS) layers += it else more = true
                            layer = null
                        }
                        "TileMatrix" -> matrix?.let {
                            if (set!!.levels.size < MOST_LEVELS) set!!.levels += it
                            matrix = null
                        }
                        "TileMatrixSet" -> if (at.size == 2) set?.let {
                            if (sets.size < MOST_GRIDS) sets.putIfAbsent(it.id, it)
                            set = null
                        }
                    }
                    XmlScan.Event.END -> Unit
                }
            }
            if (layers.isEmpty()) throw Unreadable(Wrong.EMPTY)
            return MapService(titleOf(title), layers.map { offered(it, sets) }, more)
        }

        private fun offered(l: Found, sets: Map<String, Set>): Layer {
            val had = l.grids.mapNotNull(sets::get)
            val known = had.mapNotNull { s -> MapCrs.of(s.crs)?.let { s to it } }.filter { (s, _) -> s.levels.isNotEmpty() }
                // The map's own grid first, then longitude and latitude, then the zones.
                .sortedBy { (_, crs) -> if (crs == MapCrs.MERCATOR) 0 else if (crs.geographic) 1 else 2 }
            val format = picture(l.formats) ?: l.rest?.first
            val why = if (known.isEmpty()) Why.GRID else if (format == null) Why.FORMAT else null
            return Layer(l.name, l.title.ifEmpty { l.name }, emptyList(), provider.ifEmpty { titleOf(title) }, why, had.map { short(it.crs) }.distinct()) {
                known.firstNotNullOfOrNull { (s, crs) -> source(l, s, crs, format!!) }
            }
        }

        private fun source(l: Found, s: Set, crs: MapCrs, format: String): MapSource? {
            val bounds = bounds(l.lower, l.upper)
            val grid = TileGrid.of(crs, s.levels.mapNotNull { level(it, s, crs, bounds) })?.let(TileGrid::exact) ?: return null
            val usual = TileGrid.usual(grid)
            val z = usual?.let { encode(it.removeSuffix("{z}")) + "{z}" } ?: "{z}"
            val style = l.style.orEmpty()
            val rest = l.rest
            val base = kvp
            val url = if (base != null || rest == null) {
                put(
                    base.orEmpty(),
                    listOf(
                        "SERVICE" to "WMTS", "REQUEST" to "GetTile", "VERSION" to "1.0.0", "LAYER" to encode(l.name), "STYLE" to encode(style), "FORMAT" to encode(format),
                        "TILEMATRIXSET" to encode(s.id), "TILEMATRIX" to z, "TILEROW" to "{y}", "TILECOL" to "{x}",
                    ) + l.dimensions.map { (k, v) -> encode(k) to encode(v) },
                )
            } else {
                val given = mapOf("layer" to encode(l.name), "style" to encode(style), "tilematrixset" to encode(s.id), "tilematrix" to z, "tilerow" to "{y}", "tilecol" to "{x}") +
                    l.dimensions.map { (k, v) -> k.lowercase() to encode(v) }
                put(Regex("""\{([^}]+)\}""").replace(rest.second) { m -> given[m.groupValues[1].lowercase()] ?: m.value })
            }
            val zooms = if (usual != null) Regex("""\d+$""").let { n -> n.find(grid.levels.first().id)!!.value.toInt()..n.find(grid.levels.last().id)!!.value.toInt() } else grid.zooms
            return MapSource("", "", url, zooms.last.coerceIn(MapSource.ZOOMS), emptyList(), minZoom = zooms.first.coerceAtMost(22), grid = grid.takeIf { usual == null }, bounds = bounds)
                .takeIf { MapSource.problem(it.url, it.made) == null }
        }

        private fun level(m: Matrix, s: Set, crs: MapCrs, bounds: List<Double>?): TileGrid.Level? {
            val corner = m.corner?.takeIf { it.size == 2 } ?: return null
            val pixel = m.scale * 0.00028 / crs.metresPerUnit
            fun at(left: Double, top: Double) = TileGrid.Level(m.id, pixel, left, top, m.width, m.height, m.columns, m.rows)
            val east = at(corner[0], corner[1])
            val north = at(corner[1], corner[0])
            // Which comes first depends on the system's own order, on how its name is written, and on the server getting either
            // wrong. The one that has the layer in it is right; when both do or neither, the system's order is.
            val declared = if (crs.northFirst && !s.crs.contains("CRS84")) north else east
            val other = if (declared === north) east else north
            return if (!holds(declared, crs, bounds) && holds(other, crs, bounds)) other else declared
        }

        private fun holds(l: TileGrid.Level, crs: MapCrs, bounds: List<Double>?): Boolean {
            val (longitude, latitude) = if (bounds != null) (bounds[0] + bounds[2]) / 2 to (bounds[1] + bounds[3]) / 2 else (crs.meridian ?: 105.0) to 35.0
            val at = DoubleArray(2).also { crs.of(longitude, latitude.coerceIn(-85.0, 85.0), it) }
            return at[0] in l.left..l.left + l.pixel * l.width * l.columns && at[1] in l.top - l.pixel * l.height * l.rows..l.top
        }

        private fun numbers(text: String): List<Double>? = text.split(Regex("""[\s,]+""")).filter { it.isNotEmpty() }.map { it.toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null }
    }

    private class Wms(xml: XmlScan, asked: String, keys: List<String>) : Reading(xml, asked, keys) {
        private class Found(val above: Found?) {
            var name = ""
            var title = ""
            val crs: LinkedHashMap<String, MapCrs> = LinkedHashMap<String, MapCrs>().apply { above?.let { putAll(it.crs) } }
            val others = LinkedHashSet<String>()
            var box: List<Double>? = above?.box
            var credit: String = above?.credit.orEmpty()
            val sides = DoubleArray(4) { Double.NaN }
        }

        private var title = ""
        private var organization = ""
        private val formats = ArrayList<String>()
        private var href = ""

        fun read(): MapService {
            val version = xml.attributes["version"].orEmpty()
            val newer = version.startsWith("1.3")
            val layers = ArrayList<Layer>()
            var layer: Found? = null
            var more = false
            var request = ""
            walk { event ->
                val at = xml.path
                when (event) {
                    XmlScan.Event.OPEN -> when (xml.name) {
                        "GetMap", "Map" -> if (at.getOrNull(at.size - 2) == "Request") request = "GetMap"
                        "OnlineResource" -> if (request == "GetMap" && href.isEmpty()) href = xml.attributes["href"].orEmpty()
                        "Layer" -> layer = Found(layer)
                        "LatLonBoundingBox" -> layer?.box = listOf("minx", "miny", "maxx", "maxy").mapNotNull { xml.attributes[it]?.toDoubleOrNull() }.takeIf { it.size == 4 } ?: layer?.box
                    }
                    XmlScan.Event.TEXT -> {
                        val text = xml.text
                        val here = at.lastOrNull()
                        val above = at.getOrNull(at.size - 2)
                        val l = layer
                        when {
                            l == null -> when {
                                above == "Service" && here == "Title" -> title = text
                                here == "ContactOrganization" -> organization = text
                                request == "GetMap" && here == "Format" -> formats.keep(text)
                            }
                            above == "Layer" -> when (here) {
                                "Name" -> l.name = text
                                "Title" -> l.title = text
                                // Old servers put them all in one, spaces between.
                                "CRS", "SRS" -> for (one in text.split(Regex("""\s+"""))) {
                                    val crs = MapCrs.of(one)
                                    if (crs != null) l.crs.putIfAbsent(if (crs == MapCrs.MERCATOR) "mercator" else crs.code, crs).also { if (it == null && crs == MapCrs.MERCATOR) l.crsName = one }
                                    else if (l.others.size < 5) l.others += one
                                }
                            }
                            above == "Attribution" && here == "Title" -> l.credit = text
                            above == "EX_GeographicBoundingBox" -> {
                                val side = listOf("westBoundLongitude", "southBoundLatitude", "eastBoundLongitude", "northBoundLatitude").indexOf(here)
                                if (side >= 0) l.sides[side] = text.toDoubleOrNull() ?: Double.NaN
                                if (l.sides.all(Double::isFinite)) l.box = l.sides.toList()
                            }
                        }
                    }
                    XmlScan.Event.CLOSE -> when (xml.name) {
                        "GetMap", "Map" -> request = ""
                        "Layer" -> layer?.let { l ->
                            if (l.name.isNotEmpty()) if (layers.size < MOST_LAYERS) layers += offered(l, newer) else more = true
                            layer = l.above
                        }
                    }
                    XmlScan.Event.END -> Unit
                }
            }
            if (layers.isEmpty()) throw Unreadable(Wrong.EMPTY)
            return MapService(titleOf(title), layers, more)
        }

        // Every layer above has its own name for Web Mercator (900913 for old servers): the one it is asked by.
        private var Found.crsName: String
            get() = mercators[this] ?: above?.crsName ?: "EPSG:3857"
            set(value) {
                mercators[this] = value
            }
        private val mercators = java.util.IdentityHashMap<Found, String>()

        private fun offered(l: Found, newer: Boolean): Layer {
            val format = picture(formats.ifEmpty { listOf("image/png") })
            // The map's own system, then longitude and latitude, then the zone whose meridian is nearest the layer's middle.
            val middle = l.box?.let { (it[0] + it[2]) / 2 } ?: 105.0
            val crs = l.crs.values.minWithOrNull(compareBy({ if (it == MapCrs.MERCATOR) 0 else if (it.geographic) 1 else 2 }, { it.meridian?.let { m -> Math.abs(m - middle) } ?: 0.0 }))
            val why = if (crs == null) Why.GRID else if (format == null) Why.FORMAT else null
            val groups = generateSequence(l.above) { it.above }.map { it.title }.filter { it.isNotEmpty() }.toList().reversed()
            val credit = l.credit.ifEmpty { organization }.ifEmpty { titleOf(title) }
            val said = generateSequence(l) { it.above }.flatMap { it.others }.distinct().take(5).toList()
            val mercator = l.crsName
            val (name, box) = l.name to l.box
            return Layer(name, l.title.ifEmpty { name }, groups, credit, why, if (crs == null) said else listOf(crs.code)) {
                val direct = crs == MapCrs.MERCATOR
                val url = put(
                    href,
                    listOf(
                        "SERVICE" to "WMS", "VERSION" to if (newer) "1.3.0" else "1.1.1", "REQUEST" to "GetMap", "LAYERS" to encode(name), "STYLES" to "", "FORMAT" to encode(format!!),
                        (if (newer) "CRS" else "SRS") to if (direct) mercator else crs!!.code, "WIDTH" to if (direct) "256" else "{width}", "HEIGHT" to if (direct) "256" else "{height}",
                        "BBOX" to if (direct) "{bbox-epsg-3857}" else "{bbox}",
                    ) + if (format.contains("png", ignoreCase = true) || format.contains("gif", ignoreCase = true)) listOf("TRANSPARENT" to "TRUE") else emptyList(),
                )
                MapSource(
                    "", "", url, 22, emptyList(), crs = crs.takeIf { !direct }, northFirst = !direct && newer && crs!!.northFirst,
                    bounds = box?.let { bounds(listOf(it[0], it[1]), listOf(it[2], it[3])) },
                ).takeIf { MapSource.problem(it.url, it.made) == null }
            }
        }
    }
}

/** West, south, east, north in degrees; null when they are no box on Earth. */
internal fun bounds(lower: List<Double>?, upper: List<Double>?): List<Double>? {
    if (lower?.size != 2 || upper?.size != 2) return null
    val box = listOf(lower[0].coerceIn(-180.0, 180.0), lower[1].coerceIn(-90.0, 90.0), upper[0].coerceIn(-180.0, 180.0), upper[1].coerceIn(-90.0, 90.0))
    return box.takeIf { it.all(Double::isFinite) && it[0] < it[2] && it[1] < it[3] }
}

/** A system's name as people know it: EPSG:2383 for urn:ogc:def:crs:EPSG::2383. */
internal fun short(crs: String): String = Regex("""EPSG.*?[:/#](\d+)$""", RegexOption.IGNORE_CASE).find(crs)?.let { "EPSG:${it.groupValues[1]}" } ?: crs.take(40)
