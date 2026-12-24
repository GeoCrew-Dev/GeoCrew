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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.style.Drawn
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.PointShape

/** What the style's page calls it. */
@get:StringRes
val PointShape.label: Int
    get() = when (this) {
        PointShape.CIRCLE -> R.string.shape_circle
        PointShape.SQUARE -> R.string.shape_square
        PointShape.TRIANGLE -> R.string.shape_triangle
        PointShape.DIAMOND -> R.string.shape_diamond
        PointShape.CROSS -> R.string.shape_cross
    }

/** The white rim round a point, in dp. */
internal const val POINT_RIM = 2f

/** Draws a point of [shape] at [center]: [radius] big, filled with [brush], in a rim [rim] wide of colour [round]; all in pixels. */
fun DrawScope.drawPoint(shape: PointShape, center: Offset, radius: Float, rim: Float, brush: Brush, round: Color = Color.White) {
    if (shape == PointShape.CIRCLE) {
        drawCircle(round, radius = radius + rim, center = center)
        drawCircle(brush, radius = radius, center = center)
        return
    }
    val path = Path().apply {
        shape.outline.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(center.x + x * radius, center.y + y * radius) else lineTo(center.x + x * radius, center.y + y * radius) }
        close()
    }
    if (round.alpha == 1f) drawPath(path, round)
    drawPath(path, round, style = Stroke(2 * rim, join = StrokeJoin.Round))
    drawPath(path, brush)
}

/** How the map's points are drawn when not every layer's are circles, which MapLibre draws by itself: as pictures, one for each look. */
internal object PointPictures {
    /** The property that names a point's picture. */
    const val PROPERTY = "_shape"

    /**
     * Whether the points of [layers] are drawn as pictures: when a layer that
     * shows has another shape than a circle, for all its points or some. Then those of all are, so that
     * the points of a layer lie over those of the layers below it, whichever
     * shapes they have.
     */
    fun wanted(layers: List<JsonObject>): Boolean = layers.any { l ->
        (l["visible"] as? JsonPrimitive)?.contentOrNull != "false" && styleOf(l, Color.Black).looks().any { it.shape != PointShape.CIRCLE }
    }

    /** The picture of a point drawn as [look]. */
    fun name(look: Drawn): String = "point:${look.shape.key}:${look.size}:${Integer.toHexString(look.color.toArgb())}" + (look.stroke?.let { ":" + Integer.toHexString(it.toArgb()) } ?: "")

    /** Puts the picture of every look a layer drawn in [style] can give a point in [pictures]. */
    fun add(style: LayerStyle, pictures: Pictures, density: Float) {
        for (look in style.looks()) pictures.add(name(look)) { draw(look, density) }
    }

    private fun draw(look: Drawn, density: Float): Bitmap {
        val (shape, size) = look.shape to look.size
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
            color = look.stroke?.toArgb() ?: android.graphics.Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2 * POINT_RIM * density
            strokeJoin = Paint.Join.ROUND
        })
        // The colour itself, not over the rim's inner half: a see-through one shows the map, as MapLibre's circles do.
        canvas.drawPath(outline, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = look.color.toArgb()
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        })
        return bitmap
    }
}
