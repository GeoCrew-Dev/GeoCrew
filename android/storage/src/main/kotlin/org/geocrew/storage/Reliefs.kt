package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/** The radius of a sphere of the Earth's mean size, in metres, for the size of a pixel on the ground. */
private const val EARTH_MEAN_RADIUS = 6_371_008.8

/**
 * The names, in [language], of the fields of the relief round a point: the
 * lowest and highest height and the difference; numbered against [taken] and
 * each other.
 */
fun reliefFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") listOf("最低高程", "最高高程", "起伏度") else listOf("min_height", "max_height", "relief")
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/**
 * The steps (columns, lines) from a pixel to the pixels within [metres] of it,
 * pixels [dx] metres wide and [dy] high: those whose centre is no farther than
 * [metres] from its centre, itself first; only steps in [columns] and [lines]
 * (those that stay on the raster).
 */
fun reliefWindow(
    metres: Double,
    dx: Double,
    dy: Double,
    columns: IntRange = Int.MIN_VALUE..Int.MAX_VALUE,
    lines: IntRange = Int.MIN_VALUE..Int.MAX_VALUE,
): List<Pair<Int, Int>> {
    val across = floor(metres / dx).toInt()
    val down = floor(metres / dy).toInt()
    val steps = mutableListOf(0 to 0)
    for (l in maxOf(-down, lines.first)..minOf(down, lines.last)) {
        for (c in maxOf(-across, columns.first)..minOf(across, columns.last)) {
            if ((c != 0 || l != 0) && hypot(c * dx, l * dy) <= metres) steps += c to l
        }
    }
    return steps
}

/** How many pixels the box of [reliefWindow] covers, kept on a raster of [width] by [height] round pixel [column], [line]. */
private fun reliefBox(metres: Double, dx: Double, dy: Double, column: Int, line: Int, width: Int, height: Int): Long {
    val across = floor(metres / dx).toLong()
    val down = floor(metres / dy).toLong()
    val wide = minOf(column + across, width - 1L) - maxOf(column - across, 0L) + 1
    val high = minOf(line + down, height - 1L) - maxOf(line - down, 0L) + 1
    return wide * high
}

/**
 * Adds to [project] a new layer [name] of points: each saved point feature of
 * [layer], with its values and the lowest and highest height of raster
 * [raster] (a single band of heights in metres, such as a DEM) in the pixels
 * within [metres] of the pixel the point (a multipoint's first point) lies in
 * (centre to centre, the pixel's own size on the ground taken there), and the
 * difference, the local relief, in fields named in [language]; empty for a
 * point off the raster or with no data round it. In the layer's CRS. Like an
 * imported layer it is saved at once and not undone; the raster's file is
 * only read. Gives the layer and how many points got no relief. Throws
 * [NotPoints] for a layer of lines or areas, [NotHeights] for a raster of
 * colours, [NoCrs] when either does not say where it is and [TooManyPixels]
 * past [MAX_ZONE_PIXELS] pixels in all.
 */
fun reliefLayer(project: Project, layer: String, raster: String, metres: Double, name: String, language: String): Pair<Project.Layer, Int> {
    require(metres > 0 && metres <= MAX_BUFFER_METRES) { "the radius is more than 0 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = store.features()
    val grid = rasterGrid(found)
    val t = grid.transform

    // The pixel each point lies in.
    val xy = DoubleArray(features.size * 2) { Double.NaN }
    features.forEachIndexed { k, f -> firstPosition(f.geometry)?.let { (x, y) -> xy[2 * k] = x; xy[2 * k + 1] = y } }
    val moved = Crs.transform(srs, grid.wkt, xy)
    val pixels = features.indices.map { k ->
        pixelOf(t, grid.width, grid.height, moved[2 * k], moved[2 * k + 1])?.let { (column, line) -> floor(column).toInt() to floor(line).toInt() }
    }
    val on = pixels.indices.filter { pixels[it] != null }

    // How big the pixel is on the ground, from the places of those left and right, above and below.
    fun centre(c: Int, l: Int) = listOf(t[0] + (c + 0.5) * t[1] + (l + 0.5) * t[2], t[3] + (c + 0.5) * t[4] + (l + 0.5) * t[5])
    val sides = on.flatMap { k ->
        val (c, l) = pixels[k]!!
        centre(c - 1, l) + centre(c + 1, l) + centre(c, l - 1) + centre(c, l + 1)
    }.toDoubleArray()
    val ground = Crs.transform(grid.wkt, Crs.LONGITUDE_LATITUDE, sides)
    fun apart(p: Int, q: Int): Double {
        val lat = (ground[2 * p + 1] + ground[2 * q + 1]) / 2 * PI / 180
        val east = (ground[2 * q] - ground[2 * p]) * PI / 180 * cos(lat) * EARTH_MEAN_RADIUS
        val north = (ground[2 * q + 1] - ground[2 * p + 1]) * PI / 180 * EARTH_MEAN_RADIUS
        return hypot(east, north)
    }
    val sizes = on.indices.map { n -> apart(4 * n, 4 * n + 1) / 2 to apart(4 * n + 2, 4 * n + 3) / 2 }
    val boxes = on.indices.sumOf { n ->
        val (c, l) = pixels[on[n]]!!
        reliefBox(metres, sizes[n].first, sizes[n].second, c, l, grid.width, grid.height)
    }
    if (boxes > MAX_ZONE_CELLS) throw TooManyPixels(boxes)
    val windows = on.mapIndexed { n, k ->
        val (c, l) = pixels[k]!!
        reliefWindow(metres, sizes[n].first, sizes[n].second, -c..grid.width - 1 - c, -l..grid.height - 1 - l)
            .map { (dc, dl) -> c + dc to l + dl }
    }
    val total = windows.sumOf { it.size.toLong() }
    if (total > MAX_ZONE_PIXELS) throw TooManyPixels(total)
    val read = pixelReads(found, grid.noData, windows.flatten().map { (c, l) -> c + 0.5 to l + 0.5 })
    val reliefs = arrayOfNulls<DoubleArray>(features.size)
    var at = 0
    on.forEachIndexed { n, k ->
        val values = read.subList(at, at + windows[n].size).filterNotNull()
        at += windows[n].size
        if (values.isNotEmpty()) reliefs[k] = doubleArrayOf(values.min(), values.max(), values.max() - values.min())
    }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val named = reliefFields(language, kept)
    val rows = features.mapIndexed { k, f ->
        val r = reliefs[k]
        val added: Map<String, JsonElement> = named.indices.associate { i -> named[i] to (r?.let { JsonPrimitive(it[i]) } ?: JsonNull) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (n in named) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name) to reliefs.count { it == null }
}
