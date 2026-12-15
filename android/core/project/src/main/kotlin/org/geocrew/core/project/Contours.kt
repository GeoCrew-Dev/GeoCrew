package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Sums for contouring a DEM before GDAL draws anything: how many levels an
 * interval makes, about how many vertices they come to, and how a band's
 * scale and offset (heights kept as whole numbers, say) turn into the
 * stored values to contour at and back.
 */
object Contours {
    /** The most vertices one run may make, about: more is too slow and too big for a phone. */
    const val MAX_VERTICES = 2_000_000L

    /**
     * How many levels at whole multiples of [interval] lie above [lowest] and
     * at or below [highest]. Heights below 0 count the same way, 0 among them.
     */
    fun levels(lowest: Double, highest: Double, interval: Double): Long {
        require(interval > 0 && interval.isFinite()) { "the interval is more than 0" }
        require(lowest.isFinite() && highest.isFinite()) { "the heights are numbers" }
        if (highest < lowest) return 0
        val top = floor(highest / interval)
        val bottom = floor(lowest / interval)
        return if (top - bottom >= Long.MAX_VALUE.toDouble()) Long.MAX_VALUE else (top - bottom).toLong()
    }

    /**
     * About how many vertices [levels] contours of a raster [width] by
     * [height] pixels come to: a contour that runs round the raster, or
     * across and back, passes some 2 (width + height) pixels, one vertex
     * where it crosses each. Rough ground makes more; a level that only
     * touches a corner fewer. Saturates rather than overflows.
     */
    fun vertices(width: Long, height: Long, levels: Long): Long {
        require(width >= 0 && height >= 0 && levels >= 0) { "sizes and levels are not below 0" }
        val estimate = levels.toDouble() * 2.0 * (width.toDouble() + height.toDouble())
        return if (estimate >= Long.MAX_VALUE.toDouble()) Long.MAX_VALUE else estimate.toLong()
    }

    /**
     * The lowest and highest heights of a band whose stored values run from
     * [min] to [max] and are read as value × [scale] + [offset]. A scale
     * below 0 turns them round.
     */
    fun heights(min: Double, max: Double, scale: Double, offset: Double): Pair<Double, Double> {
        require(scale != 0.0 && scale.isFinite() && offset.isFinite()) { "the scale is a number other than 0" }
        val a = min * scale + offset
        val b = max * scale + offset
        return minOf(a, b) to maxOf(a, b)
    }

    /**
     * The interval and offset to give GDAL, which contours stored values, so
     * that it draws at the heights that are multiples of [interval]: stored
     * value v is height v × [scale] + [offset], so height k × interval is
     * stored as (k × interval − offset) / scale, a level every
     * interval / |scale| from −offset / scale.
     */
    fun stored(interval: Double, scale: Double, offset: Double): Pair<Double, Double> {
        require(interval > 0 && interval.isFinite()) { "the interval is more than 0" }
        require(scale != 0.0 && scale.isFinite() && offset.isFinite()) { "the scale is a number other than 0" }
        return interval / abs(scale) to -offset / scale
    }

    /**
     * The height of a contour GDAL drew at stored value [value]: the multiple
     * of [interval] it stands for, exactly, so 0.1 × 1234 + 100 is 223.4 and
     * not 223.40000000000003.
     */
    fun height(value: Double, scale: Double, offset: Double, interval: Double): Double {
        val k = ((value * scale + offset) / interval).roundToLong()
        return k * interval
    }
}
