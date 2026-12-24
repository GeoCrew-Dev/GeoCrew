package org.geocrew.core.geology

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy

/** A direction on the ground, [degrees] clockwise from north, of feature [id]; [metres] long for a piece of a line. */
class Bearing(val id: Long, val degrees: Double, val metres: Double = 1.0)

/** The [items] read for a rose; how many features gave none: [blank] with nothing filled in or no line, [wrong] with something that is no direction, and [level] planes, which have no strike. */
class Bearings(val items: List<Bearing>, val blank: Int, val wrong: Int, val level: Int = 0) {
    companion object {
        /**
         * The number in field [field] of each of [features], [turned] degrees
         * on: 90 for the strike of a dip direction. With [dip] the field of the
         * dip, a level plane has none.
         */
        fun ofField(features: List<JsonObject>, field: String, turned: Double = 0.0, dip: String? = null): Bearings {
            val items = ArrayList<Bearing>()
            var blank = 0
            var wrong = 0
            var level = 0
            for (f in features) {
                val id = Values.id(f) ?: continue
                val values = f["properties"] as? JsonObject
                val v = Values.number(values?.get(field))
                when {
                    dip != null && Values.number(values?.get(dip)) == 0.0 -> level++
                    v != null && v in 0.0..360.0 -> items += Bearing(id, (v + turned) % 360)
                    Values.text(values?.get(field)) == null -> blank++
                    else -> wrong++
                }
            }
            return Bearings(items, blank, wrong, level)
        }

        /** The bearing of every straight piece of the lines of [features], in longitude and latitude, on the ellipsoid; one of no length has none. */
        fun ofLines(features: List<JsonObject>, look: () -> Unit = {}): Bearings {
            val items = ArrayList<Bearing>()
            var blank = 0
            for (f in features) {
                look()
                val id = Values.id(f) ?: continue
                val before = items.size
                for (line in Shapes.lines(f["geometry"] as? JsonObject)) for ((a, b) in line.zipWithNext()) {
                    Geodesic.azimuth(a, b)?.let { items += Bearing(id, it, Geodesic.distance(a, b)) }
                }
                if (items.size == before) blank++
            }
            return Bearings(items, blank, 0)
        }
    }
}

/**
 * [bearings] counted round the compass in classes of [width] degrees (a
 * divisor of 180), each from its first degree to just short of the next's.
 * With [axial] a direction and its opposite are one, as a strike is: the
 * rose is the same both ways, and its shares are of one half. [byLength]
 * counts metres in place of numbers.
 */
class Rose(bearings: List<Bearing>, val width: Int, val axial: Boolean, val byLength: Boolean) {
    init {
        require(width in 1..90 && 180 % width == 0) { "the classes divide 180 degrees" }
    }

    val count: Int = bearings.size

    /** The numbers, or metres, in each class; with [axial] only the first half of them. */
    val amounts: DoubleArray = DoubleArray((if (axial) 180 else 360) / width)

    /** The features of each class, once each. */
    val ids: List<Set<Long>>

    /** The mean direction, 0 to 180 with [axial], else to 360; null where there is none. */
    val mean: Double?

    /** How strongly they gather about [mean], from 0, no way more than another, to 1, all the same: the mean resultant length. */
    val strength: Double

    /** How likely directions spread evenly would gather as much by chance (Rayleigh's test, by Zar's formula); null when counted by length. */
    val chance: Double?

    init {
        val whole = if (axial) 180.0 else 360.0
        val found = List(amounts.size) { LinkedHashSet<Long>() }
        var east = 0.0
        var north = 0.0
        var total = 0.0
        for (b in bearings) {
            // To a billionth of a degree: due north comes out of a calculation as 359.99999999999994, and is not the last class.
            val at = Math.round(b.degrees * 1e9) / 1e9 % whole
            val w = if (byLength) b.metres else 1.0
            val k = floor(at / width).toInt().coerceIn(0, amounts.size - 1)
            amounts[k] += w
            found[k] += b.id
            val a = Math.toRadians(at * 360 / whole)
            east += w * sin(a)
            north += w * cos(a)
            total += w
        }
        ids = found
        strength = if (total > 0) (hypot(east, north) / total).coerceAtMost(1.0) else 0.0
        mean = if (strength < 1e-9) null else (Math.toDegrees(atan2(east, north)) + 360) % 360 * whole / 360
        val n = count.toDouble()
        val r = n * strength
        chance = if (byLength || count == 0) null else exp(sqrt(1 + 4 * n + 4 * (n * n - r * r)) - (1 + 2 * n)).coerceIn(0.0, 1.0)
    }

    private val total = amounts.sum()

    /** The share of class [k] in percent. */
    fun share(k: Int): Double = if (total > 0) 100 * amounts[k] / total else 0.0

    val highest: Double get() = amounts.indices.maxOfOrNull(::share) ?: 0.0
}

/** The words on a rose diagram: the four winds. */
class RoseWords(val north: String, val east: String, val south: String, val west: String)

object RoseFigure {
    const val WIDTH = 100.0
    private const val RADIUS = 41.0
    private const val TEXT = 3.0

    /** Draws [rose], a petal a class as long as its share, over rings of round percentages; with [mean] its mean direction. */
    fun of(rose: Rose, words: RoseWords, width: TextWidth, mean: Boolean = true, title: String = "", notes: List<String> = emptyList()): Figure {
        val frame = FigureFrame(WIDTH, title, notes, width)
        val centre = Xy(WIDTH / 2, frame.top + 6.0 + RADIUS)
        fun toward(degrees: Double, r: Double) = Math.toRadians(degrees).let { Xy(centre.x + r * sin(it), centre.y - r * cos(it)) }
        val step = if (rose.highest > 0) Rounds.step(rose.highest, 5) else 1.0
        val top = step * Math.ceil(rose.highest / step - 1e-9).coerceAtLeast(1.0)
        val petals = (0 until 360 / rose.width).mapNotNull { i ->
            val k = i % rose.amounts.size
            val r = RADIUS * rose.share(k) / top
            if (r <= 0) return@mapNotNull null
            val from = i * rose.width.toDouble()
            // Round its end every degree or so.
            k to listOf(centre) + (0..rose.width).map { toward(from + it, r) }
        }
        val foot = centre.y + RADIUS + 7.0
        return Figure(WIDTH, frame.height(foot), patches = petals.map { (k, ring) -> Patch(ring, rose.ids[k].toList(), k) }) { inks ->
            frame.title(this, inks)
            for (d in 0 until 180 step 30) line(listOf(toward(d.toDouble(), RADIUS), toward(d + 180.0, RADIUS)), 0.1, inks.grid)
            val rings = Rounds.multiples(step, top, step)
            for (at in rings) circle(centre, RADIUS * at / top, null, if (at == rings.last()) inks.ink else inks.axis, if (at == rings.last()) 0.35 else 0.12)
            val color = inks.of(0)
            for ((_, ring) in petals) {
                area(listOf(ring), faded(color, 0.72))
                line(ring + ring.first(), 0.2, inks.paper)
            }
            if (mean && rose.mean != null) {
                val ends = if (rose.axial) listOf(rose.mean, rose.mean + 180) else listOf(rose.mean)
                for (d in ends) {
                    val tip = toward(d, RADIUS)
                    line(listOf(centre, tip), 0.6, inks.alert)
                    if (!rose.axial) for (turn in listOf(-1.0, 1.0)) line(listOf(tip, toward(d + turn * 3.2, RADIUS - 3.2)), 0.6, inks.alert)
                }
            }
            // The rings' percentages down one side, over the petals.
            for (at in rings) {
                val text = plain(at) + "%"
                val p = toward(rose.width * Math.floor(100.0 / rose.width), RADIUS * at / top)
                text(text, Xy(p.x - width(text, 2.4, false) - 0.4, p.y + 0.9), 2.4, inks.ink, halo = inks.paper)
            }
            for (d in 0 until 360 step 10) line(listOf(toward(d.toDouble(), RADIUS), toward(d.toDouble(), RADIUS + if (d % 90 == 0) 1.8 else 1.0)), if (d % 90 == 0) 0.35 else 0.2, inks.ink)
            winds(this, inks, centre, RADIUS, TEXT, width, words.north, words.east, words.south, words.west)
            frame.notes(this, inks, foot)
        }
    }
}

/** North, east, south and west round a circle [radius] big about [centre]. */
internal fun winds(paper: FigurePaper, inks: Inks, centre: Xy, radius: Double, size: Double, width: TextWidth, north: String, east: String, south: String, west: String) {
    for ((text, x, y) in listOf(Triple(north, 0.0, 1.0), Triple(east, 1.0, 0.0), Triple(south, 0.0, -1.0), Triple(west, -1.0, 0.0))) {
        val wide = width(text, size, true)
        paper.text(text, Xy(centre.x + x * (radius + 2.4) - wide * (1 - x) / 2, centre.y - y * (radius + 4.4) + size * 0.36), size, inks.ink, bold = true)
    }
}
