package org.geocrew.core.project.maps

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A PMTiles file (version 3): Web Mercator tiles behind an index in one or
 * more levels, each tile found by its place along a curve through its zoom.
 * https://github.com/protomaps/PMTiles/blob/main/spec/v3/spec.md
 */
class PmTiles(file: Path, fallback: String) : TilePack, Closeable {
    private val channel = FileChannel.open(file, StandardOpenOption.READ)
    private val head: Head
    private val root: Index
    private val leaves = object : LinkedHashMap<Long, Index>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Index>?) = size > LEAVES
    }
    override val about: TilePack.About

    private class Head(val leaves: Long, val tiles: Long, val packing: Int, val tilePacking: Int)

    /** A part of the index: where the runs of tiles (or, where [runs] is 0, the next parts) begin, and what bytes they are. */
    private class Index(val ids: LongArray, val runs: IntArray, val lengths: IntArray, val offsets: LongArray)

    init {
        try {
            val b = read(0, HEAD).order(ByteOrder.LITTLE_ENDIAN)
            if (String(ByteArray(7) { b[it] }, Charsets.US_ASCII) != "PMTiles") throw damaged("it is no PMTiles")
            if (b[7].toInt() != 3) throw TilePack.Unusable(TilePack.Wrong.KIND, "version ${b[7]}")
            head = Head(leaves = b.getLong(40), tiles = b.getLong(56), packing = b[97].toInt(), tilePacking = b[98].toInt())
            val kind = b[99].toInt()
            // 1 vector, 2 PNG, 3 JPEG, 4 WebP; 5 AVIF, which Android below 14 does not read. Pictures are never packed again.
            if (kind !in 1..4 || head.packing !in 1..2 || head.tilePacking !in 0..2) throw TilePack.Unusable(TilePack.Wrong.KIND, "tiles of kind $kind, packed ${head.packing} and ${head.tilePacking}")
            root = index(b.getLong(8), b.getLong(16))
            if (root.ids.isEmpty()) throw TilePack.Unusable(TilePack.Wrong.NO_TILES, "it has no tiles")
            val metadata = runCatching { Json.parseToJsonElement(String(unpack(read(b.getLong(24), b.getLong(32)), head.packing), Charsets.UTF_8)) }.getOrNull() as? JsonObject
            fun said(key: String) = (metadata?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            fun degrees(at: Int) = b.getInt(at) / 1e7
            val least = b[100].toInt().coerceIn(0, 22)
            about = TilePack.About(
                name = said("name") ?: fallback, vector = kind == 1, minZoom = least, maxZoom = b[101].toInt().coerceIn(least, 22),
                bounds = bounds(listOf(degrees(102), degrees(106)), listOf(degrees(110), degrees(114))),
                credit = TileJson.credits(said("attribution").orEmpty()), layers = TilePack.layerNames(metadata), tileSize = if (kind == 1) 512 else 256,
            )
        } catch (e: Throwable) {
            channel.close()
            throw e
        }
    }

    private fun damaged(what: String) = TilePack.Unusable(TilePack.Wrong.DAMAGED, what)

    private fun read(at: Long, length: Long): ByteBuffer {
        if (at < 0 || length < 0 || length > TilePack.MOST_BYTES || at > channel.size() - length) throw damaged("it is cut short")
        val b = ByteBuffer.allocate(length.toInt())
        while (b.hasRemaining()) if (channel.read(b, at + b.position()) < 0) throw damaged("it is cut short")
        b.flip()
        return b
    }

    private fun unpack(b: ByteBuffer, packing: Int): ByteArray = b.array().let {
        if (packing == GZIP) try {
            TilePack.gunzip(it)
        } catch (e: IOException) {
            throw damaged("a part of it does not unpack")
        } else it
    }

    private fun index(at: Long, length: Long): Index {
        val bytes = unpack(read(at, length), head.packing)
        var p = 0
        fun next(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                if (p >= bytes.size || shift > 63) throw damaged("its index is cut short")
                val byte = bytes[p++].toInt()
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
            }
        }
        val n = next()
        // Each takes four bytes at least: a number made up to fill the memory is caught here.
        if (n < 0 || n > bytes.size / 4) throw damaged("its index makes no sense")
        val count = n.toInt()
        val ids = LongArray(count)
        var id = 0L
        for (i in 0 until count) {
            id += next()
            ids[i] = id
            if (i > 0 && ids[i] <= ids[i - 1]) throw damaged("its index is out of order")
        }
        fun small() = next().also { if (it !in 0..Int.MAX_VALUE) throw damaged("its index makes no sense") }.toInt()
        val runs = IntArray(count) { small() }
        val lengths = IntArray(count) { small() }
        val offsets = LongArray(count)
        for (i in 0 until count) {
            val v = next()
            offsets[i] = if (v == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else v - 1
        }
        return Index(ids, runs, lengths, offsets)
    }

    override fun tile(z: Int, column: Int, row: Int): ByteArray? {
        if (z !in 0..MOST_ZOOM || column !in 0 until (1 shl z) || row !in 0 until (1 shl z)) return null
        val id = place(z, column, row)
        var part = root
        repeat(DEPTH) {
            var i = part.ids.binarySearch(id)
            if (i < 0) i = -i - 2
            if (i < 0) return null
            if (part.runs[i] > 0) {
                if (id >= part.ids[i] + part.runs[i]) return null
                val bytes = read(head.tiles + part.offsets[i], part.lengths[i].toLong())
                val plain = unpack(bytes, head.tilePacking)
                return if (about.vector) TilePack.plain(plain) else plain
            }
            val at = head.leaves + part.offsets[i]
            val length = part.lengths[i].toLong()
            part = synchronized(leaves) { leaves[at] } ?: index(at, length).also { synchronized(leaves) { leaves[at] = it } }
        }
        throw damaged("its index goes round in circles")
    }

    override fun close() = channel.close()

    companion object {
        private const val HEAD = 127L
        private const val GZIP = 2
        private const val MOST_ZOOM = 26

        // Three levels of index are the most the format has.
        private const val DEPTH = 4
        private const val LEAVES = 16

        /** The place of a tile among all: those of the zooms before, then along the Hilbert curve through its own. */
        internal fun place(z: Int, column: Int, row: Int): Long {
            var before = 0L
            for (i in 0 until z) before += 1L shl (2 * i)
            var x = column
            var y = row
            var d = 0L
            var s = (1 shl z) / 2
            while (s > 0) {
                val rx = if (x and s > 0) 1 else 0
                val ry = if (y and s > 0) 1 else 0
                d += s.toLong() * s * ((3 * rx) xor ry)
                // Turned so that the next, smaller square is met as the first was.
                if (ry == 0) {
                    if (rx == 1) {
                        x = s - 1 - (x and (s - 1))
                        y = s - 1 - (y and (s - 1))
                    }
                    val t = x
                    x = y
                    y = t
                }
                s /= 2
            }
            return before + d
        }
    }
}
