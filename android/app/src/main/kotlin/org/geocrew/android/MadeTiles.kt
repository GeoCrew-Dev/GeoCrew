package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.TileGrid
import org.geocrew.core.project.maps.TilePack
import org.geocrew.core.project.maps.Warp

/**
 * The map's tiles of services that cut theirs by another grid (longitude and
 * latitude, a CGCS2000 zone), or draw pictures in another system only: made
 * here from the service's own as MapLibre asks for them (ADR 0015), through
 * [RasterTiles]' interceptor. MapLibre keeps them as long as the service lets
 * its own be kept.
 */
internal object MadeTiles {
    /** What the addresses of these tiles begin with. */
    const val PATH = "map"

    /** And those of tiles moved to go with a basemap in GCJ-02. */
    const val MOVED = "moved"

    private const val SIZE = 256

    // Each map with its keys, by what its tiles' addresses say.
    private val maps = ConcurrentHashMap<String, Pair<MapSource, List<String>>>()

    // The service's tiles are bigger than the map's tiles far in: several of those are made from one, asked for once.
    // Pixels, by address: at 256 KB each, twelve megabytes.
    private const val KEPT = 48
    private val kept = object : LinkedHashMap<String, Piece>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Piece>?) = size > KEPT
    }
    private val asking = ConcurrentHashMap<String, Any>()

    // What the app draws itself is asked not to be kept, as its files change; but their version is in the address.
    private const val OWN = "https://${RasterTiles.HOST}/"

    // Each takes some megabytes while it is put together: a few at a time.
    private val drawing = Semaphore(3)

    /** A tile of the service: its pixels, none when it is clear; and for how many seconds it may be kept, null when it is not said. */
    private class Piece(val pixels: IntArray?, val width: Int, val height: Int, val age: Int?)

    private class Refused(val code: Int) : IOException("the service answered $code")

    /** Where the tiles of [map] are asked for, with [keys]; others with other keys, so that MapLibre keeps none made with a wrong one. */
    fun url(map: MapSource, keys: List<String>): String {
        val version = (map.json().toString() + keys.joinToString("\n")).hashCode().toUInt().toString(16)
        maps["${map.id}/$version"] = map to keys
        return "https://${RasterTiles.HOST}/$PATH/${map.id}/$version/{z}/{x}/{y}"
    }

    // Pictures that are where they truly are, moved to go with a map that is not, by what their tiles' addresses say.
    private class Over(val tiles: List<String>, val size: Int, val fromSouth: Boolean)

    private val overs = ConcurrentHashMap<String, Over>()

    /** Where the tiles at [tiles] (with {z}, {x} and {y}, or {bbox-epsg-3857}), [size] pixels a side, are asked for as a map in GCJ-02 has their places. */
    fun over(tiles: List<String>, size: Int, fromSouth: Boolean): String {
        val name = (tiles.joinToString("\n") + size + fromSouth).hashCode().toUInt().toString(16)
        overs[name] = Over(tiles, size, fromSouth)
        return "https://${RasterTiles.HOST}/$MOVED/$name/{z}/{x}/{y}"
    }

    /** [base] as a map in GCJ-02 has its places; vector tiles cannot be moved and stay. */
    fun over(base: ShownBase): ShownBase = if (base.rules != null) base else base.copy(
        id = "${base.id}-$MOVED", tiles = listOf(over(base.tiles, base.tileSize, base.fromSouth)), bounds = wider(base.bounds), fromSouth = false,
    )

    /** [bounds] with room for what is moved: GCJ-02 moves nothing by as much as a fiftieth of a degree. */
    fun wider(bounds: List<Double>?): List<Double>? =
        bounds?.let { (west, south, east, north) -> listOf(maxOf(west - 0.02, -180.0), maxOf(south - 0.02, -90.0), minOf(east + 0.02, 180.0), minOf(north + 0.02, 90.0)) }

    /** Answers [request] for moved/<name>/<z>/<x>/<y>, or map/<id>/<version>/<z>/<x>/<y>. */
    fun answer(request: Request, parts: List<String>): Response {
        fun answer(code: Int, picture: ByteArray? = null, age: Int? = 0) = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code < 300) "OK" else "No tile")
            .apply { if (age != null) header("Cache-Control", if (age > 0) "max-age=$age" else "no-store") }
            .body((picture ?: ByteArray(0)).toResponseBody("image/png".toMediaType()))
            .build()
        val moved = parts.firstOrNull() == MOVED
        val (z, x, y) = (if (moved) 2..4 else 3..5).map { parts.getOrNull(it)?.toIntOrNull() ?: return answer(404) }
        val made: () -> Pair<ByteArray?, Int?> = if (moved) {
            val over = overs[parts.getOrNull(1)] ?: return answer(404)
            ({ tile(over, z, x, y) })
        } else {
            val (map, keys) = maps[parts.getOrNull(1) + "/" + parts.getOrNull(2)] ?: return answer(404)
            ({ tile(map, keys, z, x, y) })
        }
        return try {
            val (picture, age) = made()
            if (picture == null) answer(204, age = age) else answer(200, picture, age)
        } catch (e: Refused) {
            answer(e.code)
        } catch (e: IOException) {
            // MapLibre tries again after a while; and once the service answers again (Reach).
            answer(503)
        }
    }

    private fun tile(over: Over, z: Int, x: Int, y: Int): Pair<ByteArray?, Int?> {
        val grid = TileGrid.world(z, over.size)
        return draw(grid, Warp(grid.crs, z, x, y, over.size, shifted = true)) { level, column, row -> piece(grid.address(level, over.tiles, column, row, over.fromSouth), level) }
    }

    private fun tile(map: MapSource, keys: List<String>, z: Int, x: Int, y: Int): Pair<ByteArray?, Int?> {
        val grid = map.grid
        if (grid == null) {
            val warp = Warp(map.crs ?: return null to 0, z, x, y, SIZE)
            val (box, width, height) = warp.picture() ?: return null to null
            val piece = piece(map.picture(box, width, height, keys))
            val drawn = piece.pixels?.let { warp.draw(it, piece.width, piece.height, box.west, box.north, (box.east - box.west) / piece.width, (box.north - box.south) / piece.height) }
            return drawn?.let { picture(it, SIZE) } to piece.age
        }
        return draw(grid, Warp(grid.crs, z, x, y, SIZE)) { level, column, row -> piece(map.tile(level, column, row, keys), level) }
    }

    /** The map's tile made from the tiles of [pack], cut by a [grid] of its own; null where it has none. */
    fun fromPack(pack: TilePack, grid: TileGrid, z: Int, x: Int, y: Int): ByteArray? = draw(grid, Warp(grid.crs, z, x, y, SIZE)) { level, column, row ->
        // One the phone cannot make a picture of leaves a gap, not the whole map blank.
        pack.tile(level.id.toInt(), column, row)?.let { decode(it, level, null) } ?: Piece(null, level.width, level.height, null)
    }.first

    // The tile [warp] stands for, from the pieces of [grid] that cover it.
    private fun draw(grid: TileGrid, warp: Warp, piece: (TileGrid.Level, column: Int, row: Int) -> Piece): Pair<ByteArray?, Int?> {
        val block = grid.covering(warp) ?: return null to null
        val level = block.level
        val pieces = (block.top..block.bottom).flatMap { row -> (block.left..block.right).map { column -> piece(level, column, row) } }
        // As long as the one of them that may be kept shortest; not said if none says.
        val age = pieces.mapNotNull { it.age }.minOrNull()
        if (pieces.all { it.pixels == null }) return null to age
        drawing.acquireUninterruptibly()
        try {
            val across = block.right - block.left + 1
            val width = across * level.width
            val whole = IntArray(width * (block.bottom - block.top + 1) * level.height)
            for ((i, piece) in pieces.withIndex()) {
                val pixels = piece.pixels ?: continue
                val at = i / across * level.height * width + i % across * level.width
                for (row in 0 until level.height) System.arraycopy(pixels, row * level.width, whole, at + row * width, level.width)
            }
            val left = level.left + block.left * level.width * level.pixel
            val top = level.top - block.top * level.height * level.pixel
            return warp.draw(whole, width, whole.size / width, left, top, level.pixel, level.pixel)?.let { picture(it, warp.size) } to age
        } finally {
            drawing.release()
        }
    }

    /** What is at [url], made the size [level] says when it is not; asked for once however many tiles want it at the same time. */
    private fun piece(url: String, level: TileGrid.Level? = null): Piece {
        synchronized(kept) { kept[url] }?.let { return it }
        val lock = asking.getOrPut(url) { Any() }
        try {
            synchronized(lock) {
                synchronized(kept) { kept[url] }?.let { return it }
                return fetch(url, level).also { if (it.age != 0 || url.startsWith(OWN)) synchronized(kept) { kept[url] = it } }
            }
        } finally {
            asking.remove(url, lock)
        }
    }

    private fun fetch(url: String, level: TileGrid.Level?): Piece = RasterTiles.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
        val clear = level?.let { Piece(null, it.width, it.height, null) } ?: Piece(null, 1, 1, null)
        // None there: beside what the service has, which not all say.
        if (response.code == 404 || response.code == 204) return clear
        if (!response.isSuccessful) throw Refused(response.code)
        val said = response.cacheControl
        val age = if (said.noStore) 0 else said.maxAgeSeconds.takeIf { it >= 0 }
        val bytes = response.body?.bytes() ?: throw IOException("no answer")
        // What is no picture is a word from the service on why there is none (outside its box, say): asked again another time.
        decode(bytes, level, age) ?: Piece(null, clear.width, clear.height, 0)
    }

    // The picture in [bytes], made the size [level] says; null when it is none.
    private fun decode(bytes: ByteArray, level: TileGrid.Level?, age: Int?): Piece? {
        val read = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }) ?: return null
        val sized = if (level != null && (read.width != level.width || read.height != level.height)) Bitmap.createScaledBitmap(read, level.width, level.height, true) else read
        val pixels = IntArray(sized.width * sized.height)
        sized.getPixels(pixels, 0, sized.width, 0, 0, sized.width, sized.height)
        return Piece(pixels, sized.width, sized.height, age)
    }

    // A clear pixel anywhere makes it a PNG; imagery, with none, goes faster and smaller as a JPEG.
    private fun picture(pixels: IntArray, size: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream(64 * 1024)
        if (pixels.all { it ushr 24 == 255 }) bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out) else bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
