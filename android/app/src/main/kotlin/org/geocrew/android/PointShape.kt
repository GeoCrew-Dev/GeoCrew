package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.annotation.StringRes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.core.graphics.createBitmap
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The shape a layer's points are drawn in, the same on the map, in the layer
 * list and in the style's preview. [outline] is its corners for a point of
 * size 1, x to the right and y down, none for a circle; each covers about as
 * much as the circle of that size, so that no layer looks bigger for its
 * shape alone. [key] names it in a style.
 */
enum class PointShape(val key: String, @StringRes val label: Int, val outline: List<Pair<Float, Float>>) {
    CIRCLE("circle", R.string.shape_circle, emptyList()),
    SQUARE("square", R.string.shape_square, listOf(-0.89f to -0.89f, 0.89f to -0.89f, 0.89f to 0.89f, -0.89f to 0.89f)),

    // Its middle, where the heights to its sides meet, is on the point.
    TRIANGLE("triangle", R.string.shape_triangle, listOf(0f to -TRIANGLE_UP, TRIANGLE_UP * sqrt(3f) / 2 to TRIANGLE_UP / 2, -TRIANGLE_UP * sqrt(3f) / 2 to TRIANGLE_UP / 2)),
    DIAMOND("diamond", R.string.shape_diamond, listOf(0f to -1.25f, 1.25f to 0f, 0f to 1.25f, -1.25f to 0f)),
    CROSS(
        "cross", R.string.shape_cross,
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

/** The white rim round a point, in dp. */
internal const val POINT_RIM = 2f

/** Draws a point of [shape] at [center]: [radius] big, filled with [brush], in a white rim [rim] wide; all in pixels. */
fun DrawScope.drawPoint(shape: PointShape, center: Offset, radius: Float, rim: Float, brush: Brush) {
    if (shape == PointShape.CIRCLE) {
        drawCircle(Color.White, radius = radius + rim, center = center)
        drawCircle(brush, radius = radius, center = center)
        return
    }
    val path = Path().apply {
        shape.outline.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(center.x + x * radius, center.y + y * radius) else lineTo(center.x + x * radius, center.y + y * radius) }
        close()
    }
    drawPath(path, Color.White)
    drawPath(path, Color.White, style = Stroke(2 * rim, join = StrokeJoin.Round))
    drawPath(path, brush)
}

/** How the map's points are drawn when not every layer's are circles, which MapLibre draws by itself: as pictures, one for each look. */
internal object PointPictures {
    /** The property that names a point's picture. */
    const val PROPERTY = "_shape"

    /**
     * Whether the points of [layers] are drawn as pictures: when a layer that
     * shows has another shape than a circle. Then those of all are, so that
     * the points of a layer lie over those of the layers below it, whichever
     * shapes they have.
     */
    fun wanted(layers: List<JsonObject>): Boolean = layers.any { l ->
        (l["visible"] as? JsonPrimitive)?.contentOrNull != "false" && styleOf(l, Color.Black).shape != PointShape.CIRCLE
    }

    /** The picture of a point of [shape], [size] dp big, in [color] (ARGB). */
    fun name(shape: PointShape, size: Float, color: Int): String = "point:${shape.key}:$size:${Integer.toHexString(color)}"

    /** Puts the picture of every look a layer drawn in [style] can give a point in [pictures]. */
    fun add(style: LayerStyle, pictures: Pictures, density: Float) {
        for ((color, size) in style.pointLooks()) pictures.add(name(style.shape, size, color)) { draw(style.shape, size, color, density) }
    }

    private fun draw(shape: PointShape, size: Float, color: Int, density: Float): Bitmap {
        val reach = (shape.outline.flatMap { listOf(it.first, it.second) }.maxOfOrNull { kotlin.math.abs(it) } ?: 1f) * size + POINT_RIM + 1
        val side = 2 * ceil(reach * density).toInt()
        val bitmap = createBitmap(side, side)
        val canvas = Canvas(bitmap)
        val c = side / 2f
        val r = size * density
        val outline = android.graphics.Path().apply {
            if (shape == PointShape.CIRCLE) addCircle(c, c, r, android.graphics.Path.Direction.CW)
            shape.outline.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(c + x * r, c + y * r) else lineTo(c + x * r, c + y * r) }
            close()
        }
        canvas.drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = android.graphics.Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2 * POINT_RIM * density
            strokeJoin = Paint.Join.ROUND
        })
        // The colour itself, not over the rim's inner half: a see-through one shows the map, as MapLibre's circles do.
        canvas.drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        })
        return bitmap
    }
}
