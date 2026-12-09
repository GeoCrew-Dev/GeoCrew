package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/** The most points that get a slope at once: each reads nine pixels. */
const val MAX_SLOPE_POINTS = 10_000

// The mean radius of the earth in metres, for the size of a pixel of a raster in degrees.
private const val MEAN_RADIUS = 6_371_008.8

/**
 * The slope in degrees and the aspect (the way the slope faces, in degrees
 * clockwise from the top of the raster, null on the flat) of the middle of
 * [z], the heights of 3 by 3 pixels row by row from the top left, the pixels
 * [dx] metres apart along a row and [dy] down a column, by Horn's method; null
 * when a height is missing or a size is not above 0.
 */
fun hornSlope(z: List<Double?>, dx: Double, dy: Double): Pair<Double, Double?>? {
    if (z.size != 9 || z.any { it == null } || !(dx > 0) || !(dy > 0)) return null
    val v = z.map { it!! }
    val a = v[0]
    val b = v[1]
    val c = v[2]
    val d = v[3]
    val f = v[5]
    val g = v[6]
    val h = v[7]
    val i = v[8]
    // How fast the height rises to the right and downwards.
    val right = ((c + 2 * f + i) - (a + 2 * d + g)) / (8 * dx)
    val down = ((g + 2 * h + i) - (a + 2 * b + c)) / (8 * dy)
    val slope = atan(hypot(right, down)) * 180 / PI
    if (right == 0.0 && down == 0.0) return slope to null
    // It faces the way it falls: left of the rise to the right, up the rise downwards.
    val aspect = (atan2(-right, down) * 180 / PI + 360) % 360
    return slope to aspect
}

/** The names, in [language], of the fields of slope and aspect, numbered against [taken] and each other. */
fun slopeFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") listOf("坡度", "坡向") else listOf("slope", "aspect")
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/**
 * Adds to [project] a new layer [name] of points: each saved point feature of
 * [layer], with its values and the slope and aspect of raster [raster] (a
 * single band of heights in metres, such as a DEM) at the pixel the point (a
 * multipoint's first point) lies in, from it and the eight round it by Horn's
 * method, in fields named in [language]: the slope in degrees, the aspect in
 * degrees clockwise from north the slope faces (from the top of the raster;
 * empty on the flat). Both are empty for a point off the raster, on its edge
 * or by a pixel with no data. In the layer's CRS. Like an imported layer it is
 * saved at once and not undone; the raster's file is only read. Gives the
 * layer and how many points got no slope. Throws [NotPoints] for a layer of
 * lines or areas, [NotHeights] for a raster of colours, [NoCrs] when either
 * does not say where it is and [TooManyPoints] past [MAX_SLOPE_POINTS].
 */
fun slopeLayer(project: Project, layer: String, raster: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = store.features()
    if (features.size > MAX_SLOPE_POINTS) throw TooManyPoints(features.size.toLong(), MAX_SLOPE_POINTS)
    val grid = rasterGrid(found)
    val t = grid.transform

    // The pixel each point lies in, when the eight round it are on the raster too.
    val xy = DoubleArray(features.size * 2) { Double.NaN }
    features.forEachIndexed { k, f -> firstPosition(f.geometry)?.let { (x, y) -> xy[2 * k] = x; xy[2 * k + 1] = y } }
    val moved = Crs.transform(srs, grid.wkt, xy)
    val pixels = features.indices.map { k ->
        pixelOf(t, grid.width, grid.height, moved[2 * k], moved[2 * k + 1])
            ?.let { (column, line) -> floor(column).toInt() to floor(line).toInt() }
            ?.takeIf { (c, l) -> c in 1..grid.width - 2 && l in 1..grid.height - 2 }
    }

    // How far apart the pixels are on the ground, from the places of those left and right, above and below.
    fun centre(c: Int, l: Int) = listOf(t[0] + (c + 0.5) * t[1] + (l + 0.5) * t[2], t[3] + (c + 0.5) * t[4] + (l + 0.5) * t[5])
    val on = pixels.indices.filter { pixels[it] != null }
    val sides = on.flatMap { k ->
        val (c, l) = pixels[k]!!
        centre(c - 1, l) + centre(c + 1, l) + centre(c, l - 1) + centre(c, l + 1)
    }.toDoubleArray()
    val ground = Crs.transform(grid.wkt, Crs.LONGITUDE_LATITUDE, sides)
    fun metres(p: Int, q: Int): Double {
        val lat = (ground[2 * p + 1] + ground[2 * q + 1]) / 2 * PI / 180
        val east = (ground[2 * q] - ground[2 * p]) * PI / 180 * cos(lat) * MEAN_RADIUS
        val north = (ground[2 * q + 1] - ground[2 * p + 1]) * PI / 180 * MEAN_RADIUS
        return hypot(east, north)
    }
    val read = pixelReads(
        found,
        grid.noData,
        on.flatMap { k ->
            val (c, l) = pixels[k]!!
            (-1..1).flatMap { dl -> (-1..1).map { dc -> c + dc + 0.5 to l + dl + 0.5 } }
        },
    )
    val slopes = arrayOfNulls<Pair<Double, Double?>>(features.size)
    on.forEachIndexed { n, k ->
        slopes[k] = hornSlope(read.subList(9 * n, 9 * n + 9), metres(4 * n, 4 * n + 1) / 2, metres(4 * n + 2, 4 * n + 3) / 2)
    }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (slope, aspect) = slopeFields(language, kept)
    val rows = features.mapIndexed { k, f ->
        val s = slopes[k]
        val added: Map<String, JsonElement> = mapOf(
            slope to (s?.first?.let { JsonPrimitive(it) } ?: JsonNull),
            aspect to (s?.second?.let { JsonPrimitive(it) } ?: JsonNull),
        )
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", slope); put("type", "real") })
        add(buildJsonObject { put("name", aspect); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name) to slopes.count { it == null }
}
