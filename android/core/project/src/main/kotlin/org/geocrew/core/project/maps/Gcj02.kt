package org.geocrew.core.project.maps

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * GCJ-02, the shifted coordinates Chinese providers draw their maps in (ADR
 * 0015): 40 to 700 metres off, by a formula that is known but was never
 * published by who made it. Only what is drawn over such a map is moved
 * ([shown]), and what is tapped on it is moved back ([real]): nothing that is
 * kept, sent or exported ever has these coordinates. The formula and how good
 * the way back is: docs/spikes/m1-gcj.md.
 */
object Gcj02 {
    /** Where a map in GCJ-02 has what truly is at [longitude], [latitude]; the same outside the box round China the formula is for. */
    fun shown(longitude: Double, latitude: Double): Pair<Double, Double> {
        if (longitude !in WEST..EAST || latitude !in SOUTH..NORTH) return longitude to latitude
        val x = longitude - 105
        val y = latitude - 35
        val root = 0.1 * sqrt(abs(x))
        val waves = (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        val north = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 2 * root + waves +
            (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3 + (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3
        val east = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + root + waves +
            (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3 + (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
        // From metres to degrees, on Krassowsky's ellipsoid.
        val phi = latitude * PI / 180
        val magic = 1 - SQUARE * sin(phi) * sin(phi)
        return longitude + east * 180 / (AXIS / sqrt(magic) * cos(phi) * PI) to latitude + north * 180 / (AXIS * (1 - SQUARE) / (magic * sqrt(magic)) * PI)
    }

    /** What truly is where a map in GCJ-02 has [longitude], [latitude]: the way back from [shown], good to micrometres. */
    fun real(longitude: Double, latitude: Double): Pair<Double, Double> {
        var x = longitude
        var y = latitude
        repeat(STEPS) {
            val (east, north) = shown(x, y)
            x -= east - longitude
            y -= north - latitude
        }
        return x to y
    }

    /**
     * The GeoJSON [text] with every position [moved]; all else in it as it is. Written over as it is read, without taking it
     * apart first: a layer of contours is tens of megabytes of it.
     */
    fun moved(text: String, moved: (Double, Double) -> Pair<Double, Double> = ::shown): String {
        val out = StringBuilder(text.length + text.length / 8)
        var i = 0
        // Of each object or array open: whether it is one of a feature's properties, or in one.
        val own = ArrayList<Boolean>()
        var key: String? = null
        while (i < text.length) {
            when (val c = text[i]) {
                '"' -> {
                    val end = quoted(text, i)
                    key = text.substring(i + 1, end - 1)
                    out.append(text, i, end)
                    i = end
                }
                '{', '[' -> {
                    val properties = own.lastOrNull() == true || key == "properties"
                    if (c == '[' && key == "coordinates" && !properties) {
                        i = positions(text, i, out, moved)
                    } else {
                        own += properties
                        out.append(c)
                        i++
                    }
                    key = null
                }
                else -> {
                    if (c == '}' || c == ']') own.removeLastOrNull()
                    if (c == ',' || c == '}' || c == ']') key = null
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    // Where the text in quotes that begins at [from] ends: behind its last quote.
    private fun quoted(text: String, from: Int): Int {
        var i = from + 1
        while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
        return minOf(i + 1, text.length)
    }

    // Writes the coordinates that begin at [from] into [out], moved; where they end.
    private fun positions(text: String, from: Int, out: StringBuilder, moved: (Double, Double) -> Pair<Double, Double>): Int {
        var depth = 0
        var i = from
        while (i < text.length) {
            val c = text[i]
            if (c == '-' || c.isDigit()) {
                // The two first numbers in a pair of brackets are a position; the height, if any, stays.
                val first = number(text, i)
                var next = first
                while (next < text.length && (text[next] == ',' || text[next].isWhitespace())) next++
                val second = number(text, next)
                val x = text.substring(i, first).toDoubleOrNull()
                val y = if (second > next) text.substring(next, second).toDoubleOrNull() else null
                if (x != null && y != null) {
                    val (east, north) = moved(x, y)
                    out.append(east).append(',').append(north)
                    i = second
                } else {
                    out.append(text, i, first)
                    i = first
                }
                while (i < text.length && text[i] != ']') out.append(text[i++])
                continue
            }
            out.append(c)
            i++
            if (c == '[') depth++
            if (c == ']' && --depth == 0) break
        }
        return i
    }

    // Where the number that begins at [from] ends; [from] when there is none.
    private fun number(text: String, from: Int): Int {
        var i = from
        while (i < text.length && (text[i].isDigit() || text[i] in "+-.eE")) i++
        return i
    }

    private const val AXIS = 6_378_245.0
    private const val SQUARE = 0.00669342162296594323
    private const val WEST = 72.004
    private const val EAST = 137.8347
    private const val SOUTH = 0.8293
    private const val NORTH = 55.8271
    private const val STEPS = 5
}
