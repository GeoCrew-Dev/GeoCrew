package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression

/**
 * Point labels without glyph files: MapLibre draws text only from glyphs it
 * downloads, so each label is drawn by Android into a small image and shown as
 * an icon instead. Works offline, for any script.
 */
internal object MapLabels {
    /** The property that names a feature's label image. */
    const val PROPERTY = "_label"

    private const val PREFIX = "label:"

    // The most characters a label shows; longer values end in an ellipsis.
    private const val MOST = 40

    /** What a label shows of [value]: its first line, cut to [MOST] characters; null when there is nothing to show. */
    internal fun shown(value: String): String? {
        val line = value.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        return if (line.length > MOST) line.take(MOST - 1).trimEnd() + "…" else line
    }

    /**
     * The pictures the labels of [features] show ([label], [shapes]), each
     * put in [pictures]: on the main thread, as the map takes them only there.
     * What names them can then be worked out on any.
     */
    fun pictures(
        features: JsonArray,
        field: String?,
        pictures: Pictures,
        density: Float,
        look: LabelLook = LabelLook(),
        second: (JsonObject) -> String? = { null },
    ) {
        for (feature in features) {
            val f = feature as? JsonObject ?: continue
            val text = textOf(f["properties"] as? JsonObject, field)
            val under = second(f)?.let(::shown)
            image(text, under, look)?.let { name -> pictures.add(name) { draw(text, under, look, density) } }
        }
    }

    /**
     * [features] with each one's [field] as its label (none with null) and a
     * [second] line under it in smaller type (who last edited it, say): the
     * name of its picture, which [pictures] makes.
     */
    fun label(
        features: JsonArray,
        field: String?,
        look: LabelLook = LabelLook(),
        second: (JsonObject) -> String? = { null },
    ): JsonArray = JsonArray(
        features.map { feature ->
            val f = feature as? JsonObject ?: return@map feature
            val properties = f["properties"] as? JsonObject ?: return@map feature
            val image = image(textOf(properties, field), second(f)?.let(::shown), look) ?: return@map feature
            JsonObject(f + ("properties" to JsonObject(properties + (PROPERTY to JsonPrimitive(image)) + (ZOOM to JsonPrimitive(zoomClass(look.minZoom))))))
        },
    )

    /** Whether [feature] has something in [field] to show as its name. */
    fun has(feature: JsonObject, field: String?): Boolean = textOf(feature["properties"] as? JsonObject, field) != null

    // What [field] of [properties] shows as a label; null for none.
    private fun textOf(properties: JsonObject?, field: String?): String? =
        field?.let { (properties?.get(it) as? JsonPrimitive)?.contentOrNull?.let(::shown) }

    // The name of the label image of [text] over [under] drawn as [look]; null with neither.
    private fun image(text: String?, under: String?, look: LabelLook): String? {
        if (text == null && under == null) return null
        return PREFIX + look.key + ":" + text.orEmpty() + (under?.let { "\n$it" } ?: "")
    }

    /** The property that turns a line's label to run with the line, degrees clockwise. */
    const val ROTATE = "_label_rotate"

    /** The property that says from which map zoom a label shows: one of [ZOOMS]. */
    const val ZOOM = "_label_zoom"

    /**
     * The map zooms from which labels can be set to show: always, zoomed in
     * (a portrait phone shows some 15 km across), zoomed in far (some 2 km).
     * The map has a label layer for each.
     */
    val ZOOMS = listOf(0, 11, 14)

    /** The one of [ZOOMS] that labels set to show from [zoom] on show from: the biggest not past it. */
    internal fun zoomClass(zoom: Int): Int = ZOOMS.last { it <= zoom.coerceAtLeast(0) }

    /** The property that says what a label names: "line" or "area", or "point" for one of a crowded layer (MapCrowd.kt). */
    const val KIND = "_label_kind"

    /**
     * Labels for the lines and areas of [features] that have a [field] value,
     * as points: a line's in the middle of its length, turned to run with it
     * and kept upright, and on a long line again along it (see [anchors]);
     * an area's at its centre. The images are those of [pictures];
     * [tag] adds what the map needs to each (its layer's opacity, say).
     * Worked out one by one as they are taken.
     */
    fun shapes(
        features: JsonArray,
        field: String?,
        look: LabelLook = LabelLook(),
        second: (JsonObject) -> String? = { null },
        tag: (JsonObject) -> JsonObject,
    ): Sequence<JsonObject> =
        features.asSequence().flatMap { feature ->
            val f = feature as? JsonObject ?: return@flatMap emptyList()
            val image = image(textOf(f["properties"] as? JsonObject, field), second(f)?.let(::shown), look) ?: return@flatMap emptyList()
            val places = anchors(f["geometry"] as? JsonObject).takeIf { it.isNotEmpty() } ?: return@flatMap emptyList()
            places.map { (at, rotate, kind) ->
                tag(
                    buildJsonObject {
                        put("type", "Feature")
                        putJsonObject("properties") {
                            put(PROPERTY, image)
                            put(ROTATE, rotate)
                            put(KIND, kind)
                            put(ZOOM, zoomClass(look.minZoom))
                        }
                        putJsonObject("geometry") {
                            put("type", "Point")
                            putJsonArray("coordinates") { add(at.first); add(at.second) }
                        }
                    },
                )
            }
        }

    /**
     * Where a line's or an area's label goes: (longitude, latitude), how far
     * it turns (degrees clockwise) and its kind. A line's is the middle of its
     * length (of its longest part), along the side there; an area's the centre
     * of its outer ring (of its biggest part), unturned. Null for anything else.
     */
    internal fun anchor(geometry: JsonObject?): Triple<Pair<Double, Double>, Double, String>? = anchors(geometry, repeat = false).firstOrNull()

    /**
     * Where the labels of a feature go, as [anchor] says; with [repeat], a
     * long line's label again along it, about every [REPEAT_METRES], at most
     * [MOST_REPEATS] times: the middle one first, then outwards, so the map
     * keeps the middle one when they are too close to all show.
     */
    internal fun anchors(geometry: JsonObject?, repeat: Boolean = true): List<Triple<Pair<Double, Double>, Double, String>> {
        val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        val coordinates = geometry["coordinates"] as? JsonArray ?: return emptyList()
        fun positions(e: JsonElement?): List<Pair<Double, Double>> = (e as? JsonArray).orEmpty().mapNotNull { p ->
            val xy = p as? JsonArray ?: return@mapNotNull null
            val x = (xy.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val y = (xy.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            x to y
        }
        // Lengths and areas in degrees, the longitude shrunk by the latitude's cosine: near enough to choose and place by.
        fun scale(line: List<Pair<Double, Double>>) = cos(Math.toRadians(line.map { it.second }.average()))
        fun length(line: List<Pair<Double, Double>>): Double {
            val k = scale(line)
            return line.zipWithNext().sumOf { (a, b) -> hypot((b.first - a.first) * k, b.second - a.second) }
        }
        return when (type) {
            "LineString", "MultiLineString" -> {
                val line = if (type == "LineString") positions(coordinates) else coordinates.map(::positions).maxByOrNull(::length).orEmpty()
                if (line.size < 2) return emptyList()
                val k = scale(line)
                val total = length(line)
                // The point [distance] along the line, turned with the side there.
                fun along(distance: Double): Triple<Pair<Double, Double>, Double, String>? {
                    var left = distance
                    for ((a, b) in line.zipWithNext()) {
                        val step = hypot((b.first - a.first) * k, b.second - a.second)
                        if (step >= left && step > 0) {
                            val t = left / step
                            val at = (a.first + (b.first - a.first) * t) to (a.second + (b.second - a.second) * t)
                            // On a conformal map the side runs at this angle from east, counterclockwise; MapLibre turns clockwise.
                            var rotate = -Math.toDegrees(atan2(b.second - a.second, (b.first - a.first) * k))
                            if (rotate > 90) rotate -= 180
                            if (rotate < -90) rotate += 180
                            return Triple(at, rotate, "line")
                        }
                        left -= step
                    }
                    return null
                }
                repeatsAlong(if (repeat) total * METRES_PER_DEGREE else 0.0).mapNotNull { along(total * it) }
            }
            "Polygon", "MultiPolygon" -> {
                // The rings of the polygon, or of the multipolygon's biggest part: its outline first, then its holes.
                val rings = if (type == "Polygon") {
                    coordinates.map(::positions)
                } else {
                    coordinates.map { part -> (part as? JsonArray).orEmpty().map(::positions) }.maxByOrNull { abs(signedArea(it.firstOrNull().orEmpty())) }.orEmpty()
                }
                val ring = rings.firstOrNull().orEmpty()
                if (ring.size < 3) return emptyList()
                val area = signedArea(ring)
                if (area == 0.0) {
                    val open = if (ring.first() == ring.last()) ring.dropLast(1) else ring
                    return listOf(Triple(open.map { it.first }.average() to open.map { it.second }.average(), 0.0, "area"))
                }
                // The centroid of the ring, by the shoelace formula.
                var cx = 0.0
                var cy = 0.0
                for ((a, b) in ring.zipWithNext() + (ring.last() to ring.first())) {
                    val cross = a.first * b.second - b.first * a.second
                    cx += (a.first + b.first) * cross
                    cy += (a.second + b.second) * cross
                }
                val centroid = (cx / (6 * area)) to (cy / (6 * area))
                // A bent area's centroid may lie outside it, or in a hole: then a point inside instead.
                listOf(Triple(if (inside(rings, centroid)) centroid else pointInside(rings) ?: centroid, 0.0, "area"))
            }
            else -> emptyList()
        }
    }

    // About how far apart a long line's labels are, and how many there are at most.
    private const val REPEAT_METRES = 2_000.0
    private const val MOST_REPEATS = 7

    // A degree of latitude, near enough to space labels by.
    private const val METRES_PER_DEGREE = 111_320.0

    /**
     * Where along a line [metres] long its labels go, as shares of its length:
     * the middle alone for a short line; an odd number spread evenly for a
     * long one, the middle first, then outwards in pairs.
     */
    internal fun repeatsAlong(metres: Double): List<Double> {
        var n = (metres / REPEAT_METRES).toInt().coerceIn(1, MOST_REPEATS)
        if (n % 2 == 0) n -= 1
        val middle = n / 2
        return (0 until n).sortedBy { abs(it - middle) * 2 + if (it < middle) 0 else 1 }.map { (it + 0.5) / n }
    }

    /**
     * The turn for line labels when the map faces [bearing]: each label's own,
     * or half a turn more where that would leave it upside down on the screen.
     */
    fun upright(bearing: Double): Expression {
        val rotate = Expression.get(ROTATE)
        // The label's angle on the screen, from -180 to 180.
        val onScreen = Expression.subtract(Expression.mod(Expression.sum(Expression.subtract(rotate, Expression.literal(bearing)), Expression.literal(540)), Expression.literal(360)), Expression.literal(180))
        return Expression.switchCase(
            Expression.any(Expression.gt(onScreen, Expression.literal(90)), Expression.lt(onScreen, Expression.literal(-90))),
            Expression.sum(rotate, Expression.literal(180)),
            rotate,
        )
    }

    // The edges of a ring, closed or not.
    private fun edges(ring: List<Pair<Double, Double>>) = ring.zipWithNext() + (ring.last() to ring.first())

    /** Whether [p] is inside [rings] (an outline and its holes), by how many of their edges a ray from it crosses. */
    internal fun inside(rings: List<List<Pair<Double, Double>>>, p: Pair<Double, Double>): Boolean =
        rings.filter { it.size >= 3 }.sumOf { ring ->
            edges(ring).count { (a, b) -> (a.second > p.second) != (b.second > p.second) && p.first < a.first + (p.second - a.second) * (b.first - a.first) / (b.second - a.second) }
        } % 2 == 1

    /**
     * A point inside [rings] (an outline and its holes): the middle of the
     * widest stretch inside them along the line halfway up the outline, as
     * GEOS finds an interior point; null when there is none.
     */
    internal fun pointInside(rings: List<List<Pair<Double, Double>>>): Pair<Double, Double>? {
        val outline = rings.firstOrNull()?.takeIf { it.size >= 3 } ?: return null
        val y = (outline.minOf { it.second } + outline.maxOf { it.second }) / 2
        val crossings = rings.filter { it.size >= 3 }.flatMap { ring ->
            edges(ring).mapNotNull { (a, b) ->
                if ((a.second > y) != (b.second > y)) a.first + (y - a.second) * (b.first - a.first) / (b.second - a.second) else null
            }
        }.sorted()
        val widest = crossings.chunked(2).filter { it.size == 2 }.maxByOrNull { it[1] - it[0] } ?: return null
        return (widest[0] + widest[1]) / 2 to y
    }

    private fun signedArea(ring: List<Pair<Double, Double>>): Double =
        if (ring.size < 3) 0.0 else (ring.zipWithNext() + (ring.last() to ring.first())).sumOf { (a, b) -> a.first * b.second - b.first * a.second } / 2

    /**
     * Where an attitude symbol's parts go, in dp from its point, x to the
     * right and y down on a map with north up: the short line along the
     * strike, from [strikeFrom] to [strikeTo] (the strike by the right-hand
     * rule); the tick from the point to [tick], toward the dip; and [toward],
     * one dp toward the dip, the way the dip angle is set off from the tick.
     */
    internal data class AttitudeMark(
        val strikeFrom: Pair<Double, Double>,
        val strikeTo: Pair<Double, Double>,
        val tick: Pair<Double, Double>,
        val toward: Pair<Double, Double>,
    )

    private const val STRIKE_HALF = 11.0
    private const val TICK = 6.0

    // Half of each arm of a level bed's cross, in dp.
    private const val LEVEL_HALF = 8.0

    /**
     * The cross of a level bed: two arms of the same length [half] each way
     * from the point, one north and south, one east and west, as pairs of
     * ends in dp (x to the right, y down, north up).
     */
    internal fun levelMark(half: Double = LEVEL_HALF): List<Pair<Pair<Double, Double>, Pair<Double, Double>>> =
        listOf((0.0 to -half) to (0.0 to half), (-half to 0.0) to (half to 0.0))

    /** The symbol of a plane dipping toward [dipDirection] (degrees clockwise from north). */
    internal fun attitudeMark(dipDirection: Double, half: Double = STRIKE_HALF, tick: Double = TICK): AttitudeMark {
        fun toward(bearing: Double, length: Double): Pair<Double, Double> {
            val r = Math.toRadians(bearing)
            return length * sin(r) to -length * cos(r)
        }
        val strike = toward(dipDirection - 90, half)
        return AttitudeMark(-strike.first to -strike.second, strike, toward(dipDirection, tick), toward(dipDirection, 1.0))
    }

    /** The pictures the attitude symbols of [features] show ([attitudes]), each put in [pictures], as those of labels. */
    fun attitudePictures(features: JsonArray, dipDirection: String, dip: String, pictures: Pictures, density: Float, colorOf: (JsonObject) -> Int) {
        for (feature in features) {
            val f = feature as? JsonObject ?: continue
            val (direction, angle) = attitudeOf(f["properties"] as? JsonObject, dipDirection, dip) ?: continue
            val color = colorOf(f)
            pictures.add(attitudeImage(direction, angle, color)) { if (direction == null) drawLevel(color, density) else drawAttitude(direction, angle, color, density) }
        }
    }

    // The name of the picture of an attitude in [color]; a level bed has no [direction].
    private fun attitudeImage(direction: Int?, angle: Int, color: Int) = if (direction == null) "attitude:level:$color" else "attitude:$direction:$angle:$color"

    /**
     * The attitude symbols of the points of [features] whose [dipDirection]
     * and [dip] fields hold numbers, as points with the images of
     * [attitudePictures]: each in the colour [colorOf] gives the feature (as an ARGB
     * int). Drawn for a map with north up, and turned with the map. [tag]
     * adds what the map needs to each (its layer's opacity, say).
     */
    fun attitudes(
        features: JsonArray,
        dipDirection: String,
        dip: String,
        colorOf: (JsonObject) -> Int,
        tag: (JsonObject) -> JsonObject,
    ): Sequence<JsonObject> = features.asSequence().mapNotNull { feature ->
        val f = feature as? JsonObject ?: return@mapNotNull null
        val geometry = f["geometry"] as? JsonObject ?: return@mapNotNull null
        if ((geometry["type"] as? JsonPrimitive)?.contentOrNull != "Point") return@mapNotNull null
        val xy = geometry["coordinates"] as? JsonArray ?: return@mapNotNull null
        val x = (xy.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val y = (xy.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
        val properties = f["properties"] as? JsonObject
        val (direction, angle) = attitudeOf(properties, dipDirection, dip) ?: return@mapNotNull null
        val image = attitudeImage(direction, angle, colorOf(f))
        tag(
            buildJsonObject {
                put("type", "Feature")
                putJsonObject("properties") { put(PROPERTY, image) }
                putJsonObject("geometry") {
                    put("type", "Point")
                    putJsonArray("coordinates") { add(x); add(y) }
                }
            },
        )
    }

    /**
     * The whole degrees an attitude symbol shows for [dipDirection] and [dip]:
     * the direction 0 to 359, the dip 0 to 90. A level bed (dip 0, the app
     * keeps it with no direction) has no direction to point: null for the
     * direction, and its symbol is a cross. Null without a dip, or without a
     * direction for a bed that is not level.
     */
    internal fun attitudeShown(dipDirection: Double?, dip: Double?): Pair<Int?, Int>? {
        if (dip == null) return null
        val angle = wholeDip(dip)
        if (angle == 0) return null to 0
        if (dipDirection == null) return null
        return wholeDirection((dipDirection % 360 + 360) % 360) to angle
    }

    /** The whole degrees (see [attitudeShown]) the symbol of a feature with [properties] shows, from its [dipDirection] and [dip] fields; null for no symbol. */
    internal fun attitudeOf(properties: JsonObject?, dipDirection: String, dip: String): Pair<Int?, Int>? {
        fun number(field: String) = (properties?.get(field) as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
        return attitudeShown(number(dipDirection), number(dip))
    }

    // About how far from its point a symbol's dip angle is written, half as wide and as high as it is, in dp; and half a name's height.
    private const val ANGLE_OFF = 17.0
    private const val ANGLE_HALF = 7.0
    private const val NAME_HALF = 8.0

    /**
     * How far right of its point, in dp with north up, the symbol of a plane
     * dipping toward [direction] reaches, or of a level bed (null): the point's name starts beyond it.
     * The dip angle counts when it is beside the name, not above or below it.
     */
    internal fun attitudeReach(direction: Int?): Double {
        if (direction == null) return LEVEL_HALF
        val r = Math.toRadians(direction.toDouble())
        val beside = sin(r) > 0 && ANGLE_OFF * abs(cos(r)) < ANGLE_HALF + NAME_HALF
        return maxOf(STRIKE_HALF * abs(cos(r)), TICK * sin(r), if (beside) ANGLE_OFF * sin(r) + ANGLE_HALF else 0.0)
    }

    // The symbol of an attitude in [color], its lines with a white rim and the dip angle in white with a dark halo.
    private fun drawAttitude(direction: Int, dip: Int, color: Int, density: Float): Bitmap {
        val mark = attitudeMark(direction.toDouble())
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * density
            typeface = Typeface.DEFAULT_BOLD
            this.color = Color.WHITE
        }
        val textHalo = Paint(text).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeJoin = Paint.Join.ROUND
            this.color = Color.BLACK
        }
        val number = dip.toString()
        val metrics = text.fontMetrics
        val w = text.measureText(number)
        val h = metrics.descent - metrics.ascent
        // The angle beyond the tick's end, clear of it.
        val off = (TICK * density + 2 * density + hypot(w, h) / 2).toFloat()
        val reach = maxOf(STRIKE_HALF * density, off + hypot(w, h) / 2.0) + 3 * density
        val size = ceil(2 * reach).toInt()
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val c = size / 2f
        fun at(p: Pair<Double, Double>) = (c + p.first * density).toFloat() to (c + p.second * density).toFloat()
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            strokeWidth = 4f * density
            strokeCap = Paint.Cap.ROUND
        }
        val line = Paint(rim).apply {
            this.color = color
            strokeWidth = 2f * density
        }
        val (ax, ay) = at(mark.strikeFrom)
        val (bx, by) = at(mark.strikeTo)
        val (tx, ty) = at(mark.tick)
        for (paint in listOf(rim, line)) {
            canvas.drawLine(ax, ay, bx, by, paint)
            canvas.drawLine(c, c, tx, ty, paint)
        }
        val cx = c + (mark.toward.first * off).toFloat()
        val cy = c + (mark.toward.second * off).toFloat()
        val baseline = cy - (metrics.ascent + metrics.descent) / 2
        canvas.drawText(number, cx - w / 2, baseline, textHalo)
        canvas.drawText(number, cx - w / 2, baseline, text)
        return bitmap
    }

    // A level bed's cross in [color], its arms with a white rim, and no number.
    private fun drawLevel(color: Int, density: Float): Bitmap {
        val size = ceil(2 * (LEVEL_HALF + 3) * density).toInt()
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val c = size / 2f
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            strokeWidth = 4f * density
            strokeCap = Paint.Cap.ROUND
        }
        val line = Paint(rim).apply {
            this.color = color
            strokeWidth = 2f * density
        }
        for (paint in listOf(rim, line)) {
            for ((from, to) in levelMark()) {
                canvas.drawLine(c + (from.first * density).toFloat(), c + (from.second * density).toFloat(), c + (to.first * density).toFloat(), c + (to.second * density).toFloat(), paint)
            }
        }
        return bitmap
    }

    /**
     * The mark of a feature with a conflict to settle (protocol v1 6.5): an
     * amber disc with a white exclamation mark and a white rim. GeoCrew's own
     * mark, drawn over the map, not a field of the feature.
     */
    fun conflictMark(density: Float): Bitmap {
        val size = ceil(18f * density).toInt()
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val r = size / 2f
        canvas.drawCircle(r, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        canvas.drawCircle(r, r, r - 1.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 143, 0) })
        val bang = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13f * density
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val metrics = bang.fontMetrics
        canvas.drawText("!", r, r - (metrics.ascent + metrics.descent) / 2, bang)
        return bitmap
    }

    // [text] in white bold over [under] in smaller, plainer type, each with a dark halo to read on any map.
    private fun draw(text: String?, under: String?, look: LabelLook, density: Float): Bitmap {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = look.size * density
            typeface = Typeface.DEFAULT_BOLD
            color = look.color
        }
        val small = Paint(fill).apply {
            textSize = look.size * SECOND_LINE * density
            typeface = Typeface.DEFAULT
            // White labels keep their softer grey second line.
            color = if (look.color == Color.WHITE) Color.rgb(230, 230, 230) else look.color
        }
        fun halo(paint: Paint) = Paint(paint).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeJoin = Paint.Join.ROUND
            color = haloFor(look.color)
        }
        val lines = listOfNotNull(text?.let { it to fill }, under?.let { it to small })
        val margin = 3f * density
        val bitmap = createBitmap(
            ceil(lines.maxOf { (t, paint) -> paint.measureText(t) } + 2 * margin).toInt(),
            ceil(lines.sumOf { (_, paint) -> (paint.fontMetrics.descent - paint.fontMetrics.ascent).toDouble() } + 2 * margin).toInt(),
        )
        val canvas = Canvas(bitmap)
        var top = margin
        for ((t, paint) in lines) {
            val metrics = paint.fontMetrics
            canvas.drawText(t, margin, top - metrics.ascent, halo(paint))
            canvas.drawText(t, margin, top - metrics.ascent, paint)
            top += metrics.descent - metrics.ascent
        }
        return bitmap
    }

    // The second line's type, as a share of the first's.
    private const val SECOND_LINE = 11f / 13f

    /**
     * The halo around a label in [color] (ARGB): black around a light colour,
     * white around a dark one, so the text stands out from the map either way.
     */
    internal fun haloFor(color: Int): Int {
        val r = (color shr 16) and 0xff
        val g = (color shr 8) and 0xff
        val b = color and 0xff
        return if (0.299 * r + 0.587 * g + 0.114 * b < 128) Color.WHITE else Color.BLACK
    }
}

/** Where the pictures of labels and symbols go, by name: [add] draws one the first time it is asked for. */
internal fun interface Pictures {
    fun add(name: String, draw: () -> Bitmap)
}

/** The pictures of the map's style, on the main thread: those it was given are kept in mind, for asking it copies a picture. */
internal class StylePictures : Pictures {
    private var style: Style? = null
    private val given = HashSet<String>()

    // Given for a while only ([lend]).
    private val lent = HashSet<String>()

    /** For [style] from now on: a new one has none of them. */
    fun on(style: Style): StylePictures {
        if (this.style !== style) {
            given.clear()
            lent.clear()
        }
        this.style = style
        return this
    }

    override fun add(name: String, draw: () -> Bitmap) {
        if (given.add(name) && name !in lent) style?.addImage(name, draw())
    }

    /** As [add], until [takeBack]; false for one that is there to stay. */
    fun lend(name: String, draw: () -> Bitmap): Boolean {
        if (name in given) return false
        if (lent.add(name)) style?.addImage(name, draw())
        return true
    }

    /** Takes a picture that was lent off the map, unless it is there to stay by now. */
    fun takeBack(name: String) {
        if (lent.remove(name) && name !in given) style?.removeImage(name)
    }
}

/** How a layer's labels are drawn: their type [size] in dp and their [color] (ARGB), from map zoom [minZoom] on. */
internal data class LabelLook(val size: Float = 13f, val color: Int = Color.WHITE, val minZoom: Int = 0) {
    /** What tells label images of this look from others: the zoom they show from does not change the image. */
    val key: String get() = "${size}_${Integer.toHexString(color)}"
}
