package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import java.util.Locale
import kotlin.math.floor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.geology.FigurePaper
import org.geocrew.core.geology.RockPatterns
import org.geocrew.core.geology.fill
import org.geocrew.core.project.MapDrawing
import org.geocrew.core.project.Paper
import org.geocrew.core.project.PrintFeature
import org.geocrew.core.project.PrintLook
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.LineMark
import org.geocrew.core.style.PointShape
import org.geocrew.core.style.StyleRange
import org.geocrew.core.style.StyleRule
import org.geocrew.core.style.rangeOf
import org.geocrew.core.style.ruleOf

// What a map on paper (ADR 0006, MapPrint) takes from the phone's: the projection for the place, the layers by their
// styles, and a canvas to draw on.

/**
 * The CRS a map of the place at [longitude] and [latitude] is drawn in: in
 * China the 3-degree Gauss-Kruger zone of CGCS2000, without the zone's number
 * in the eastings; elsewhere the UTM zone. Null near the poles, where UTM ends.
 */
internal fun paperCrs(longitude: Double, latitude: Double): String? {
    if (latitude < -80 || latitude > 84 || longitude < -180 || longitude > 180) return null
    if (latitude in 3.0..54.0) gaussKruger3(longitude, false)?.let { return "EPSG:${it.first}" }
    val zone = (floor((longitude + 180) / 6).toInt() + 1).coerceIn(1, 60)
    return "EPSG:${(if (latitude >= 0) 32600 else 32700) + zone}"
}

/** A layer as a map for paper shows it: its features, and what of its style they show, for the legend. */
internal class PrintedLayer(val features: List<PrintFeature>, val legend: List<Pair<String, PrintLook>>)

/** What of [layer] with its features in [collection] shows in [ground], all at once, by a [LayerPrinter]. */
internal fun printedLayer(layer: JsonObject, collection: JsonObject, ground: Box, zoom: Double, range: (StyleRange) -> String, rule: (StyleRule) -> String): PrintedLayer =
    LayerPrinter(layer, zoom, range, rule).let { PrintedLayer(it.take(collection, ground), it.legend()) }

/**
 * Makes of the features of [layer] (as project.current lists it) what a map
 * for paper shows of them, drawn as on the phone at [zoom]: colours, sizes,
 * names and attitudes by its style, sizes in dp as the millimetres they are.
 * White names, made for imagery, are dark on paper. The features come a few
 * at a time ([take]), and the [legend] is of all that came. [range] words a
 * range of a graduated style, and [rule] a rule of a style by rules.
 */
internal class LayerPrinter(private val layer: JsonObject, private val zoom: Double, private val range: (StyleRange) -> String, private val rule: (StyleRule) -> String) {
    private val name = (layer["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private val style = styleOf(layer, layerColor(madeIndex(layer)))
    private val opacity = (layer["opacity"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
    private val ownColor = style.labelColor.toArgb()

    // Letters and what is round them as the style says, or as they read best on paper.
    private val halo = style.labelHalo?.toArgb()?.takeIf { it ushr 24 != 0 }
    private val labelColor = if (halo != null || MapLabels.haloFor(ownColor) == android.graphics.Color.WHITE) ownColor else MapDrawing.INK
    private val labelHalo = if (style.labelHalo == null) MapDrawing.WHITE else halo
    private val offset = Xy(style.labelOffset.first * MapDrawing.MM_PER_DP, style.labelOffset.second * MapDrawing.MM_PER_DP)
    private val outlines = PointShape.entries.associateWith { s -> s.outline.map { (x, y) -> Xy(x.toDouble(), y.toDouble()) } }
    private val seen = HashMap<Any?, PrintLook>()

    /** Those of [collection], in the map's metres, that show in [ground]. */
    fun take(collection: JsonObject, ground: Box): List<PrintFeature> {
        val label = labelWords(style, collection)?.takeIf { style.labelZoom <= zoom }
        val attitude = if (style.attitude && (layer["geometry"] as? JsonPrimitive)?.contentOrNull == "POINT") attitudeFields(formFields(collection)) else null
        return (collection["features"] as? JsonArray).orEmpty().mapNotNull { f ->
            val geometry = (f as? JsonObject)?.get("geometry") as? JsonObject ?: return@mapNotNull null
            if (Shapes.box(geometry)?.meets(ground) != true) return@mapNotNull null
            val properties = f["properties"] as? JsonObject
            val by = ruleOf(f)
            val drawn = lookOf(Shapes.kind(geometry) ?: Shapes.AREA, properties, by)
            seen.putIfAbsent(classOf(style, properties, by), drawn)
            val mark = attitude?.let { MapLabels.attitudeOf(properties, it.dipDirection.name, it.dip.name) }
            PrintFeature(
                geometry, drawn,
                label = label?.invoke(f)?.let(MapLabels::shown),
                labelSize = style.labelSize * MapDrawing.MM_PER_DP, labelColor = labelColor,
                attitude = mark, reach = if (mark == null) 0.0 else MapLabels.attitudeReach(mark.first) * MapDrawing.MM_PER_DP,
                labelHalo = labelHalo, labelOffset = offset,
            )
        }
    }

    private fun lookOf(kind: String, properties: JsonObject?, by: Int?): PrintLook {
        val own = style.drawnFor(properties, by)
        return PrintLook(
            kind, MapDrawing.faded(own.color.toArgb(), opacity),
            own.size * MapDrawing.MM_PER_DP, own.width * MapDrawing.MM_PER_DP, style.fill.toDouble(), outlines.getValue(own.shape),
            own.stroke?.let { MapDrawing.faded(it.toArgb(), opacity) }, own.line.pattern.map { it * own.width * MapDrawing.MM_PER_DP },
            over = RockPatterns.byId(own.pattern)?.let { pattern -> { on, rings -> (on as? FigurePaper)?.fill(rings, pattern, MapDrawing.faded(patternColor(own), opacity)) } },
            beside = own.mark?.let { mark ->
                { on, line ->
                    val color = MapDrawing.faded(own.color.toArgb(), opacity)
                    val high = LineMark.height(own.width * MapDrawing.MM_PER_DP, LEAST_MARK_MM)
                    for (s in mark.along(line, high, own.markLeft)) if (s.filled) on.area(listOf(s.ring), color) else on.line(s.ring, high * 0.15, color)
                }
            },
        )
    }

    /** What came of the style, in its order; the layer's own colour last where it has classes, for all the rest. */
    fun legend(): List<Pair<String, PrintLook>> {
        val classes = style.classes.map { it to "$name · ${it.value}" } + style.ranges.orEmpty().map { it to "$name · ${range(it)}" } +
            style.rules.orEmpty().map { it to "$name · ${rule(it)}" }
        return (classes + (null to name)).mapNotNull { (of, text) -> seen[of]?.let { text to it } }
    }
}

// The class, range or rule of [style] a feature with [properties], by rule [rule] ([ruleOf]), is drawn by; null for the layer's own colour.
private fun classOf(style: LayerStyle, properties: JsonObject?, rule: Int?): Any? {
    style.rules?.let { rules -> return rule?.let(rules::getOrNull) }
    val field = style.field ?: return null
    val value = (properties?.get(field) as? JsonPrimitive)?.contentOrNull ?: return null
    val ranges = style.ranges ?: return style.classes.firstOrNull { it.value == value }
    return rangeOf(ranges, value.toDoubleOrNull() ?: return null)?.let(ranges::get)
}

/** [Paper] as a canvas with [unit] pixels, or a PDF's points, to a millimetre. */
internal open class CanvasPaper(protected val canvas: Canvas, private val unit: Double) : Paper {
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // Widths by the outlines themselves, not rounded for a screen.
    private val type = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)

    protected fun px(mm: Double) = (mm * unit).toFloat()

    protected fun trace(path: Path, points: List<Xy>) = points.forEachIndexed { i, p -> if (i == 0) path.moveTo(px(p.x), px(p.y)) else path.lineTo(px(p.x), px(p.y)) }

    override fun area(rings: List<List<Xy>>, color: Int) {
        val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
        for (ring in rings) {
            trace(path, ring)
            path.close()
        }
        canvas.drawPath(path, fill.apply { this.color = color })
    }

    override fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double>) {
        canvas.drawPath(
            Path().also { trace(it, points) },
            stroke.apply {
                this.color = color
                strokeWidth = px(width)
                strokeCap = if (dashes.isEmpty()) Paint.Cap.ROUND else Paint.Cap.BUTT
                pathEffect = if (dashes.isEmpty()) null else DashPathEffect(FloatArray(dashes.size) { px(dashes[it]) }, 0f)
            },
        )
    }

    private fun typed(size: Double, bold: Boolean) = type.apply {
        textSize = px(size)
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        style = Paint.Style.FILL
    }

    override fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean, turn: Double, halo: Int?) {
        canvas.save()
        canvas.translate(px(at.x), px(at.y))
        canvas.rotate(turn.toFloat())
        if (halo != null) {
            canvas.drawText(text, 0f, 0f, typed(size, bold).apply {
                this.color = halo
                style = Paint.Style.STROKE
                strokeWidth = px(size / 4)
                strokeJoin = Paint.Join.ROUND
            })
        }
        canvas.drawText(text, 0f, 0f, typed(size, bold).apply { this.color = color })
        canvas.restore()
    }

    override fun width(text: String, size: Double, bold: Boolean): Double = typed(size, bold).measureText(text) / unit

    /** Whether anything in [box] would be seen: not so off the strip of a sheet that is being drawn. */
    fun shows(box: Box): Boolean = !canvas.quickReject(RectF(px(box.minX), px(box.minY), px(box.maxX), px(box.maxY)))

    /** [picture] over [box], [opacity] of it to be seen. */
    fun picture(picture: Bitmap, box: Box, opacity: Float) =
        canvas.drawBitmap(picture, null, RectF(px(box.minX), px(box.minY), px(box.maxX), px(box.maxY)), Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = Math.round(opacity * 255) })

    override fun within(box: Box, draw: () -> Unit) {
        canvas.save()
        canvas.clipRect(px(box.minX), px(box.minY), px(box.maxX), px(box.maxY))
        draw()
        canvas.restore()
    }
}

/** 1:10 000, as a scale is written. */
internal fun ratioText(scale: Int): String = "1:" + "%,d".format(Locale.ROOT, scale).replace(',', ' ')
