package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** How steep the ground is from a 3 by 3 block of heights. */
object Slopes {
    /**
     * The slope in degrees and the aspect (the way the slope faces, the way
     * it falls, in degrees clockwise from north; null on the flat) of the
     * middle of [z], the heights of 3 by 3 pixels row by row from the top
     * left, the pixels [dx] apart along a row and [dy] down a column on the
     * ground, by Horn's method (the middle height itself is not used). Along
     * a row goes towards [right] and down a column towards [below], in degrees
     * clockwise from north: 90 and 180 for a raster laid north up. Null when a
     * height is missing or not a number, a size is not above 0, or rows and
     * columns run the same way.
     */
    fun horn(z: List<Double?>, dx: Double, dy: Double, right: Double = 90.0, below: Double = 180.0): Pair<Double, Double?>? {
        if (z.size != 9 || z.any { it == null || !it.isFinite() } || !(dx > 0 && dx.isFinite()) || !(dy > 0 && dy.isFinite())) return null
        val v = z.map { it!! }
        // How fast the height rises along a row and down a column.
        val along = ((v[2] + 2 * v[5] + v[8]) - (v[0] + 2 * v[3] + v[6])) / (8 * dx)
        val down = ((v[6] + 2 * v[7] + v[8]) - (v[0] + 2 * v[1] + v[2])) / (8 * dy)
        // How fast it rises to the east and to the north: the two that give those along the row's way and the column's.
        val (re, rn) = sin(right * PI / 180) to cos(right * PI / 180)
        val (be, bn) = sin(below * PI / 180) to cos(below * PI / 180)
        val across = re * bn - rn * be
        if (!(abs(across) > 1e-6)) return null
        val east = (along * bn - down * rn) / across
        val north = (down * re - along * be) / across
        val slope = atan(hypot(east, north)) * 180 / PI
        if (along == 0.0 && down == 0.0) return slope to null
        // It faces the way it falls.
        val aspect = (atan2(-east, -north) * 180 / PI + 360) % 360
        return slope to aspect
    }
}
