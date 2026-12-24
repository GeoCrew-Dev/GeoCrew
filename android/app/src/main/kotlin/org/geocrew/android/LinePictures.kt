package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.style.Drawn
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.LineKind

/**
 * How the map draws broken lines: along each runs a picture of one round of
 * its strokes and gaps, for each look one. MapLibre has dash arrays too, but
 * drew no line at all with one on the emulators (Android 12 and 16), whether
 * its colour came from the feature or not.
 */
internal object LinePictures {
    /** The property that names a broken line's, or a broken edge's, picture. */
    const val PROPERTY = "_dashes"

    /** The picture along a line drawn as [look], or along the edge of an [area] drawn so; null for an unbroken one. */
    fun name(look: Drawn, area: Boolean): String? =
        if (look.line == LineKind.SOLID) null else "line:${look.line.key}:${look.width}:${Integer.toHexString(colour(look, area))}"

    private fun colour(look: Drawn, area: Boolean) = (look.stroke?.takeIf { area } ?: look.color).toArgb()

    /** Puts the picture of every broken line that [layer] (as the layer list gives it), drawn in [style], can have in [pictures]. */
    fun add(layer: JsonObject, style: LayerStyle, pictures: Pictures, density: Float) {
        val geometry = (layer["geometry"] as? JsonPrimitive)?.contentOrNull
        if (geometry == "POINT") return
        for (look in style.looks()) for (area in listOf(false, true)) name(look, area)?.let { pictures.add(it) { draw(look, colour(look, area), density) } }
    }

    // One round of the strokes and gaps: as high as the line is wide, for MapLibre repeats a picture across a line as well as along it.
    private fun draw(look: Drawn, color: Int, density: Float): Bitmap {
        val high = (look.width * density).roundToInt().coerceAtLeast(1)
        val bitmap = createBitmap((look.line.pattern.sum() * high).roundToInt().coerceAtLeast(2), high)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply { this.color = color }
        var at = 0f
        look.line.pattern.forEachIndexed { i, times ->
            val end = at + times * high
            if (i % 2 == 0) canvas.drawRect(at, 0f, end, high.toFloat(), paint)
            at = end
        }
        return bitmap
    }
}
