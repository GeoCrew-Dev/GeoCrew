package org.geocrew.storage

import java.util.PriorityQueue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A failure: a point of the route lies off the raster or on a pixel with no data. */
class OffRaster(message: String) : Exception(message)

/** A failure: the layer has fewer than two points to go between. */
class TooFewPoints(message: String) : Exception(message)

/** A failure: pixels with no data cut one point of the route off from the next. */
class NoRoute(message: String) : Exception(message)

/** The radius of a sphere of the Earth's mean size, in metres, for the size of a pixel on the ground. */
private const val EARTH_RADIUS = 6_371_008.8

/**
 * The quickest way on foot from pixel [from] to pixel [to] (each line × [width]
 * + column) of a grid of [width] by [heights].size / [width] pixels of
 * [heights] in metres (null for no data, which cannot be crossed), each [dx]
 * metres wide and [dy] metres high, stepping to any of the eight pixels round
 * each, each step taking as long as [toblerSpeed] says on its slope. Gives the
 * pixels passed through, from first to last, and the minutes; null when
 * either end has no data or no way joins them.
 */
fun quickestPath(heights: List<Double?>, width: Int, dx: Double, dy: Double, from: Int, to: Int): Pair<List<Int>, Double>? {
    require(width > 0 && heights.size % width == 0 && dx > 0 && dy > 0)
    if (heights.getOrNull(from) == null || heights.getOrNull(to) == null) return null
    val rows = heights.size / width
    val best = DoubleArray(heights.size) { Double.POSITIVE_INFINITY }
    val came = IntArray(heights.size) { -1 }
    val queue = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
    best[from] = 0.0
    queue += 0.0 to from
    while (queue.isNotEmpty()) {
        val (cost, at) = queue.poll()!!
        if (cost > best[at]) continue
        if (at == to) break
        val c = at % width
        val l = at / width
        val h = heights[at]!!
        for (dl in -1..1) for (dc in -1..1) {
            if (dc == 0 && dl == 0) continue
            val nc = c + dc
            val nl = l + dl
            if (nc !in 0 until width || nl !in 0 until rows) continue
            val next = nl * width + nc
            val nh = heights[next] ?: continue
            val metres = hypot(dc * dx, dl * dy)
            val minutes = metres / 1000 / toblerSpeed((nh - h) / metres) * 60
            if (cost + minutes < best[next]) {
                best[next] = cost + minutes
                came[next] = at
                queue += best[next] to next
            }
        }
    }
    if (best[to].isInfinite()) return null
    val path = generateSequence(to) { if (it == from) null else came[it] }.toList().reversed()
    return path to best[to]
}

/** The names, in [language], of the fields of a quickest route: the leg, the minutes and the length in metres. */
fun routeFields(language: String): List<String> =
    if (language == "zh") listOf("段号", "用时_分钟", "长度_米") else listOf("leg", "minutes", "length_m")

/**
 * Adds to [project] a new layer [name] of lines: the [quickestPath] on foot
 * over raster [raster] (a single band of heights in metres, such as a DEM)
 * from each saved point feature of [layer] (a multipoint's first point) to
 * the next, in the order they were added, through the centres of the pixels
 * passed and ending on the points themselves, each leg a line with its number
 * from 1, its minutes (to a tenth) and its length in metres from pixel centre
 * to pixel centre (to the metre) in fields named in [language], in the
 * layer's CRS. It looks only within the box round the points, widened by half
 * its size and at least 10 pixels, cut to the raster and to [MAX_ZONE_PIXELS]
 * pixels. Like an imported layer it is saved at once and not undone; the
 * raster's file is only read. Throws [NotPoints] for a layer of lines or
 * areas, [TooFewPoints] for fewer than two points with a place, [NotHeights]
 * for a raster of colours, [NoCrs] when either does not say where it is,
 * [OffRaster] for a point off the raster or on no data, [TooManyPixels] when
 * the points are too far apart and [NoRoute] when no data cuts them off.
 */
fun routeLayer(project: Project, layer: String, raster: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val places = project.target(layer).store.features().mapNotNull { firstPosition(it.geometry) }
    if (places.size < 2) throw TooFewPoints("$layer has fewer than two points with a place")
    val grid = rasterGrid(found)
    val t = grid.transform
    val moved = Crs.transform(srs, grid.wkt, places.flatMap { listOf(it.first, it.second) }.toDoubleArray())
    val pixels = places.indices.map { k ->
        pixelOf(t, grid.width, grid.height, moved[2 * k], moved[2 * k + 1])?.let { (c, l) -> floor(c).toInt() to floor(l).toInt() }
            ?: throw OffRaster("point ${k + 1} of $layer is off $raster")
    }

    // The box round the points, widened, as far as the pixels allowed.
    val c0 = pixels.minOf { it.first }
    val c1 = pixels.maxOf { it.first }
    val l0 = pixels.minOf { it.second }
    val l1 = pixels.maxOf { it.second }
    var margin = maxOf(10, maxOf(c1 - c0, l1 - l0) / 2)
    fun box(m: Int) = intArrayOf((c0 - m).coerceAtLeast(0), (l0 - m).coerceAtLeast(0), (c1 + m).coerceAtMost(grid.width - 1), (l1 + m).coerceAtMost(grid.height - 1))
    fun size(b: IntArray) = (b[2] - b[0] + 1).toLong() * (b[3] - b[1] + 1)
    while (size(box(margin)) > MAX_ZONE_PIXELS && margin > 2) margin /= 2
    val window = box(margin)
    if (size(window) > MAX_ZONE_PIXELS) throw TooManyPixels(size(window))
    val width = window[2] - window[0] + 1
    val cells = (window[1]..window[3]).flatMap { l -> (window[0]..window[2]).map { c -> c + 0.5 to l + 0.5 } }
    val read = pixelReads(found, grid.noData, cells)
    for ((k, p) in pixels.withIndex()) {
        if (read[(p.second - window[1]) * width + p.first - window[0]] == null) throw OffRaster("point ${k + 1} of $layer is on no data")
    }

    // How big a pixel is on the ground, in the middle of the box.
    val mc = (window[0] + window[2]) / 2 + 0.5
    val ml = (window[1] + window[3]) / 2 + 0.5
    fun at(c: Double, l: Double) = listOf(t[0] + c * t[1] + l * t[2], t[3] + c * t[4] + l * t[5])
    val ground = Crs.transform(grid.wkt, Crs.LONGITUDE_LATITUDE, (at(mc, ml) + at(mc + 1, ml) + at(mc, ml + 1)).toDoubleArray())
    fun apart(q: Int): Double {
        val lat = (ground[1] + ground[2 * q + 1]) / 2 * PI / 180
        val east = (ground[2 * q] - ground[0]) * PI / 180 * cos(lat) * EARTH_RADIUS
        val north = (ground[2 * q + 1] - ground[1]) * PI / 180 * EARTH_RADIUS
        return hypot(east, north)
    }
    val dx = apart(1)
    val dy = apart(2)

    val (legField, minutesField, lengthField) = routeFields(language)
    val rows = (0 until pixels.size - 1).map { leg ->
        fun index(p: Pair<Int, Int>) = (p.second - window[1]) * width + p.first - window[0]
        val (path, minutes) = quickestPath(read, width, dx, dy, index(pixels[leg]), index(pixels[leg + 1]))
            ?: throw NoRoute("no data cuts point ${leg + 1} of $layer off from the next")
        val metres = path.zipWithNext().sumOf { (a, b) -> hypot((b % width - a % width) * dx, (b / width - a / width) * dy) }
        val inner = path.drop(1).dropLast(1).flatMap { at(it % width + window[0] + 0.5, it / width + window[1] + 0.5) }
        val xy = (listOf(moved[2 * leg], moved[2 * leg + 1]) + inner + listOf(moved[2 * leg + 2], moved[2 * leg + 3])).toDoubleArray()
        val back = Crs.transform(grid.wkt, srs, xy)
        val line: JsonObject = buildJsonObject {
            put("type", "LineString")
            put("coordinates", buildJsonArray { for (i in 0 until back.size / 2) add(buildJsonArray { add(JsonPrimitive(back[2 * i])); add(JsonPrimitive(back[2 * i + 1])) }) })
        }
        line to mapOf<String, JsonElement>(
            legField to JsonPrimitive(leg + 1),
            minutesField to JsonPrimitive(round(minutes * 10) / 10),
            lengthField to JsonPrimitive(round(metres)),
        )
    }
    val described = buildJsonArray {
        add(buildJsonObject { put("name", legField); put("type", "integer") })
        add(buildJsonObject { put("name", minutesField); put("type", "real") })
        add(buildJsonObject { put("name", lengthField); put("type", "real") })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name)
}
