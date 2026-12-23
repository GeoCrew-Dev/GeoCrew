package org.geocrew.storage

import kotlin.math.floor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Pixels
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Slopes

/** The most points that get a slope at once: each reads nine pixels. */
const val MAX_SLOPE_POINTS = 10_000

/** A failure: [points] points, more than [most] at once. */
class TooManyPoints(val points: Int, val most: Int) : Exception("$points points, more than $most")

/**
 * Adds to [project] a new layer [name] of points: each saved point of
 * [layer] (a multipoint by its first), with its values and the slope and
 * aspect of raster [raster] (a single band of heights in metres, such as a
 * DEM, its scale and offset applied) at the pixel it lies in, from the eight
 * round it by Horn's method ([Slopes.horn]), the pixels' sizes on the ground
 * measured on the ellipsoid from their middles: the slope in degrees and the
 * aspect, the way the slope faces, in degrees clockwise from true north,
 * however the raster is laid (empty on the flat), in fields
 * slope_deg and aspect_deg or 坡度_度 and 坡向_度 by the phone's language.
 * Points off the raster (off_raster), on its edge pixels or next to a pixel
 * with no data (no_data) are kept with both empty and counted; lines and
 * areas (not_point) and features with no place (empty) are left out. Throws
 * [NotPoints] for a layer with no points, [NotHeights] for a raster of
 * colours, [NoCrs] when either does not say where it is and
 * [TooManyPoints] past [MAX_SLOPE_POINTS].
 */
fun slopeLayer(project: Project, layer: String, raster: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points").orNoShapes(own, features, "POINT")
    var empty = 0
    var notPoint = 0
    val points = features.filter { f ->
        when {
            Shapes.box(f.geometry) == null -> { empty++; false }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; false }
            else -> true
        }
    }
    if (points.size > MAX_SLOPE_POINTS) throw TooManyPoints(points.size, MAX_SLOPE_POINTS)
    val grid = rasterGrid(found)
    val t = grid.transform

    // The pixel each point lies in, null off the raster; one on the edge gets no slope, having no pixels all round.
    val pixels = pixelsOf(grid, srs, points.map { Shapes.points(it.geometry).firstOrNull() })
        .map { p -> p?.let { floor(it.x).toInt() to floor(it.y).toInt() } }
    val inner = pixels.map { p -> p?.takeIf { (c, l) -> c in 1..grid.width - 2 && l in 1..grid.height - 2 } }
    val blocks = inner.map { p -> p?.let { (c, l) -> (-1..1).flatMap { dl -> (-1..1).map { dc -> c + dc to l + dl } } } }
    val needed = blocks.filterNotNull().flatten().distinct()
    val read = needed.zip(pixelReads(found, grid, needed)).toMap()

    // How far apart the pixels are on the ground: between the middles of those left and right, above and below, halved.
    val sides = inner.filterNotNull().distinct().flatMap { (c, l) ->
        listOf(c to l, c - 1 to l, c + 1 to l, c to l - 1, c to l + 1)
    }.distinct()
    val middles = DoubleArray(sides.size * 2)
    sides.forEachIndexed { k, (c, l) -> Pixels.centre(t, c, l).let { middles[2 * k] = it.x; middles[2 * k + 1] = it.y } }
    val ground = Crs.transform(grid.wkt, Crs.LONGITUDE_LATITUDE, middles)
    val at = sides.indices.associate { k -> sides[k] to Shapes.Xy(ground[2 * k], ground[2 * k + 1]) }
    fun apart(a: Pair<Int, Int>, b: Pair<Int, Int>): Double {
        val p = at[a] ?: return Double.NaN
        val q = at[b] ?: return Double.NaN
        return if (p.x.isFinite() && p.y.isFinite() && q.x.isFinite() && q.y.isFinite()) Geodesic.distance(p, q) / 2 else Double.NaN
    }
    // Which way it is from the pixel before the middle one to the one after, at the middle: halfway between the way to the one and away from the other.
    fun towards(middle: Pair<Int, Int>, after: Pair<Int, Int>, before: Pair<Int, Int>): Double? {
        val m = at[middle] ?: return null
        val to = at[after]?.let { Geodesic.azimuth(m, it) }?.takeIf { it.isFinite() } ?: return null
        val from = at[before]?.let { Geodesic.azimuth(m, it) }?.takeIf { it.isFinite() } ?: return null
        return to + Math.IEEEremainder(from + 180 - to, 360.0) / 2
    }
    val slopes = blocks.indices.map { i ->
        LongWork.check()
        val block = blocks[i] ?: return@map null
        val (c, l) = inner[i]!!
        val right = towards(c to l, c + 1 to l, c - 1 to l) ?: return@map null
        val below = towards(c to l, c to l + 1, c to l - 1) ?: return@map null
        Slopes.horn(block.map { read[it] }, apart(c - 1 to l, c + 1 to l), apart(c to l - 1, c to l + 1), right, below)
    }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val taken = kept.toMutableSet()
    val zh = chinese()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val slopeName = field("slope_deg", "坡度_度")
    val aspectName = field("aspect_deg", "坡向_度")
    val rows = points.mapIndexed { i, f ->
        val s = slopes[i]
        val added: Map<String, JsonElement> = mapOf(
            slopeName to (s?.first?.let { JsonPrimitive(it) } ?: JsonNull),
            aspectName to (s?.second?.let { JsonPrimitive(it) } ?: JsonNull),
        )
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val off = pixels.count { it == null }
    val counts = mapOf(
        ToolResult.OFF_RASTER to off,
        ToolResult.NO_DATA to slopes.count { it == null } - off,
        ToolResult.NOT_POINT to notPoint,
        ToolResult.EMPTY to empty,
    )
    return Made(
        importRows(project, own.geometry ?: "POINT", srs, fields + Field(slopeName, FieldType.REAL) + Field(aspectName, FieldType.REAL), rows, name),
        counts.values.sum(),
        counts.filterValues { it > 0 }.keys.firstOrNull(),
    )
}
