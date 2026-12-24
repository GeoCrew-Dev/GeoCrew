package org.geocrew.core.style

import kotlin.math.sqrt

/**
 * The shape a layer's points are drawn in, the same on the map, in the layer
 * list and in the style's preview. [outline] is its corners for a point of
 * size 1, x to the right and y down, none for a circle; each covers about as
 * much as the circle of that size, so that no layer looks bigger for its
 * shape alone. [key] names it in a style.
 */
enum class PointShape(val key: String, val outline: List<Pair<Float, Float>>) {
    CIRCLE("circle", emptyList()),
    SQUARE("square", listOf(-0.89f to -0.89f, 0.89f to -0.89f, 0.89f to 0.89f, -0.89f to 0.89f)),

    // Its middle, where the heights to its sides meet, is on the point.
    TRIANGLE("triangle", listOf(0f to -TRIANGLE_UP, TRIANGLE_UP * sqrt(3f) / 2 to TRIANGLE_UP / 2, -TRIANGLE_UP * sqrt(3f) / 2 to TRIANGLE_UP / 2)),
    DIAMOND("diamond", listOf(0f to -1.25f, 1.25f to 0f, 0f to 1.25f, -1.25f to 0f)),
    CROSS(
        "cross",
        listOf(
            -CROSS_HALF to -CROSS_REACH, CROSS_HALF to -CROSS_REACH, CROSS_HALF to -CROSS_HALF, CROSS_REACH to -CROSS_HALF, CROSS_REACH to CROSS_HALF, CROSS_HALF to CROSS_HALF,
            CROSS_HALF to CROSS_REACH, -CROSS_HALF to CROSS_REACH, -CROSS_HALF to CROSS_HALF, -CROSS_REACH to CROSS_HALF, -CROSS_REACH to -CROSS_HALF, -CROSS_HALF to -CROSS_HALF,
        ),
    ),
    ;

    /** How far right of the point it reaches, for a size of 1: where a label may start. */
    val right: Float = outline.maxOfOrNull { it.first } ?: 1f

    /** How far above the point it reaches, for a size of 1. */
    val up: Float = -(outline.minOfOrNull { it.second } ?: -1f)

    companion object {
        /** The shape a style names [key]: a circle for a style from before there were others, or one this app does not know. */
        fun of(key: String?): PointShape = entries.firstOrNull { it.key == key } ?: CIRCLE
    }
}

private const val TRIANGLE_UP = 1.4f
private const val CROSS_REACH = 1.3f
private const val CROSS_HALF = 0.45f
