package org.geocrew.android.walk.gis

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/** For now only: which ways of drawing a dashed line MapLibre really draws, written into the log of the run (notes.txt). Goes once a way is chosen. */
class DashProbeWalk : Walk() {
    @Test
    fun ways() {
        assumeTrue(look == Look.EN_LIGHT || look == Look.ZH_DARK)
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        val ways = listOf("solid", "dash", "dash-data-colour", "pattern", "pattern-data", "symbols", "symbols-spaced", "dash-round")
        fun at(i: Int) = Sample.LATITUDE + 0.002 + i * 0.0022
        val (west, east) = Sample.LONGITUDE + 0.002 to Sample.LONGITUDE + 0.026
        onMap { _, map ->
            val style = map.style!!
            val density = Phone.context.resources.displayMetrics.density
            // A dash of 8 dp and a gap of 6.
            fun picture(name: String, gap: Float) = style.addImage(name, Bitmap.createBitmap(((8 + gap) * density).toInt(), (3 * density).toInt(), Bitmap.Config.ARGB_8888).also {
                it.density = Phone.context.resources.displayMetrics.densityDpi
                Canvas(it).drawRect(0f, 0f, 8 * density, 3 * density, Paint().apply { color = Color.MAGENTA })
            })
            picture("probe", 6f)
            picture("probe-dash", 0f)
            ways.forEachIndexed { i, way ->
                val id = "probe-$way"
                style.addSource(GeoJsonSource(id, """{"type": "Feature", "properties": {"c": "#ff00ff", "p": "probe", "d": "probe-dash"}, "geometry": {"type": "LineString", "coordinates": [[$west, ${at(i)}], [$east, ${at(i)}]]}}"""))
                val magenta = PropertyFactory.lineColor("#ff00ff")
                val wide = PropertyFactory.lineWidth(3f)
                style.addLayer(
                    when (way) {
                        "solid" -> LineLayer(id, id).withProperties(magenta, wide)
                        "dash" -> LineLayer(id, id).withProperties(magenta, wide, PropertyFactory.lineDasharray(arrayOf(3f, 2f)))
                        "dash-round" -> LineLayer(id, id).withProperties(magenta, wide, PropertyFactory.lineDasharray(arrayOf(3f, 3f)), PropertyFactory.lineCap(Property.LINE_CAP_ROUND))
                        "dash-data-colour" -> LineLayer(id, id).withProperties(PropertyFactory.lineColor(Expression.get("c")), wide, PropertyFactory.lineDasharray(arrayOf(3f, 2f)))
                        "pattern" -> LineLayer(id, id).withProperties(PropertyFactory.linePattern("probe"), wide)
                        "pattern-data" -> LineLayer(id, id).withProperties(PropertyFactory.linePattern(Expression.get("p")), wide)
                        else -> SymbolLayer(id, id).withProperties(
                            PropertyFactory.iconImage(Expression.get(if (way == "symbols") "p" else "d")), PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                            PropertyFactory.symbolSpacing(if (way == "symbols") 1f else 14f), PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
                            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                        )
                    },
                )
            }
        }
        shot("ways")
        Thread.sleep(2_000)
        val lines = ways.mapIndexed { i, way ->
            val ends = onMap { view, map ->
                val corner = IntArray(2).also(view::getLocationOnScreen)
                listOf(west, east).map { x -> map.projection.toScreenLocation(LatLng(at(i), x)).let { it.x + corner[0] to it.y + corner[1] } }
            }
            val screen = Phone.automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
            val row = ends[0].second.toInt().coerceIn(0, screen.height - 1)
            val on = (ends[0].first.toInt().coerceAtLeast(0)..ends[1].first.toInt().coerceAtMost(screen.width - 1)).map { x ->
                (-3..3).any { dy -> screen.getPixel(x, (row + dy).coerceIn(0, screen.height - 1)).let { Color.red(it) > 200 && Color.green(it) < 90 && Color.blue(it) > 200 } }
            }
            "$way: ${on.count { it }} of ${on.size} columns, ${on.zipWithNext().count { (a, b) -> a != b }} changes, at y $row"
        }
        Phone.write("$FOLDER/${look.folder}/DashProbe/notes.txt", lines.joinToString("\n", postfix = "\n").encodeToByteArray())
    }
}
