package org.geocrew.core.geology

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

/**
 * Directions on the lower half of a sphere laid flat in a circle of radius 1
 * about (0, 0), x to the east and y to the north. Directions are vectors east,
 * north and up, as [Planes] has them; one that points up counts as its other end.
 */
object Stereonet {
    /** How the half sphere is laid flat: keeping areas (Schmidt's net), for densities, or angles (Wulff's), for measuring. */
    enum class Net { EQUAL_AREA, EQUAL_ANGLE }

    /**
     * Where the line along [v] lies: equal area √2 sin((90° − plunge) / 2)
     * from the middle, equal angle tan((90° − plunge) / 2), toward its trend.
     */
    fun place(v: DoubleArray, net: Net): Xy {
        val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        val s = if (v[2] > 0) -1 / n else 1 / n
        val east = v[0] * s
        val north = v[1] * s
        val down = -v[2] * s
        val flat = hypot(east, north)
        if (flat < 1e-15) return Xy(0.0, 0.0)
        val r = when (net) {
            Net.EQUAL_AREA -> sqrt((1 - down).coerceAtLeast(0.0))
            Net.EQUAL_ANGLE -> flat / (1 + down)
        }
        return Xy(r * east / flat, r * north / flat)
    }

    /** The unit vector that lies at [p]; a little outside the circle, one that points up. */
    fun direction(p: Xy, net: Net): DoubleArray {
        val r = hypot(p.x, p.y)
        if (r < 1e-15) return doubleArrayOf(0.0, 0.0, -1.0)
        val down = when (net) {
            Net.EQUAL_AREA -> 1 - r * r
            Net.EQUAL_ANGLE -> (1 - r * r) / (1 + r * r)
        }
        val flat = sqrt((1 - down * down).coerceAtLeast(0.0))
        return doubleArrayOf(flat * p.x / r, flat * p.y / r, -down)
    }

    /** The unit vector of a line plunging [plunge] toward [trend]. */
    fun line(trend: Double, plunge: Double): DoubleArray {
        val t = Math.toRadians(trend)
        val p = Math.toRadians(plunge)
        return doubleArrayOf(cos(p) * sin(t), cos(p) * cos(t), -sin(p))
    }

    /** The great circle of [plane], from one end of its strike to the other, every [every] degrees of rake. */
    fun greatCircle(plane: Planes.Plane, net: Net, every: Double = 3.0): List<Xy> {
        // Dip direction 0 for a level plane: any strike will do, it goes round half the rim.
        val strike = line((plane.dipDirection ?: 0.0) - 90, 0.0)
        val down = line(plane.dipDirection ?: 0.0, plane.dip)
        val steps = maxOf(2, Math.round(180 / every).toInt())
        return (0..steps).map { i ->
            val a = Math.PI * i / steps
            val v = DoubleArray(3) { cos(a) * strike[it] + sin(a) * down[it] }
            if (i == 0 || i == steps) v[2] = 0.0
            // The two ends stand opposite on the rim, as they are: a level line has two.
            place(v, net)
        }
    }

    /** The small circle of the lines [angle] degrees from north, from the east rim to the west one: a net's cross lines. */
    fun smallCircle(angle: Double, net: Net, every: Double = 5.0): List<Xy> {
        val a = Math.toRadians(angle)
        val steps = maxOf(2, Math.round(180 / every).toInt())
        return (0..steps).map { i ->
            val t = Math.PI * i / steps
            place(doubleArrayOf(sin(a) * cos(t), cos(a), if (i == 0 || i == steps) 0.0 else -sin(a) * sin(t)), net)
        }
    }

    /** How the density of directions is reckoned. */
    enum class Density {
        /** The share in percent of all the directions that lies in a circle of 1% of the half sphere about each place (Schmidt's 1% circle). */
        PERCENT,

        /**
         * Kamb's (1959), smoothed as Vollmer (1995) does: each direction
         * counts by exp(f (cos θ − 1)), f = 2 (1 + n / 9), θ how far off it
         * is; in standard deviations of what directions spread evenly would come to.
         */
        KAMB,
    }

    /** What part of the half sphere [Density.PERCENT] counts in. */
    const val SHARE = 0.01

    /**
     * The density of [directions] (unit vectors, either end of a line) on a
     * grid that reaches a little past the circle of [net], [cells] along each
     * way. [look] is asked now and then whether to go on.
     */
    fun density(directions: List<DoubleArray>, net: Net, kind: Density, cells: Int = 100, look: () -> Unit = {}): ValueGrid {
        val reach = 1.08
        val step = 2 * reach / cells
        val side = cells + 1
        val n = directions.size
        val xs = DoubleArray(n) { directions[it][0] }
        val ys = DoubleArray(n) { directions[it][1] }
        val zs = DoubleArray(n) { directions[it][2] }
        val values = DoubleArray(side * side)
        for (r in 0 until side) {
            look()
            for (c in 0 until side) {
                val at = Xy(-reach + c * step, -reach + r * step)
                // Far corners show nothing.
                if (hypot(at.x, at.y) > reach + step) continue
                values[r * side + c] = density(xs, ys, zs, direction(at, net), kind)
            }
        }
        return ValueGrid(-reach, -reach, step, side, side, values)
    }

    /** The density of [directions] about [at]. */
    fun densityAt(directions: List<DoubleArray>, at: DoubleArray, kind: Density): Double =
        density(DoubleArray(directions.size) { directions[it][0] }, DoubleArray(directions.size) { directions[it][1] }, DoubleArray(directions.size) { directions[it][2] }, at, kind)

    private fun density(xs: DoubleArray, ys: DoubleArray, zs: DoubleArray, at: DoubleArray, kind: Density): Double {
        val n = xs.size
        if (n == 0) return 0.0
        return when (kind) {
            Density.PERCENT -> {
                var inside = 0
                for (i in 0 until n) if (abs(xs[i] * at[0] + ys[i] * at[1] + zs[i] * at[2]) >= 1 - SHARE) inside++
                100.0 * inside / n
            }
            Density.KAMB -> {
                val f = 2 * (1 + n / (SIGMA * SIGMA))
                var sum = 0.0
                for (i in 0 until n) {
                    val e = f * (abs(xs[i] * at[0] + ys[i] * at[1] + zs[i] * at[2]) - 1)
                    // What is under a millionth is not worth working out.
                    if (e > -14) sum += exp(e)
                }
                ((sum - 0.5) / sqrt(n * (f / 2 - 1) / (f * f))).coerceAtLeast(0.0)
            }
        }
    }

    // Kamb's counting circle holds as many as lie three standard deviations off.
    private const val SIGMA = 3.0
}
