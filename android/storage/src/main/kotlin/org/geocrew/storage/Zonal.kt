package org.geocrew.storage

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.ceil
import kotlin.math.floor

/** The most pixels a run of zone statistics reads, over all the areas of a layer. */
const val MAX_ZONE_PIXELS = 50_000

// The most pixels looked at to find those inside the areas: their boxes on the raster.
internal const val MAX_ZONE_CELLS = 2_000_000L

/** The areas cover more than [MAX_ZONE_PIXELS] pixels of the raster ([pixels], or the cells of their boxes). */
class TooManyPixels(val pixels: Long) : Exception("more than $MAX_ZONE_PIXELS pixels")

/** The column and line of [x], [y] by GDAL's geotransform [transform], on the raster or off it; null when it cannot be turned round. */
internal fun pixelSpace(transform: List<Double>, x: Double, y: Double): Pair<Double, Double>? {
    if (transform.size != 6 || !x.isFinite() || !y.isFinite()) return null
    val det = transform[1] * transform[5] - transform[2] * transform[4]
    if (det == 0.0 || !det.isFinite()) return null
    val dx = x - transform[0]
    val dy = y - transform[3]
    return (transform[5] * dx - transform[2] * dy) / det to (transform[1] * dy - transform[4] * dx) / det
}

/**
 * The box of pixels of a raster laid out by [transform], [width] by [height],
 * that the outer rings of [parts] (each an area's rings, in the raster's CRS)
 * reach: first and last column, first and last line. Null when they miss the
 * raster or have no position.
 */
internal fun zoneWindow(transform: List<Double>, width: Int, height: Int, parts: List<List<List<DoubleArray>>>): IntArray? {
    val corners = parts.flatMap { it.firstOrNull().orEmpty() }.mapNotNull { pixelSpace(transform, it[0], it[1]) }
    if (corners.isEmpty()) return null
    val c0 = maxOf(0, floor(corners.minOf { it.first }).toInt())
    val c1 = minOf(width - 1, ceil(corners.maxOf { it.first }).toInt())
    val l0 = maxOf(0, floor(corners.minOf { it.second }).toInt())
    val l1 = minOf(height - 1, ceil(corners.maxOf { it.second }).toInt())
    return if (c0 > c1 || l0 > l1) null else intArrayOf(c0, c1, l0, l1)
}

// Whether x, y lies within an area's [rings] (its outer ring and holes), counted by crossings.
private fun inRings(x: Double, y: Double, rings: List<List<DoubleArray>>): Boolean {
    var inside = false
    for (ring in rings) {
        if (ring.size < 3) continue
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a[1] > y) != (b[1] > y) && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]) inside = !inside
            j = i
        }
    }
    return inside
}

/**
 * The pixels in [window] (from [zoneWindow]) of a raster laid out by
 * [transform] whose centres lie within one of [parts] (each an area's rings,
 * in the raster's CRS), each once, as its column and line.
 */
internal fun zonePixels(window: IntArray, transform: List<Double>, parts: List<List<List<DoubleArray>>>): List<Pair<Int, Int>> {
    val found = ArrayList<Pair<Int, Int>>()
    for (line in window[2]..window[3]) {
        for (column in window[0]..window[1]) {
            val c = column + 0.5
            val l = line + 0.5
            val x = transform[0] + c * transform[1] + l * transform[2]
            val y = transform[3] + c * transform[4] + l * transform[5]
            if (parts.any { inRings(x, y, it) }) found += column to line
        }
    }
    return found
}

/** The names, in [language], of the fields of zone statistics: pixels, least, most and mean; numbered against [taken] and each other. */
fun zoneFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") listOf("像元数", "最小值", "最大值", "平均值") else listOf("pixels", "min", "max", "mean")
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer],
 * with its values and statistics of raster [raster] (a single band, such as a
 * DEM) over the pixels whose centres lie within it: how many have a value, the
 * least, the most and the mean, in fields named in [language]; empty for an
 * area that holds no pixel centre with a value (off the raster, smaller than
 * a pixel, or over no data). In the layer's CRS. Like an imported layer it is
 * saved at once and not undone; the raster's file is only read. Gives the
 * layer and how many areas got no value. Throws [NotAreas] for a layer of
 * points or lines, [NotHeights] for a raster of colours, [NoCrs] when either
 * does not say where it is and [TooManyPixels] past [MAX_ZONE_PIXELS] pixels.
 */
fun zonalLayer(project: Project, layer: String, raster: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = store.features()
    val grid = rasterGrid(found)

    // The areas on the raster's grid: the pixels whose centres they hold, found in the boxes they reach.
    val parts = Crs.transform(features.map { it.geometry }, srs, grid.wkt).map { partsOf(it) }
    val windows = parts.map { zoneWindow(grid.transform, grid.width, grid.height, it) }
    val cells = windows.sumOf { w -> if (w == null) 0L else (w[1] - w[0] + 1).toLong() * (w[3] - w[2] + 1) }
    if (cells > MAX_ZONE_CELLS) throw TooManyPixels(cells)
    val pixels = parts.indices.map { i -> windows[i]?.let { zonePixels(it, grid.transform, parts[i]) }.orEmpty() }
    val total = pixels.sumOf { it.size.toLong() }
    if (total > MAX_ZONE_PIXELS) throw TooManyPixels(total)
    val read = pixelReads(found, grid.noData, pixels.flatten().map { (c, l) -> c + 0.5 to l + 0.5 })

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (count, least, most, mean) = zoneFields(language, kept)
    var next = 0
    var leftOut = 0
    val rows = features.mapIndexed { i, f ->
        val values = read.subList(next, next + pixels[i].size).filterNotNull()
        next += pixels[i].size
        if (values.isEmpty()) leftOut++
        val stats = if (values.isEmpty()) {
            mapOf(count to JsonPrimitive(0), least to JsonNull, most to JsonNull, mean to JsonNull)
        } else {
            mapOf(
                count to JsonPrimitive(values.size),
                least to JsonPrimitive(values.min()),
                most to JsonPrimitive(values.max()),
                mean to JsonPrimitive(values.sum() / values.size),
            )
        }
        f.geometry to (f.properties.filterKeys { it in kept } + stats)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
        for (n in listOf(least, most, mean)) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "MULTIPOLYGON", srs, described, rows, name) to leftOut
}
