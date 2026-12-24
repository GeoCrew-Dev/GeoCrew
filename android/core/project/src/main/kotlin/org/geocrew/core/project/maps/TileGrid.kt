package org.geocrew.core.project.maps

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** The grid a service cuts its tiles by (a WMTS tile matrix set): in which system, and its [levels], coarsest first. */
data class TileGrid(val crs: MapCrs, val levels: List<Level>) {
    /** One level: the service's name for it, how many units of the system a pixel is, its top left corner, and how many tiles of what size it has. */
    data class Level(val id: String, val pixel: Double, val left: Double, val top: Double, val width: Int, val height: Int, val columns: Int, val rows: Int)

    /** The address among [tiles] ({z}, {x} and {y}, or {bbox-epsg-3857}) of this level's tile in [column] and [row]; [fromSouth]: rows are counted from there. */
    fun address(level: Level, tiles: List<String>, column: Int, row: Int, fromSouth: Boolean): String = tiles[(column + row) % tiles.size]
        .replace("{z}", level.id).replace("{x}", column.toString()).replace("{y}", (if (fromSouth) level.rows - 1 - row else row).toString())
        .replace("{bbox-epsg-3857}", listOf(column, row + 1, column + 1, row).withIndex().joinToString(",") { (i, n) ->
            val at = if (i % 2 == 0) level.left + n * level.width * level.pixel else level.top - n * level.height * level.pixel
            BigDecimal(at).setScale(6, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
        })

    /** Tiles of [level] from column [left] to [right] and row [top] to [bottom], all inclusive. */
    data class Block(val level: Level, val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** The map's zooms it has something for: from about its coarsest level to its finest, which is stretched further in. */
    val zooms: IntRange
        get() {
            fun zoom(level: Level) = ln(2 * PI * MapCrs.RADIUS / 256 / (level.pixel * crs.metresPerUnit)) / ln(2.0)
            val least = floor(zoom(levels.first()) + 0.01).toInt().coerceIn(0, 22)
            // A coarser system than Web Mercator away from the equator: one level more is what its pixels hold there.
            return least..ceil(zoom(levels.last()) - 0.01).toInt().coerceIn(max(least, 1), 22)
        }

    /**
     * Which tiles cover the map's tile [warp] stands for: of the coarsest level as sharp as the map there, or of the
     * finest there is; null when it has none there, or only so many small ones that nothing would be seen of them.
     */
    fun covering(warp: Warp): Block? {
        val box = warp.box ?: return null
        val sharp = levels.firstOrNull { it.pixel <= warp.pixel * SQRT2 } ?: levels.last()
        for (level in listOf(sharp) + levels.takeWhile { it != sharp }.reversed()) {
            fun column(x: Double) = floor((x - level.left) / (level.pixel * level.width))
            fun row(y: Double) = floor((level.top - y) / (level.pixel * level.height))
            // A hair inside the edges, so that a tile's own corner does not call in the next one.
            val hair = level.pixel / 100
            val left = max(0.0, column(box.west + hair))
            val right = min(level.columns - 1.0, column(box.east - hair))
            val top = max(0.0, row(box.north - hair))
            val bottom = min(level.rows - 1.0, row(box.south + hair))
            if (left > right || top > bottom) return null
            if ((right - left + 1) * (bottom - top + 1) <= MOST_TILES) return Block(level, left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
        }
        return null
    }

    fun json(): JsonObject = buildJsonObject {
        put("crs", crs.code)
        put("levels", JsonArray(levels.map { l -> JsonArray(listOf(JsonPrimitive(l.id)) + listOf(l.pixel, l.left, l.top, l.width, l.height, l.columns, l.rows).map(::JsonPrimitive)) }))
    }

    companion object {
        private val SQRT2 = sqrt(2.0)

        /** The most of a service's tiles one tile of the map is made from. */
        const val MOST_TILES = 16

        private const val MOST_LEVELS = 60

        /** The map's own grid at [zoom], its tiles [size] pixels a side. */
        fun world(zoom: Int, size: Int): TileGrid {
            val half = PI * MapCrs.RADIUS
            return TileGrid(MapCrs.MERCATOR, listOf(Level(zoom.toString(), 2 * half / size / (1L shl zoom), -half, half, size, size, 1 shl zoom, 1 shl zoom)))
        }

        /** The pixel size of Web Mercator's zoom 0, in metres. */
        const val WORLD_PIXEL = 2 * PI * MapCrs.RADIUS / 256

        /** A grid of [levels] in any order; null when none of them makes sense. */
        fun of(crs: MapCrs, levels: List<Level>): TileGrid? = levels.filter { l ->
            l.pixel.isFinite() && l.pixel > 0 && l.left.isFinite() && l.top.isFinite() && l.width in 1..4096 && l.height in 1..4096 && l.columns > 0 && l.rows > 0
        }.sortedByDescending { it.pixel }.take(MOST_LEVELS).takeIf { it.isNotEmpty() }?.let { TileGrid(crs, it) }

        fun read(e: JsonElement?): TileGrid? {
            val o = e as? JsonObject ?: return null
            val crs = (o["crs"] as? JsonPrimitive)?.contentOrNull?.let(MapCrs::of) ?: return null
            val levels = (o["levels"] as? JsonArray).orEmpty().map { l ->
                val parts = (l as? JsonArray)?.takeIf { it.size == 8 } ?: return null
                val n = parts.drop(1).map { (it as? JsonPrimitive)?.doubleOrNull ?: return null }
                Level((parts[0] as? JsonPrimitive)?.contentOrNull ?: return null, n[0], n[1], n[2], n[3].toInt(), n[4].toInt(), n[5].toInt(), n[6].toInt())
            }
            return of(crs, levels)
        }

        /**
         * [grid] with its pixels as large as they are. WMTS has a pixel be 0.28 mm where it says a level's scale, but some
         * services (Tianditu for one) reckon 96 to the inch: taken by the book their tiles would come out 6 % too big. A grid
         * whose levels halve the whole world only when read so is one of those. Scales are often rounded, too; such a
         * grid's pixels are put right to the last digit.
         */
        fun exact(grid: TileGrid): TileGrid {
            val world = if (grid.crs.geographic) 360.0 else if (grid.crs == MapCrs.MERCATOR) 2 * PI * MapCrs.RADIUS else return grid
            fun halving(factor: Double): List<Level>? = grid.levels.map { l ->
                val part = world / l.width
                val exact = part / 2.0.pow(round(ln(part / (l.pixel * factor)) / ln(2.0)))
                l.copy(pixel = exact).takeIf { abs(l.pixel * factor / exact - 1) < 1e-3 } ?: return null
            }
            return grid.copy(levels = halving(1.0) ?: halving(INCH_96) ?: grid.levels)
        }

        // A pixel at 96 to the inch in pixels of 0.28 mm.
        private const val INCH_96 = 25.4 / 96 / 0.28

        /**
         * What a level's name is made of when [grid] is Web Mercator's own grid of 256-pixel tiles, its levels named after
         * the zoom with the same words round it (EPSG:900913:7): those words, {z} for the zoom. MapLibre then asks for the
         * tiles itself. Null for any other grid.
         */
        fun usual(grid: TileGrid): String? {
            if (grid.crs != MapCrs.MERCATOR) return null
            var words: String? = null
            for (l in grid.levels) {
                val zoom = round(ln(WORLD_PIXEL / l.pixel) / ln(2.0)).toInt()
                // The scales services write are rounded; the corner is where the world's is, to within a pixel.
                if (zoom !in 0..30 || abs(l.pixel * (1L shl zoom) / WORLD_PIXEL - 1) > 1e-4 || l.width != 256 || l.height != 256) return null
                if (hypot(l.left + WORLD_PIXEL * 128, l.top - WORLD_PIXEL * 128) > l.pixel) return null
                if (!l.id.endsWith(zoom.toString()) || l.id.dropLast(zoom.toString().length).lastOrNull()?.isDigit() == true) return null
                val said = l.id.dropLast(zoom.toString().length)
                if (words != null && words != said) return null
                words = said
            }
            return words?.plus("{z}")
        }
    }
}
