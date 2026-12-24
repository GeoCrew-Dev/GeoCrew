package org.geocrew.core.project.maps

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The map's tile [x], [y] at zoom [z] (Web Mercator, [size] pixels a side) as
 * it lies in another system: where each of its pixels is there, worked out at
 * every [step]th and evenly between, which is right to a small part of a pixel.
 * [shifted]: the map is one in GCJ-02 ([Gcj02]), and what is drawn on it from
 * a picture that is where it truly is has to go with it.
 */
class Warp(val crs: MapCrs, z: Int, x: Int, y: Int, val size: Int = 256, shifted: Boolean = false) {
    /** A box in the system's units. */
    data class Box(val west: Double, val south: Double, val east: Double, val north: Double)

    // Far out, a tile bends more from one of them to the next.
    private val step = if (z < 5) 2 else 16
    private val side = size / step + 1
    private val easts = DoubleArray(side * side)
    private val norths = DoubleArray(side * side)

    /** What the tile takes in; null when some of it is where the system does not reach. */
    val box: Box?

    /** How many of the system's units one of the tile's pixels is, where it is sharpest. */
    val pixel: Double

    init {
        val world = 2 * PI * MapCrs.RADIUS
        val tile = world / (1L shl z)
        val at = DoubleArray(2)
        for (row in 0 until side) for (column in 0 until side) {
            val mx = -world / 2 + (x + column.toDouble() * step / size) * tile
            val my = world / 2 - (y + row.toDouble() * step / size) * tile
            val (longitude, latitude) = if (shifted) Gcj02.real(MapCrs.longitude(mx), MapCrs.latitude(my)) else MapCrs.longitude(mx) to MapCrs.latitude(my)
            crs.of(longitude, latitude, at)
            easts[row * side + column] = at[0]
            norths[row * side + column] = at[1]
        }
        box = if ((easts + norths).any { !it.isFinite() }) null else Box(easts.min(), norths.min(), easts.max(), norths.max())
        var least = Double.MAX_VALUE
        for (row in 0 until side) for (column in 0 until side) {
            val i = row * side + column
            if (column + 1 < side) least = min(least, hypot(easts[i + 1] - easts[i], norths[i + 1] - norths[i]))
            if (row + 1 < side) least = min(least, hypot(easts[i + side] - easts[i], norths[i + side] - norths[i]))
        }
        pixel = least / step
    }

    /**
     * The tile's pixels, row by row from the top, from a picture [from] of [width] by [height] pixels whose top left corner is
     * at [left], [top] in the system and whose pixels are [across] units wide and [down] high: each mixed from the four round
     * it, clear ones not darkening the edge. Colours are ARGB, not multiplied by their alpha. Null when nothing of the
     * picture is in the tile.
     */
    fun draw(from: IntArray, width: Int, height: Int, left: Double, top: Double, across: Double, down: Double): IntArray? {
        if (box == null) return null
        val out = IntArray(size * size)
        var any = 0
        for (row in 0 until size) {
            val cellRow = min(row / step, side - 2)
            val v = (row + 0.5 - cellRow * step) / step
            for (column in 0 until size) {
                val cell = min(column / step, side - 2)
                val u = (column + 0.5 - cell * step) / step
                val i = cellRow * side + cell
                val east = mix(easts, i, u, v)
                val north = mix(norths, i, u, v)
                // From the corner of the picture to the middle of its first pixel is half a one.
                val c = sample(from, width, height, (east - left) / across - 0.5, (top - north) / down - 0.5)
                out[row * size + column] = c
                any = any or c
            }
        }
        return if (any ushr 24 == 0) null else out
    }

    /** Where the middle of the pixel in [column] and [row] is: east, north. */
    internal fun at(column: Int, row: Int): Pair<Double, Double> {
        val cell = min(column / step, side - 2)
        val cellRow = min(row / step, side - 2)
        val u = (column + 0.5 - cell * step) / step
        val v = (row + 0.5 - cellRow * step) / step
        return mix(easts, cellRow * side + cell, u, v) to mix(norths, cellRow * side + cell, u, v)
    }

    private fun mix(of: DoubleArray, i: Int, u: Double, v: Double): Double =
        (of[i] * (1 - u) + of[i + 1] * u) * (1 - v) + (of[i + side] * (1 - u) + of[i + side + 1] * u) * v

    private fun sample(from: IntArray, width: Int, height: Int, x: Double, y: Double): Int {
        // Past its edge by more than half a pixel is not of the picture.
        if (x < -0.5 || y < -0.5 || x > width - 0.5 || y > height - 0.5) return 0
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val u = x - x0
        val v = y - y0
        var a = 0.0
        var r = 0.0
        var g = 0.0
        var b = 0.0
        for (k in 0..3) {
            val c = from[(y0 + k / 2).coerceIn(0, height - 1) * width + (x0 + k % 2).coerceIn(0, width - 1)]
            val w = (if (k % 2 == 0) 1 - u else u) * (if (k / 2 == 0) 1 - v else v) * (c ushr 24)
            a += w
            r += w * (c shr 16 and 255)
            g += w * (c shr 8 and 255)
            b += w * (c and 255)
        }
        if (a < 0.5) return 0
        return ((a + 0.5).toInt() shl 24) or ((r / a + 0.5).toInt() shl 16) or ((g / a + 0.5).toInt() shl 8) or (b / a + 0.5).toInt()
    }

    /** The picture to ask a server for, that covers the tile as sharp as it is: its box, and how many pixels across and down. */
    fun picture(): Triple<Box, Int, Int>? {
        val b = box ?: return null
        val width = ceil((b.east - b.west) / pixel).toInt()
        val height = ceil((b.north - b.south) / pixel).toInt()
        // Far from a zone's meridian the tile lies askew, its box no more than a little bigger; past that it is not worth drawing.
        if (max(width, height) > size * 6 || abs(b.east - b.west) == 0.0) return null
        return Triple(b, width.coerceIn(1, MOST_PIXELS), height.coerceIn(1, MOST_PIXELS))
    }

    private companion object {
        /** The most pixels a side asked of a server: its own limit is often 2048 or 4096. */
        const val MOST_PIXELS = 1024
    }
}
