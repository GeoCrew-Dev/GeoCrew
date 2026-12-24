package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.ceil
import org.geocrew.core.project.maps.VectorStyle
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.SymbolLayer

/**
 * The names on vector tiles, as small pictures made from the phone's own
 * fonts, like the project's labels ([MapLabels]): MapLibre draws words only
 * from sets of letters it fetches, and those it was given from here never
 * showed on the emulator. It asks for a picture the first time a name comes
 * into view, and drops those out of use when they grow many.
 */
internal object BaseNames {
    private const val PREFIX = "place:"

    // Letters are drawn as large as any name gets, and shown smaller farther out.
    internal const val LETTERS = 16f

    /** What the picture of [words] in [color] is called, written along a line. */
    fun along(color: String, words: String) = "$PREFIX$color-$words"

    /** Has [view]'s map given the picture of each name it asks for. */
    fun serve(view: MapView, density: Float) {
        view.getMapAsync { map ->
            view.addOnStyleImageMissingListener { id ->
                val (color, lines) = read(id) ?: return@addOnStyleImageMissingListener
                map.style?.addImage(id, draw(lines, color, density))
            }
        }
    }

    /** Has [layer] write what the first of the fields [names] there says, by [rule]. */
    fun style(layer: SymbolLayer, rule: VectorStyle.Rule, names: List<String>) {
        layer.setFilter(Expression.any(*names.map { Expression.has(it) }.toTypedArray()))
        layer.setProperties(
            PropertyFactory.iconImage(
                Expression.concat(Expression.literal(PREFIX + rule.color + if (rule.along) "-" else "="), Expression.toString(Expression.coalesce(*names.map { Expression.get(it) }.toTypedArray()))),
            ),
            PropertyFactory.iconSize(
                Expression.interpolate(Expression.linear(), Expression.zoom(), *rule.width.map { (zoom, size) -> Expression.stop(zoom, size / LETTERS) }.toTypedArray()),
            ),
            // The names of roads and rivers are written along them; the schemas keep those in layers of their own.
            PropertyFactory.symbolPlacement(if (rule.along) Property.SYMBOL_PLACEMENT_LINE else Property.SYMBOL_PLACEMENT_POINT),
            PropertyFactory.iconKeepUpright(true),
            PropertyFactory.iconPadding(3f),
        )
    }

    // Worked out for each name, though it is the same for all: MapLibre drew no icon with an opacity that depends on nothing of
    // the feature's, as for the marks of conflicts. A layer shows only what has one of [names].
    fun opacity(opacity: Float, names: List<String>): PropertyValue<Expression> = PropertyFactory.iconOpacity(
        Expression.switchCase(Expression.any(*names.map { Expression.has(it) }.toTypedArray()), Expression.literal(opacity), Expression.literal(0f)),
    )

    /** The colour and the lines the picture called [id] shows; null for a picture that is no name. An empty name has no line. */
    internal fun read(id: String): Pair<String, List<String>>? {
        if (!id.startsWith(PREFIX)) return null
        val at = id.indexOfAny(charArrayOf('-', '='), PREFIX.length).takeIf { it > 0 } ?: return null
        val name = MapLabels.shown(id.substring(at + 1)) ?: return id.substring(PREFIX.length, at) to emptyList()
        return id.substring(PREFIX.length, at) to if (id[at] == '=') broken(name) else listOf(name)
    }

    // A long name in two lines, broken at the space nearest its middle: one written along a line stays whole.
    private fun broken(name: String): List<String> {
        if (name.length <= LONG) return listOf(name)
        val at = name.indices.filter { name[it] == ' ' }.minByOrNull { Math.abs(it - name.length / 2) } ?: return listOf(name)
        return listOf(name.take(at), name.drop(at + 1))
    }

    private fun draw(lines: List<String>, color: String, density: Float): Bitmap {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = LETTERS * density
            typeface = Typeface.DEFAULT
            this.color = Color.parseColor(color)
            textAlign = Paint.Align.CENTER
        }
        val halo = Paint(fill).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeJoin = Paint.Join.ROUND
            this.color = Color.WHITE
        }
        val margin = 2f * density
        val metrics = fill.fontMetrics
        val high = metrics.descent - metrics.ascent
        // An empty name gets a clear picture, so that it is not asked for again and again.
        val bitmap = Bitmap.createBitmap(
            ceil((lines.maxOfOrNull(fill::measureText) ?: 0f) + 2 * margin).toInt().coerceAtLeast(1),
            ceil(lines.size * high + 2 * margin).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(bitmap)
        for (paint in listOf(halo, fill)) lines.forEachIndexed { i, line -> canvas.drawText(line, bitmap.width / 2f, margin + i * high - metrics.ascent, paint) }
        return bitmap
    }

    private const val LONG = 18
}
