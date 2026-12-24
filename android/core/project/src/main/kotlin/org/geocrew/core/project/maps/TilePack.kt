package org.geocrew.core.project.maps

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A file of map tiles on the phone, read where it is (ADR 0015): MBTiles,
 * PMTiles, or a table of tiles in a GeoPackage. Its tiles are read as they are
 * asked for, from any thread; the file is never written to.
 */
interface TilePack : Closeable {
    val about: About

    /** The tile in [column] and [row] (from the north) of level [z] of its own grid, not compressed any more; null when it has none there. */
    fun tile(z: Int, column: Int, row: Int): ByteArray?

    /** What a pack says of itself. */
    data class About(
        val name: String,
        /** Whether its tiles are shapes (vector tiles), to be drawn in a style, rather than pictures. */
        val vector: Boolean,
        val minZoom: Int,
        val maxZoom: Int,
        val bounds: List<Double>?,
        val credit: List<Credit>,
        /** The grid its tiles are cut by when it is not the map's own; its levels are named by their numbers. */
        val grid: TileGrid? = null,
        /** The names of the layers in its vector tiles, when it says. */
        val layers: List<String> = emptyList(),
        /** How many pixels a tile is drawn on the map. */
        val tileSize: Int = 256,
    )

    /** Why a file cannot be used. */
    enum class Wrong {
        /** It is damaged, cut short, or something else with this name. */
        DAMAGED,

        /** It has no tiles (a GeoPackage of features only, an empty pack). */
        NO_TILES,

        /** Its tiles are of a kind this app does not draw (terrain meshes, AVIF, a compression it does not know). */
        KIND,

        /** Cut by a grid in a system this app cannot turn into the map's. */
        GRID,
    }

    class Unusable(val wrong: Wrong, what: String) : IOException(what)

    companion object {
        /** The most a tile or a list of tiles may come to once expanded, in bytes: a small file made to expand without end stops there. */
        internal const val MOST_BYTES = 64 * 1024 * 1024

        internal fun gunzip(bytes: ByteArray): ByteArray = expand(GZIPInputStream(ByteArrayInputStream(bytes)))

        private fun expand(from: InputStream): ByteArray = from.use { s ->
            val out = s.readUpTo(MOST_BYTES + 1)
            if (out.size > MOST_BYTES) throw IOException("a tile is too big")
            out
        }

        /** A vector tile as written, plain whichever way it was compressed. */
        internal fun plain(bytes: ByteArray): ByteArray = when {
            bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte() -> gunzip(bytes)
            bytes.size > 2 && bytes[0] == 0x78.toByte() && (bytes[1] == 0x9c.toByte() || bytes[1] == 0x01.toByte() || bytes[1] == 0xda.toByte()) -> expand(InflaterInputStream(ByteArrayInputStream(bytes)))
            else -> bytes
        }

        /** The names in a "vector_layers" list. */
        internal fun layerNames(o: JsonObject?): List<String> =
            (o?.get("vector_layers") as? JsonArray).orEmpty().mapNotNull { (((it as? JsonObject)?.get("id")) as? JsonPrimitive)?.contentOrNull }.distinct()
    }
}

/** The questions a pack in an SQLite file asks of it. */
interface TileSql : Closeable {
    /** The rows [sql] gives with [args] in the places of its question marks, each value a Long, Double, String, ByteArray or null. */
    fun rows(sql: String, vararg args: Any): List<List<Any?>>
}

private fun TileSql.has(vararg tables: String): Boolean = tables.all { t -> rows("SELECT 1 FROM sqlite_master WHERE type IN ('table', 'view') AND lower(name) = '$t'").isNotEmpty() }

private fun number(value: Any?): Double? = when (value) {
    is Number -> value.toDouble()
    is String -> value.trim().toDoubleOrNull()
    else -> null
}?.takeIf { it.isFinite() }

private fun isPicture(b: ByteArray): Boolean = b.size > 12 && (
    (b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()) || (b[0] == 0xff.toByte() && b[1] == 0xd8.toByte()) || (b[0] == 'R'.code.toByte() && b[8] == 'W'.code.toByte()) || (b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte())
    )

/** An MBTiles file: Web Mercator tiles, its rows counted from the south. */
class MbTiles(private val sql: TileSql, fallback: String) : TilePack {
    override val about: TilePack.About

    init {
        if (!sql.has("tiles")) throw TilePack.Unusable(TilePack.Wrong.NO_TILES, "there is no table of tiles")
        val said = HashMap<String, String>()
        if (sql.has("metadata")) for (row in sql.rows("SELECT name, value FROM metadata")) if (row[0] != null && row[1] != null) said[row[0].toString().lowercase()] = row[1].toString()
        val first = sql.rows("SELECT tile_data, zoom_level FROM tiles LIMIT 1").firstOrNull()?.get(0) as? ByteArray ?: throw TilePack.Unusable(TilePack.Wrong.NO_TILES, "it has no tiles")
        val vector = !isPicture(first)
        // What says pbf holds shapes; what says nothing is told by its first tile. Anything else is no map.
        if (vector && said["format"]?.lowercase() !in setOf(null, "", "pbf", "mvt", "application/x-protobuf", "application/vnd.mapbox-vector-tile")) {
            throw TilePack.Unusable(TilePack.Wrong.KIND, "its tiles are ${said["format"]}")
        }
        // The levels there are: many files say others than they have, and MapLibre asks for none past the last it is told.
        // Asked for one at a time, SQLite looks each up at one end of the index; both at once, it goes through all of it.
        val levels = listOf("MIN", "MAX").map { number(sql.rows("SELECT $it(zoom_level) FROM tiles").first()[0])?.toInt() }
        val json = said["json"]?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() as? JsonObject }
        val box = said["bounds"]?.split(',')?.map { it.trim().toDoubleOrNull() }?.takeIf { it.size == 4 && it.all { n -> n != null } }?.map { it!! }
        about = TilePack.About(
            name = said["name"]?.takeIf { it.isNotBlank() } ?: fallback,
            vector = vector,
            minZoom = (levels[0] ?: 0).coerceIn(0, 22),
            maxZoom = (levels[1] ?: 0).coerceIn(0, 22),
            bounds = box?.let { bounds(it.take(2), it.drop(2)) },
            credit = TileJson.credits(said["attribution"].orEmpty()),
            layers = TilePack.layerNames(json),
            tileSize = if (vector) 512 else 256,
        )
    }

    override fun tile(z: Int, column: Int, row: Int): ByteArray? {
        if (z !in 0..30) return null
        val bytes = sql.rows("SELECT tile_data FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?", z, column, (1 shl z) - 1 - row).firstOrNull()?.get(0) as? ByteArray ?: return null
        return if (about.vector) TilePack.plain(bytes) else bytes
    }

    override fun close() = sql.close()
}

/** One table of tiles of a GeoPackage: pictures, cut by a grid of its own. */
class GpkgTiles(private val sql: TileSql, private val table: String) : TilePack {
    override val about: TilePack.About
    private val quoted = "\"" + table.replace("\"", "\"\"") + "\""

    init {
        val content = sql.rows("SELECT identifier, min_x, min_y, max_x, max_y, srs_id FROM gpkg_contents WHERE table_name = ?", table).firstOrNull()
            ?: throw TilePack.Unusable(TilePack.Wrong.NO_TILES, "there is no $table")
        val set = sql.rows("SELECT srs_id, min_x, min_y, max_x, max_y FROM gpkg_tile_matrix_set WHERE table_name = ?", table).firstOrNull()
            ?: throw TilePack.Unusable(TilePack.Wrong.DAMAGED, "$table has no grid")
        val (left, top) = (number(set[1]) ?: Double.NaN) to (number(set[4]) ?: Double.NaN)
        val levels = sql.rows("SELECT zoom_level, matrix_width, matrix_height, tile_width, tile_height, pixel_x_size, pixel_y_size FROM gpkg_tile_matrix WHERE table_name = ?", table).mapNotNull { r ->
            val n = r.map { number(it) ?: return@mapNotNull null }
            // Only pixels as wide as high are drawn; none others are made by the tools people use.
            if (kotlin.math.abs(n[5] / n[6] - 1) > 1e-6) return@mapNotNull null
            TileGrid.Level(n[0].toInt().toString(), n[5], left, top, n[3].toInt(), n[4].toInt(), n[1].toInt(), n[2].toInt())
        }
        val first = sql.rows("SELECT tile_data FROM $quoted LIMIT 1").firstOrNull()?.get(0) as? ByteArray ?: throw TilePack.Unusable(TilePack.Wrong.NO_TILES, "$table has no tiles")
        if (!isPicture(first)) throw TilePack.Unusable(TilePack.Wrong.KIND, "its tiles are no pictures")
        val srs = sql.rows("SELECT organization, organization_coordsys_id FROM gpkg_spatial_ref_sys WHERE srs_id = ?", set[0] ?: 0L).firstOrNull()
        val crs = srs?.let { MapCrs.of("${it[0]}:${number(it[1])?.toInt()}") } ?: throw TilePack.Unusable(TilePack.Wrong.GRID, "${srs?.get(0)}:${srs?.get(1)}")
        // Only the levels that have tiles: tables are often made for more.
        val used = sql.rows("SELECT DISTINCT zoom_level FROM $quoted").mapNotNull { number(it[0])?.toInt()?.toString() }.toSet()
        val grid = TileGrid.of(crs, levels.filter { it.id in used }) ?: throw TilePack.Unusable(TilePack.Wrong.DAMAGED, "$table's grid makes no sense")
        val usual = TileGrid.usual(grid) == "{z}"
        val zooms = if (usual) grid.levels.first().id.toInt()..grid.levels.last().id.toInt() else grid.zooms
        about = TilePack.About(
            name = (content[0] as? String)?.takeIf { it.isNotBlank() } ?: table,
            vector = false, minZoom = zooms.first, maxZoom = zooms.last,
            bounds = extent(crs, content.drop(1).take(4).map(::number)),
            credit = emptyList(),
            grid = grid.takeIf { !usual },
        )
    }

    // Its extent in degrees, when it is said in degrees or in the map's own system; a zone's is worked out by nobody here, and not needed.
    private fun extent(crs: MapCrs, box: List<Double?>): List<Double>? {
        val (w, s, e, n) = box.map { it ?: return null }
        return when {
            crs.geographic -> bounds(listOf(w, s), listOf(e, n))
            crs == MapCrs.MERCATOR -> bounds(listOf(MapCrs.longitude(w), MapCrs.latitude(s)), listOf(MapCrs.longitude(e), MapCrs.latitude(n)))
            else -> null
        }
    }

    override fun tile(z: Int, column: Int, row: Int): ByteArray? =
        sql.rows("SELECT tile_data FROM $quoted WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?", z, column, row).firstOrNull()?.get(0) as? ByteArray

    override fun close() = sql.close()

    companion object {
        /** The tables of tiles in a GeoPackage, by the names people gave them. */
        fun tables(sql: TileSql): List<Pair<String, String>> {
            if (!sql.has("gpkg_contents", "gpkg_tile_matrix_set", "gpkg_tile_matrix")) return emptyList()
            return sql.rows("SELECT table_name, identifier FROM gpkg_contents WHERE lower(data_type) = 'tiles' ORDER BY rowid").mapNotNull { r ->
                val table = r[0] as? String ?: return@mapNotNull null
                table to ((r[1] as? String)?.takeIf { it.isNotBlank() } ?: table)
            }
        }
    }
}

