package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Planes by their attitude: a dip direction (degrees clockwise from north,
 * null for a level plane, which has none) and a dip (degrees down from level),
 * worked with as their poles, unit vectors east, north and up.
 */
object Planes {
    /** A plane: [dipDirection] null only where [dip] is 0. */
    data class Plane(val dipDirection: Double?, val dip: Double)

    /** A mean plane of [count] planes, with Fisher's precision [k] and the half-angle [alpha95] in degrees of the cone the true mean lies in at 95% (each null where it cannot be had). */
    data class Mean(val plane: Plane, val count: Int, val k: Double?, val alpha95: Double?)

    /** A line by its [trend] (degrees clockwise from north) and [plunge] (degrees down). */
    data class Line(val trend: Double, val plunge: Double)

    /** Under this many degrees a dip reads as 0 to a tenth, and has no direction. */
    const val LEVEL = 0.05

    /**
     * The plane of [dipDirection] and [dip], or null when they make none: a
     * dip outside 0 to 90 or not a number, or a dip direction outside 0 to 360
     * or missing where the dip is not 0 (a level plane needs no direction).
     */
    fun of(dipDirection: Double?, dip: Double?): Plane? {
        if (dip == null || !(dip >= 0 && dip <= 90)) return null
        if (dip == 0.0) return Plane(null, 0.0)
        if (dipDirection == null || !(dipDirection >= 0 && dipDirection <= 360)) return null
        return Plane(dipDirection % 360, dip)
    }

    /** The pole of [plane] pointing down: plunging 90 less the dip, away from the way it dips. */
    fun pole(plane: Plane): DoubleArray {
        val plunge = Math.toRadians(90 - plane.dip)
        val trend = Math.toRadians((plane.dipDirection ?: 0.0) + 180)
        return doubleArrayOf(cos(plunge) * sin(trend), cos(plunge) * cos(trend), -sin(plunge))
    }

    /** The angle between two planes, 0 to 90 degrees. */
    fun between(a: Plane, b: Plane): Double = Math.toDegrees(acos(abs(dot(pole(a), pole(b))).coerceAtMost(1.0)))

    /** The plane whose pole is along [v] (either way), its dip direction null when it dips less than [LEVEL]. */
    fun planeOf(v: DoubleArray): Plane {
        val n = norm(v)
        val down = if (v[2] > 0) DoubleArray(3) { -v[it] / n } else DoubleArray(3) { v[it] / n }
        val dip = Math.toDegrees(acos((-down[2]).coerceIn(-1.0, 1.0)))
        if (dip < LEVEL) return Plane(null, 0.0)
        val trend = Math.toDegrees(atan2(down[0], down[1]))
        return Plane((trend + 180 + 360) % 360, dip)
    }

    /** The line along [v] (either way) plunging down; one that is level trends less than 180. */
    fun lineOf(v: DoubleArray): Line {
        val n = norm(v)
        var u = DoubleArray(3) { v[it] / n }
        if (u[2] > 0 || (abs(u[2]) < 1e-12 && Math.toDegrees(atan2(u[0], u[1])).let { (it + 360) % 360 } >= 180)) u = DoubleArray(3) { -u[it] }
        val plunge = Math.toDegrees(asin((-u[2]).coerceIn(-1.0, 1.0)))
        val trend = (Math.toDegrees(atan2(u[0], u[1])) + 360) % 360
        return Line(trend, plunge)
    }

    /**
     * The apparent dip in degrees of [plane] in a section running towards
     * [azimuth], and the way it dips along the section ([azimuth], or back
     * from it, below 360; null where it is level along the section):
     * tan apparent = tan dip × |cos(dip direction − azimuth)|.
     */
    fun apparentDip(plane: Plane, azimuth: Double): Pair<Double, Double?> {
        val dd = plane.dipDirection ?: return 0.0 to null
        val c = cos(Math.toRadians(dd - azimuth))
        if (plane.dip >= 90) return (if (abs(c) < 1e-12) 0.0 else 90.0) to (if (abs(c) < 1e-12) null else way(c, azimuth))
        val apparent = Math.toDegrees(atan(tan(Math.toRadians(plane.dip)) * abs(c)))
        return apparent to (if (apparent < LEVEL) null else way(c, azimuth))
    }

    private fun way(c: Double, azimuth: Double) = (if (c > 0) azimuth else azimuth + 180).let { ((it % 360) + 360) % 360 }

    /**
     * The mean of [planes]: their poles, which point either way, turned to
     * the side of the axis they lie most along (the largest eigenvector of
     * their orientation matrix) and summed, so planes dipping steeply either
     * way of the vertical meet; with Fisher's k = (N − 1) / (N − R) and
     * α95 = acos(1 − (N − R) / R × (20^(1/(N − 1)) − 1)) from the length R of
     * the sum (k null for planes all alike, both null for one plane). Null for
     * none, or poles that cancel out.
     */
    fun mean(planes: List<Plane>): Mean? {
        if (planes.isEmpty()) return null
        val poles = planes.map(::pole)
        val axis = eigen(orientation(poles)).last().second
        val sum = DoubleArray(3)
        for (p in poles) {
            val s = if (dot(p, axis) < 0) -1.0 else 1.0
            for (i in 0..2) sum[i] += s * p[i]
        }
        val r = norm(sum)
        if (r < 1e-9) return null
        val n = planes.size
        val k = if (n < 2 || n - r < 1e-12) null else (n - 1) / (n - r)
        val alpha = if (n < 2) null else {
            val x = 1 - (n - r) / r * (20.0.pow(1.0 / (n - 1)) - 1)
            if (x < -1) null else Math.toDegrees(acos(x.coerceAtMost(1.0)))
        }
        return Mean(planeOf(sum), n, k, alpha)
    }

    /** Why [foldAxis] finds no axis. */
    enum class NoAxis { TOO_FEW, ONE_LIMB }

    /**
     * The hinge of a fold from the [planes] of its limbs: the line they all
     * most nearly hold, the eigenvector of the smallest eigenvalue of the
     * orientation matrix of their poles (the π-axis). Only where the poles
     * spread along a girdle: the middle eigenvalue at least six times the
     * smallest and, per plane, at least 0.005, so limbs that dip about alike
     * (one limb) give none. [NoAxis] for fewer than two planes or one limb.
     */
    fun foldAxis(planes: List<Plane>): Pair<Line?, NoAxis?> {
        if (planes.size < 2) return null to NoAxis.TOO_FEW
        val values = eigen(orientation(planes.map(::pole)))
        val (least, axis) = values[0]
        val middle = values[1].first
        if (middle / planes.size < 0.005 || middle < 6 * least) return null to NoAxis.ONE_LIMB
        return lineOf(axis) to null
    }

    /** The orientation matrix of unit vectors [v]: the sum of each times itself. */
    fun orientation(v: List<DoubleArray>): Array<DoubleArray> {
        val m = Array(3) { DoubleArray(3) }
        for (p in v) for (i in 0..2) for (j in 0..2) m[i][j] += p[i] * p[j]
        return m
    }

    /** The eigenvalues of the symmetric 3×3 matrix [m] (rows), smallest first, each with its unit eigenvector, by Jacobi's rotations. */
    fun eigen(m: Array<DoubleArray>): List<Pair<Double, DoubleArray>> {
        val a = Array(3) { m[it].copyOf() }
        val v = Array(3) { i -> DoubleArray(3) { j -> if (i == j) 1.0 else 0.0 } }
        repeat(100) {
            var off = 0.0
            for (i in 0..2) for (j in 0..2) if (i != j) off += a[i][j] * a[i][j]
            if (off < 1e-30) return@repeat
            for (p in 0..1) for (q in p + 1..2) {
                if (abs(a[p][q]) < 1e-300) continue
                val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
                val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
                val c = 1 / sqrt(t * t + 1)
                val s = t * c
                for (k in 0..2) {
                    val akp = a[k][p]
                    val akq = a[k][q]
                    a[k][p] = c * akp - s * akq
                    a[k][q] = s * akp + c * akq
                }
                for (k in 0..2) {
                    val apk = a[p][k]
                    val aqk = a[q][k]
                    a[p][k] = c * apk - s * aqk
                    a[q][k] = s * apk + c * aqk
                }
                for (k in 0..2) {
                    val vkp = v[k][p]
                    val vkq = v[k][q]
                    v[k][p] = c * vkp - s * vkq
                    v[k][q] = s * vkp + c * vkq
                }
            }
        }
        return (0..2).map { i -> a[i][i] to DoubleArray(3) { k -> v[k][i] } }.sortedBy { it.first }
    }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(a: DoubleArray) = sqrt(dot(a, a))
}
