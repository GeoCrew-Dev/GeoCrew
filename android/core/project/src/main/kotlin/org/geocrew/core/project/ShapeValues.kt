package org.geocrew.core.project

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Shapes.Xy

/** What an expression's functions of a feature's shape come to ([Functions]): of [geometry] in longitude and latitude, unless said otherwise. */
object ShapeValues {
    /** A line's length in metres on the ellipsoid; null for anything else. */
    fun lineLength(geometry: JsonObject?): Double? = Shapes.lines(geometry).takeIf { it.isNotEmpty() }?.sumOf { Geodesic.length(it) }

    /** An area's size in square metres on the ellipsoid, holes taken out; null for anything else. */
    fun area(geometry: JsonObject?): Double? = Shapes.areas(geometry).takeIf { it.isNotEmpty() }?.sumOf { Areas.area(it) }

    /** The length of an area's edges in metres on the ellipsoid, holes' too; null for anything else. */
    fun perimeter(geometry: JsonObject?): Double? = Shapes.areas(geometry).takeIf { it.isNotEmpty() }?.sumOf { rings -> rings.sumOf { Geodesic.length(it) } }

    /** Where a point is, and the middle of a line, an area or several points ([Centres.centre]), in [geometry]'s own coordinates; null with no position. */
    fun middle(geometry: JsonObject?): Xy? = Centres.centre(geometry)

    /** A place on the feature: the point, or one near the middle that lies on the line or in the area. */
    fun place(geometry: JsonObject?): Xy? = Centres.on(geometry)

    /** Metres on the ellipsoid from the nearest place of [geometry] to [to]; 0 when it lies within an area; null with no position. */
    fun distanceTo(geometry: JsonObject?, to: Xy): Double? {
        if (!to.x.isFinite() || !to.y.isFinite()) return null
        // As flat round [to], in metres, to find which place is nearest; how far that is, on the ellipsoid.
        val latitude = Math.toRadians(to.y)
        val w = 1 - E2 * sin(latitude) * sin(latitude)
        val perY = Math.toRadians(1.0) * A * (1 - E2) / (w * sqrt(w))
        val perX = Math.toRadians(1.0) * A / sqrt(w) * cos(latitude)
        // The short way round, across the 180th meridian too.
        fun flat(p: Xy) = Xy((p.x - to.x + Across.turn(p.x, to.x)) * perX, (p.y - to.y) * perY)
        val areas = Shapes.areas(geometry)
        if (Shapes.inAreas(to, areas) || Shapes.inAreas(Xy(to.x + 360, to.y), areas) || Shapes.inAreas(Xy(to.x - 360, to.y), areas)) return 0.0
        var best = Double.POSITIVE_INFINITY
        var nearest: Xy? = null
        for (p in Shapes.points(geometry)) flat(p).let { hypot(it.x, it.y) }.let { d ->
            if (d < best) {
                best = d
                nearest = p
            }
        }
        for (line in Shapes.lines(geometry) + areas.flatten()) for ((a, b) in if (line.size == 1) listOf(line[0] to line[0]) else line.zipWithNext()) {
            val p = flat(a)
            val q = flat(b)
            val dx = q.x - p.x
            val dy = q.y - p.y
            val length2 = dx * dx + dy * dy
            val t = if (length2 == 0.0) 0.0 else (-(p.x * dx + p.y * dy) / length2).coerceIn(0.0, 1.0)
            val d = hypot(p.x + t * dx, p.y + t * dy)
            if (d < best) {
                best = d
                nearest = Xy(to.x + (p.x + t * dx) / perX, to.y + (p.y + t * dy) / perY)
            }
        }
        return nearest?.let { Geodesic.distance(it, to) }
    }

    /** The direction from the [middle] of [geometry] to [to], degrees clockwise from true north, 0 to 360; null with no position, or at the same spot. */
    fun azimuthTo(geometry: JsonObject?, to: Xy): Double? = middle(geometry)?.let { Geodesic.azimuth(it, to) }

    private object Across {
        fun turn(x: Double, near: Double): Double = if (x.isFinite()) 360 * Math.rint((near - x) / 360) else 0.0
    }

    private const val A = 6378137.0
    private const val F = 1 / 298.257223563
    private const val E2 = F * (2 - F)
}
