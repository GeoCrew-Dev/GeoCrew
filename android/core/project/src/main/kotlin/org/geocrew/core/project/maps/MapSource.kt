package org.geocrew.core.project.maps

import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** Who a map is by, as shown on it: [text], and the page a tap on it opens, if any. */
data class Credit(val text: String, val link: String? = null)

/**
 * A map service the user added (ADR 0015): Web Mercator tiles from [url], which
 * has {z}, {x} and {y} (or {-y}, rows counted from the south) where a tile's
 * numbers go, {s} for servers a, b and c, and {key} where the user's key goes
 * ({key2} where a second one does); or, for a WMS server, {bbox-epsg-3857}
 * where a tile's corners do. The keys themselves are never here: [keyName] says
 * under which name they are kept. [provider] is the service it is a preset of.
 */
data class MapSource(
    val id: String,
    val name: String,
    val url: String,
    val maxZoom: Int,
    val credit: List<Credit>,
    val minZoom: Int = 0,
    /** How big a tile is drawn, in the map's own pixels: at 512 a tile covers what four of 256 do. */
    val tileSize: Int = 256,
    val provider: String? = null,
    /** The grid its tiles are cut by when it is not the map's own; {z} in [url] is then a level's name. This app draws the map's tiles from them. */
    val grid: TileGrid? = null,
    /** For a server that draws a picture of any box: the system it is asked in when it does not have the map's own; [url] has {bbox}, {width} and {height}. */
    val crs: MapCrs? = null,
    /** Whether north comes before east in {bbox}. */
    val northFirst: Boolean = false,
    /** Where it has anything: west, south, east, north in degrees; null when nobody said. */
    val bounds: List<Double>? = null,
    /**
     * For a map in a file on the phone: where the file is, from the GeoCrew folder when it is inside. It has no [url]; what it
     * holds is read from it each time, but for [raster].
     */
    val file: String? = null,
    /** Which table of tiles, for a GeoPackage. */
    val table: String? = null,
    /** What the probe made of a raster (GeoTIFF): how it is drawn depends on its bands. */
    val raster: JsonObject? = null,
    /** Whether what it shows is where GCJ-02 has it, some hundred metres off ([Gcj02]), as the user said: what is drawn over it goes with it. */
    val shifted: Boolean = false,
) {
    /** Whether this app makes the map's tiles from what the service gives, rather than showing its tiles as they are. */
    val made: Boolean get() = grid != null || crs != null

    /** What the project's setting for its basemap says when it is this one. */
    val kind: String get() = PREFIX + id

    /** The name its keys are kept under: all maps of one provider share the user's key there. */
    val keyName: String get() = provider ?: id

    /** Whether it needs a key to show. */
    val keyed: Boolean get() = KEY_PLACE.containsMatchIn(url)

    /** The credit in one line. */
    val creditText: String get() = credit.joinToString(" ") { it.text }

    /** Whether rows are counted from the south, as TMS services have it. */
    val fromSouth: Boolean get() = "{-y}" in url

    /** The addresses as MapLibre takes them, with [keys] in their places. */
    fun tiles(keys: List<String> = emptyList()): List<String> {
        val whole = fill(url.replace("{-y}", "{y}"), keys)
        return if ("{s}" in whole) listOf("a", "b", "c").map { whole.replace("{s}", it) } else listOf(whole)
    }

    /** The address of the service's own tile in [column] and [row] of [level] of its [grid]. */
    fun tile(level: TileGrid.Level, column: Int, row: Int, keys: List<String> = emptyList()): String =
        tiles(keys).let { it[(column + row) % it.size] }.replace("{z}", MapService.encode(level.id)).replace("{x}", column.toString()).replace("{y}", row.toString())

    /** The address of the picture of [box] in [crs], [width] by [height] pixels. */
    fun picture(box: Warp.Box, width: Int, height: Int, keys: List<String> = emptyList()): String {
        val corners = if (northFirst) listOf(box.south, box.west, box.north, box.east) else listOf(box.west, box.south, box.east, box.north)
        return tiles(keys).first().replace("{bbox}", corners.joinToString(",") { BigDecimal(it).setScale(9, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString() })
            .replace("{width}", width.toString()).replace("{height}", height.toString())
    }

    fun json(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("url", url)
        put("max_zoom", maxZoom)
        if (credit.any { it.link != null }) {
            put("credit", JsonArray(credit.map { c -> buildJsonObject { put("text", c.text); c.link?.let { put("link", it) } } }))
        } else {
            put("credit", creditText)
        }
        if (minZoom != 0) put("min_zoom", minZoom)
        if (tileSize != 256) put("tile_size", tileSize)
        provider?.let { put("provider", it) }
        grid?.let { put("grid", it.json()) }
        crs?.let { put("crs", it.code) }
        if (northFirst) put("north_first", true)
        bounds?.let { put("bounds", JsonArray(it.map(::JsonPrimitive))) }
        file?.let { put("file", it) }
        table?.let { put("table", it) }
        raster?.let { put("raster", it) }
        if (shifted) put("gcj02", true)
    }

    /** What may be wrong with an address: one thing at a time, the one to put right first. */
    enum class Problem { NOT_HTTPS, OTHER_PLACES, NO_PLACES, NO_SERVER }

    companion object {
        const val PREFIX = "own:"
        val ZOOMS = 1..22
        const val USUAL_ZOOM = 18

        /** [typed] with its places as this app writes them: {z} for ${z} and {Z}, no space round it. */
        fun tidy(typed: String): String = Regex("""\$?\{(-?[A-Za-z]+[0-9]?)\}""").replace(typed.trim()) { "{" + it.groupValues[1].lowercase() + "}" }

        /** [url] with [keys] in the places for them. */
        fun fill(url: String, keys: List<String>): String = KEY_PLACE.replace(url) { m ->
            MapService.encode(keys.getOrNull(m.groupValues[1].ifEmpty { "1" }.toInt() - 1).orEmpty())
        }

        /** What is wrong with the address [url] ([tidy]); null when it will do. One of a map this app makes the tiles of ([made]) may ask for a box. */
        fun problem(url: String, made: Boolean = false): Problem? {
            // Android lets no app send what is not encrypted unless it asks to; this one does not.
            if (!url.startsWith("https://", ignoreCase = true)) return Problem.NOT_HTTPS
            val places = Regex("""\{([^}]*)\}""").findAll(url).map { it.groupValues[1] }.toList()
            if (made && places.toSet().containsAll(MADE_PLACES) && places.all { it in MADE_PLACES || it.startsWith("key") }) return if (hasServer(url)) null else Problem.NO_SERVER
            if (places.any { it !in PLACES }) return Problem.OTHER_PLACES
            if (BBOX !in places && ("z" !in places || "x" !in places || ("y" !in places && "-y" !in places))) return Problem.NO_PLACES
            return if (hasServer(url)) null else Problem.NO_SERVER
        }

        internal fun hasServer(url: String): Boolean = !runCatching { URI(Regex("""\{[^}]*\}""").replace(url, "0")).host }.getOrNull().isNullOrBlank()

        /** How many keys [url] has a place for. */
        fun keyPlaces(url: String): Int = KEY_PLACE.findAll(url).maxOfOrNull { it.groupValues[1].ifEmpty { "1" }.toInt() } ?: 0

        /**
         * [url] with the keys written into it taken out, {key} and {key2} in their places (after those it has already), and
         * those keys. A key is the value of a part of the query that services name so (key, tk, access_token, ...).
         */
        fun liftKeys(url: String): Pair<String, List<String>> {
            val keys = ArrayList<String>()
            val had = keyPlaces(url)
            val lifted = KEY_VALUE.replace(url) { m ->
                val value = m.groupValues[3]
                if (value.isEmpty() || value.startsWith("{")) return@replace m.value
                val key = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
                var at = keys.indexOf(key)
                if (at < 0) {
                    if (had + keys.size == MAX_KEYS) return@replace m.value
                    keys += key
                    at = keys.lastIndex
                }
                m.groupValues[1] + m.groupValues[2] + "=" + if (had + at == 0) "{key}" else "{key${had + at + 1}}"
            }
            return lifted to keys
        }

        /** The map written in [e]; null when it is not whole. */
        fun read(e: JsonElement?): MapSource? {
            val o = e as? JsonObject ?: return null
            fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
            val grid = o["grid"]?.let { TileGrid.read(it) ?: return null }
            val crs = text("crs")?.let { MapCrs.of(it) ?: return null }
            val file = text("file")?.takeIf { it.isNotBlank() }
            val url = if (file != null) "" else text("url")?.takeIf { problem(it, crs != null) == null } ?: return null
            val max = text("max_zoom")?.toIntOrNull()?.takeIf { it in ZOOMS } ?: USUAL_ZOOM
            return MapSource(
                id = text("id")?.takeIf { it.isNotBlank() } ?: return null,
                name = text("name").orEmpty(),
                url = url,
                maxZoom = max,
                credit = when (val c = o["credit"]) {
                    is JsonArray -> c.mapNotNull { one ->
                        val part = one as? JsonObject ?: return@mapNotNull null
                        val words = (part["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        Credit(words, (part["link"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("https://", ignoreCase = true) })
                    }
                    else -> text("credit")?.takeIf { it.isNotBlank() }?.let { listOf(Credit(it)) }.orEmpty()
                },
                minZoom = text("min_zoom")?.toIntOrNull()?.takeIf { it in 0..max } ?: 0,
                tileSize = text("tile_size")?.toIntOrNull()?.takeIf { it == 256 || it == 512 } ?: 256,
                // The key of a provider goes to that provider only, whatever a file says.
                provider = text("provider")?.takeIf { it == MapTiler.ID && url.startsWith(MapTiler.TILES, ignoreCase = true) },
                grid = grid,
                crs = crs,
                northFirst = text("north_first") == "true",
                bounds = (o["bounds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 }?.let { bounds(it.take(2), it.drop(2)) },
                file = file,
                table = text("table"),
                raster = o["raster"] as? JsonObject,
                shifted = text("gcj02") == "true",
            )
        }

        /** The maps in [text]; one that is not whole is left out, and the others stay. */
        fun list(text: String): List<MapSource> = (Json.parseToJsonElement(text) as? JsonArray).orEmpty().mapNotNull(::read)

        fun text(maps: List<MapSource>): String = JsonArray(maps.map { it.json() }).toString()

        /** The most keys one address takes. */
        private const val MAX_KEYS = 9

        /** Where MapLibre writes a tile's corners in Web Mercator metres, as WMS servers ask for a picture. */
        private const val BBOX = "bbox-epsg-3857"
        private val MADE_PLACES = setOf("bbox", "width", "height")
        private val KEY_PLACE = Regex("""\{key([2-9]?)\}""")
        private val PLACES = setOf("z", "x", "y", "-y", "s", BBOX, "key") + (2..MAX_KEYS).map { "key$it" }
        private val KEY_VALUE = Regex(
            """([?&])((?:api|app|auth|access|subscription|secret|my|u|user|client|map|service|licen[cs]e)?[-_]?(?:key|token|secret|signature|password|code|licen[cs]e|ticket)|tk|ak|sk|sig|sn|appid|pwd)=([^&#\s]*)""",
            RegexOption.IGNORE_CASE,
        )
    }
}
