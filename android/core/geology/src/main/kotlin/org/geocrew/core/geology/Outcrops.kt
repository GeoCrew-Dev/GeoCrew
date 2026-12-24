package org.geocrew.core.geology

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

/**
 * Where a bed, a seam, a fault or any other plane should come out at the
 * surface: the places round a point it was measured at where the plane, taken
 * to go on straight, is as high as the ground.
 */
object Outcrops {
    /** The places the ground is asked at, in metres east and north of the point: a square grid [reach] metres or a little more to every side, [step] apart, one of them the point itself. */
    class Around(val reach: Double, step: Double) {
        val step: Double = max(step, reach / MOST_TO_A_SIDE)

        /** How many places lie to each side of the point: as far as [reach] or just past it, so that no line stops short of it. */
        private val sides = ceil(reach / this.step - 1e-9).toInt().coerceAtLeast(1)
        val across: Int = 2 * sides + 1
        val places: List<Xy> = List(across * across) { i -> Xy((i % across - sides) * this.step, (sides - i / across) * this.step) }

        internal fun grid(values: DoubleArray) = ValueGrid(-sides * step, sides * step, step, across, across, values, down = true)
    }

    private const val MOST_TO_A_SIDE = 125

    /**
     * The lines along which [plane], through the point at [height], meets the
     * ground, whose [heights] stand at the places of [around] (NaN where not
     * known), in metres east and north of the point; none farther off than
     * its reach.
     */
    fun lines(plane: Planes.Plane, height: Double, around: Around, heights: DoubleArray): List<List<Xy>> {
        require(heights.size == around.places.size) { "${heights.size} heights for ${around.places.size} places" }
        val dip = Math.toRadians(plane.dip)
        val way = Math.toRadians(plane.dipDirection ?: 0.0)
        // How far the ground stands above the plane, square to it: so upright planes are like any other.
        val above = DoubleArray(heights.size) { i ->
            val p = around.places[i]
            sin(dip) * (p.x * sin(way) + p.y * cos(way)) + cos(dip) * (heights[i] - height)
        }
        // Specks a pixel or two long are the unevenness of the heights, not an outcrop.
        return Isolines.at(around.grid(above), 0.0).flatMap { Isolines.withinCircle(it, around.reach) }.filter { line -> line.zipWithNext().sumOf { (a, b) -> hypot(b.x - a.x, b.y - a.y) } >= 2 * around.step }
    }
}

/** The plane through three places or, as near as may be, more; [off] is how far the farthest of them lies from it, in metres. */
class PlaneThrough private constructor(val plane: Planes.Plane, val off: Double) {
    companion object {
        /** Fewer of them, or nearly in a line, hold no one plane: these lie less than this share of their length to the sides of it. */
        private const val IN_LINE = 0.02

        /**
         * The plane [places] (east, north and up in metres) lie on, or null
         * when they are nearly in one line: the least change in a height would
         * turn it right round. Of more than three it is the one their distances
         * from are least, squared and summed.
         */
        fun of(places: List<DoubleArray>): PlaneThrough? {
            if (places.size < 3) return null
            val middle = DoubleArray(3) { k -> places.sumOf { it[k] } / places.size }
            val from = places.map { p -> DoubleArray(3) { p[it] - middle[it] } }
            val (least, between, most) = Planes.eigen(Planes.orientation(from)).also { if (it.last().first <= 0) return null }
            if (sqrt(max(between.first, 0.0) / most.first) < IN_LINE) return null
            var n = least.second
            // The side of it that looks up; an upright one has either.
            if (n[2] < 0) n = DoubleArray(3) { -n[it] }
            val dip = Math.toDegrees(kotlin.math.acos(n[2].coerceIn(-1.0, 1.0)))
            val direction = if (hypot(n[0], n[1]) < 1e-9) null else (Math.toDegrees(kotlin.math.atan2(n[0], n[1])) + 360) % 360
            return PlaneThrough(Planes.Plane(direction, if (direction == null) 0.0 else dip), from.maxOf { p -> kotlin.math.abs(p[0] * n[0] + p[1] * n[1] + p[2] * n[2]) })
        }
    }
}
