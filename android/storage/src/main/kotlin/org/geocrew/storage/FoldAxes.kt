package org.geocrew.storage

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The eigenvalues of the symmetric 3×3 matrix [m] (rows), smallest first,
 * each with its unit eigenvector, by Jacobi's rotations.
 */
fun symmetricEigen(m: Array<DoubleArray>): List<Pair<Double, DoubleArray>> {
    val a = Array(3) { i -> m[i].copyOf() }
    val v = Array(3) { i -> DoubleArray(3) { j -> if (i == j) 1.0 else 0.0 } }
    repeat(50) {
        val off = abs(a[0][1]) + abs(a[0][2]) + abs(a[1][2])
        if (off < 1e-15) return@repeat
        for ((p, q) in listOf(0 to 1, 0 to 2, 1 to 2)) {
            if (abs(a[p][q]) < 1e-18) continue
            val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
            val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
            val c = 1 / sqrt(t * t + 1)
            val s = t * c
            for (k in 0..2) {
                val kp = a[k][p]
                val kq = a[k][q]
                a[k][p] = c * kp - s * kq
                a[k][q] = s * kp + c * kq
            }
            for (k in 0..2) {
                val pk = a[p][k]
                val qk = a[q][k]
                a[p][k] = c * pk - s * qk
                a[q][k] = s * pk + c * qk
            }
            for (k in 0..2) {
                val kp = v[k][p]
                val kq = v[k][q]
                v[k][p] = c * kp - s * kq
                v[k][q] = s * kp + c * kq
            }
        }
    }
    return (0..2).map { j -> a[j][j] to DoubleArray(3) { v[it][j] } }.sortedBy { it.first }
}

/**
 * The π-axis of [planes] ((dip direction, dip) in degrees): the line the
 * planes most nearly all contain, as a fold's hinge is contained by the beds
 * folded round it, found as the eigenvector of the least eigenvalue of the
 * orientation matrix of their poles. Gives (trend, plunge) in degrees, plunging
 * down (a level axis trends less than 180). Null for fewer than two planes or
 * planes all about parallel, which contain no one line.
 */
fun foldAxis(planes: List<Pair<Double, Double>>): DoubleArray? {
    if (planes.size < 2) return null
    val t = Array(3) { DoubleArray(3) }
    for ((direction, dip) in planes) {
        val trend = Math.toRadians(direction + 180)
        val plunge = Math.toRadians(90 - dip)
        val p = doubleArrayOf(cos(plunge) * cos(trend), cos(plunge) * sin(trend), sin(plunge))
        for (i in 0..2) for (j in 0..2) t[i][j] += p[i] * p[j]
    }
    val eigen = symmetricEigen(t)
    if (eigen[1].first - eigen[0].first < 1e-6 * planes.size) return null
    var axis = eigen[0].second
    if (axis[2] < 0) axis = DoubleArray(3) { -axis[it] }
    val plunge = Math.toDegrees(asin(axis[2].coerceIn(-1.0, 1.0)))
    var trend = (Math.toDegrees(atan2(axis[1], axis[0])) + 360) % 360
    if (plunge < 1e-6 && trend >= 180 - 1e-9) trend -= 180
    if (trend < 0 || trend > 360 - 1e-9) trend = 0.0
    return doubleArrayOf(trend, plunge.coerceAtLeast(0.0))
}

/** The names, in [language], of the fields of a π-axis; numbered against [by] and each other. */
fun foldAxisFields(language: String, by: String?): List<String> =
    freeFields(if (language == "zh") listOf("产状数", "枢纽倾伏向", "枢纽倾伏角") else listOf("attitudes", "axis_trend", "axis_plunge"), by)

/**
 * Adds to [project] a new layer [name] of points: the [foldAxis] of the planes
 * of fields [dipDirection] and [dip] of the saved features of [layer], of all
 * of them or of those of each value of field [by], at the middle of them, with
 * the number of planes and the axis's trend and plunge (to a tenth; empty
 * where there is none) in fields named in [language]. Gives the layer and how
 * many features were left out, as [attitudeGroupLayer] does.
 */
fun foldAxisLayer(project: Project, layer: String, dipDirection: String, dip: String, by: String?, name: String, language: String): Pair<Project.Layer, Int> {
    val named = foldAxisFields(language, by)
    return attitudeGroupLayer(project, layer, dipDirection, dip, by, name, named.first(), named.drop(1)) { planes ->
        val axis = foldAxis(planes)
        listOf(tenthOf(axis?.get(0)), tenthOf(axis?.get(1)))
    }
}
