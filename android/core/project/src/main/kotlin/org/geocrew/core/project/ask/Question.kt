package org.geocrew.core.project.ask

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.PriorityQueue
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.project.Areas
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy

/** One condition on a feature: its [field] compared by [op] with [value] (none for [Op.EMPTY] and [Op.FILLED]). */
data class Condition(val field: String, val op: Op, val value: String = "") {
    enum class Op(val sign: String) {
        EQUALS("="), NOT_EQUALS("!="), CONTAINS("contains"), GREATER(">"), AT_LEAST(">="), LESS("<"), AT_MOST("<="), EMPTY("empty"), FILLED("filled");

        companion object {
            fun of(sign: String): Op? = entries.firstOrNull { it.sign == sign }
        }
    }

    /**
     * Whether a feature with [had] in the field meets it. In a field of numbers ([numeric]), and where both are plain numbers and
     * one is to be greater, they are compared as numbers; a value that is none ("<0.05", 未检出, nothing) is neither greater nor
     * less. Without a value a feature is not equal to anything, but it is "not limestone".
     */
    fun met(had: JsonElement?, numeric: Boolean): Boolean {
        val text = words(had)
        fun compared(): Int? {
            val a = number(text ?: return null)
            val b = number(value)
            if (a != null && b != null) return a.compareTo(b)
            // Dates sort as they are written, year first; anything else is not put in order.
            val said = day(value) ?: return null
            return if (a == null && b == null) day(text)?.take(said.length)?.compareTo(said) else null
        }
        fun equal(): Boolean {
            if (text == null) return false
            if (had is JsonPrimitive && !had.isString && text in YES_NO) return YES_NO.getValue(text).any { it.equals(value.trim(), ignoreCase = true) }
            val a = if (numeric) Numbers.double(text) else null
            return if (a != null) a == Numbers.double(value) else text.trim().equals(value.trim(), ignoreCase = true)
        }
        return when (op) {
            Op.EQUALS -> equal()
            Op.NOT_EQUALS -> !equal()
            Op.CONTAINS -> text != null && text.contains(value.trim(), ignoreCase = true)
            Op.GREATER -> compared()?.let { it > 0 } == true
            Op.AT_LEAST -> compared()?.let { it >= 0 } == true
            Op.LESS -> compared()?.let { it < 0 } == true
            Op.AT_MOST -> compared()?.let { it <= 0 } == true
            Op.EMPTY -> text.isNullOrBlank()
            Op.FILLED -> !text.isNullOrBlank()
        }
    }

    /** Whether the feature says something here that cannot be told greater or less than [value]: "30-75", "about 70". */
    fun unread(had: JsonElement?): Boolean {
        val text = words(had)?.takeIf { it.isNotBlank() } ?: return false
        return op in ORDERED && if (number(value) != null) number(text) == null else day(text) == null
    }

    /** Whether something can be greater or less than [value]: a number, with a sign of its unit or without, or a date. */
    val orders: Boolean get() = op !in ORDERED || number(value) != null || day(value) != null

    companion object {
        private val ORDERED = setOf(Op.GREATER, Op.AT_LEAST, Op.LESS, Op.AT_MOST)
        private val DATE = Regex("""^(\d{4})[-/.年](\d{1,2})(?:[-/.月](\d{1,2})日?)?(?!\d)月?(.*)""")
        private val SIGN = Regex("""\s*(°|º|˚|度|米|m)$""")

        /** The number [text] is, the sign of degrees or metres after it or not: 65, "65°", "12.5 m". */
        internal fun number(text: String): Double? = Numbers.double(text) ?: SIGN.find(text.trim())?.let { Numbers.double(text.trim().substring(0, it.range.first)) }

        // 2026/3/5 and 2026年3月5日 as 2026-03-05, the time of day after it as it is.
        private fun day(text: String): String? = DATE.find(text.trim())?.let { m ->
            val (y, month, d, rest) = m.destructured
            if (d.isEmpty()) "$y-${month.padStart(2, '0')}" else "$y-${month.padStart(2, '0')}-${d.padStart(2, '0')}$rest"
        }

        private val YES_NO = mapOf("true" to listOf("true", "yes", "是", "1"), "false" to listOf("false", "no", "否", "0"))

        internal fun words(e: JsonElement?): String? = when (e) {
            null, JsonNull -> null
            is JsonPrimitive -> e.contentOrNull
            else -> e.toString()
        }
    }
}

/** What to work out of the features found: [what] of a field, or of their own [LENGTH] or [AREA]. */
data class Figure(val what: What, val of: String) {
    enum class What { SUM, MEAN, MIN, MAX }

    /** How far round the values of a field of directions go before they are the same again: 360, or 180 for a strike; null for no directions. */
    val turn: Double? get() = turnOf(of)

    companion object {
        private val BEARINGS = setOf("dipdirection", "dipdir", "azimuth", "bearing", "trend", "plungedirection")

        internal fun turnOf(field: String): Double? {
            val n = field.lowercase().filter { it.isLetter() }
            return if ("走向" in n || n == "strike") 180.0 else if ("倾向" in n || "方位" in n || "倾伏向" in n || n in BEARINGS) 360.0 else null
        }


        const val LENGTH = "length"
        const val AREA = "area"
    }
}

/**
 * What is asked of a project's features: which ([where], [any] of them or all; made on one of [days]), in what groups ([by], a
 * field, [DAY] or [LAYER]), what [figure], and which [take] to name: the nearest to [near], or by [order], or as they come.
 */
data class Question(
    val where: List<Condition> = emptyList(),
    val any: Boolean = false,
    val days: ClosedRange<LocalDate>? = null,
    val by: String? = null,
    val figure: Figure? = null,
    val near: Xy? = null,
    val order: String? = null,
    val down: Boolean = false,
    val take: Int = 5,
) {
    companion object {
        const val DAY = "day"
        const val LAYER = "layer"
    }
}

/** A feature the answer names: [metres] and [azimuth] from [Question.near] to [at], its nearest place; [value] what it was put in order by. */
data class Named(val layer: String, val fid: Long, val name: String?, val at: Xy?, val metres: Double? = null, val azimuth: Double? = null, val value: JsonElement? = null)

/** How many features and, of those with a number, what they come to; with [turn], the numbers are directions ([Figure.turn]). */
class Sum(private val turn: Double? = null) {
    var count = 0L
        internal set
    var numbers = 0L
        private set
    var sum = 0.0
        private set
    var min = Double.POSITIVE_INFINITY
        private set
    var max = Double.NEGATIVE_INFINITY
        private set

    private var east = 0.0
    private var north = 0.0

    /** How much directions agree: 1 all the same, near 0 every way. Null for other numbers. */
    val agree: Double? get() = if (turn == null || numbers == 0L) null else hypot(east, north) / numbers

    internal fun add(v: Double) {
        if (turn != null) {
            east += sin(v * 2 * PI / turn)
            north += cos(v * 2 * PI / turn)
        }
        numbers++
        sum += v
        min = minOf(min, v)
        max = maxOf(max, v)
    }

    /** What the numbers come to; null for none. */
    fun of(what: Figure.What): Double? = if (numbers == 0L) null else when (what) {
        Figure.What.SUM -> sum
        // 350 and 10 are 0 on average, not 180; ways that cancel out have no mean.
        Figure.What.MEAN -> if (turn == null) sum / numbers else if (agree!! < 1e-9) null else ((atan2(east, north) * turn / (2 * PI)) % turn + turn) % turn
        Figure.What.MIN -> min
        Figure.What.MAX -> max
    }
}

/**
 * Answers [question] from the features given to it one after the other, keeping none of them but the few the answer names: a
 * layer of a hundred thousand takes no more memory than one of ten. Days are those of [zone].
 */
class Tally(private val question: Question, private val zone: ZoneId) {
    /** Those found, in all and by group; of a group, null is for features with no value. */
    val all = Sum(question.figure?.turn)
    val groups = LinkedHashMap<String?, Sum>()

    /** Those met before when they were made is asked, but not known to have been made on any day. */
    var undated = 0L
        private set

    /** Those left out only because what they say cannot be told greater or less, and those found that say nothing where something was not to be. */
    var unread = 0L
        private set
    var blank = 0L
        private set

    /** The features found, by layer, up to [MOST_FIDS] in all; [Sum.count] of [all] says how many there are. */
    val fids = LinkedHashMap<String, MutableList<Long>>()

    private var layer = ""
    private var numeric: (String) -> Boolean = { false }
    private var name: String? = null
    private var kept = 0

    private class Ranked(val named: Named, val rank: Comparable<*>?, val turn: Long)

    private val ordered = question.near != null || question.order != null
    private var turn = 0L

    // The one to leave out first is on top.
    @Suppress("UNCHECKED_CAST")
    private val best = PriorityQueue<Ranked> { a, b ->
        val c = when {
            a.rank == null || b.rank == null -> 0
            a.rank is Double && b.rank is Double -> a.rank.compareTo(b.rank)
            // Numbers before words, in either order.
            a.rank is Double -> if (question.down) 1 else -1
            b.rank is Double -> if (question.down) -1 else 1
            else -> (a.rank as Comparable<Any>).compareTo(b.rank)
        }
        if (c != 0) (if (question.down && question.near == null) c else -c) else b.turn.compareTo(a.turn)
    }

    /** What follows is of layer [name]: [numeric] says which of its fields hold numbers, [naming] which says what a feature is called. */
    fun layer(name: String, numeric: (String) -> Boolean, naming: String?) {
        layer = name
        this.numeric = numeric
        this.name = naming
    }

    /** One feature, with its shape in longitude and latitude as [shape] gives it, asked only where the question needs it; [made] is when, if known. */
    fun take(fid: Long, properties: JsonObject, made: Instant?, shape: () -> JsonObject?) {
        val q = question
        fun meets(c: Condition) = c.met(properties[c.field], numeric(c.field))
        fun unread(c: Condition) = c.unread(properties[c.field])
        if (q.where.isNotEmpty() && !(if (q.any) q.where.any(::meets) else q.where.all(::meets))) {
            if (if (q.any) q.where.any(::unread) else q.where.all { meets(it) || unread(it) }) unread++
            return
        }
        val day = made?.atZone(zone)?.toLocalDate()
        if (q.days != null) {
            if (day == null) {
                undated++
                return
            }
            if (day !in q.days) return
        }
        val geometry by lazy(LazyThreadSafetyMode.NONE, shape)
        val group = when (q.by) {
            null -> null
            Question.DAY -> day?.toString()
            Question.LAYER -> layer
            else -> Condition.words(properties[q.by])?.trim()?.takeIf { it.isNotEmpty() }
        }
        if (q.where.any { it.op == Condition.Op.NOT_EQUALS && Condition.words(properties[it.field]).isNullOrBlank() }) blank++
        val sums = if (q.by == null) listOf(all) else listOf(all, groups.getOrPut(group) { Sum(question.figure?.turn) })
        for (s in sums) s.count++
        q.figure?.let { f ->
            val v = when (f.of) {
                Figure.LENGTH -> Shapes.lines(geometry).takeIf { it.isNotEmpty() }?.sumOf(Geodesic::length)
                Figure.AREA -> Shapes.areas(geometry).takeIf { it.isNotEmpty() }?.sumOf(Areas::area)
                else -> Condition.words(properties[f.of])?.let(Condition::number)
            }
            if (v != null) for (s in sums) s.add(v)
        }
        if (kept < MOST_FIDS) {
            fids.getOrPut(layer) { ArrayList() } += fid
            kept++
        }
        if (q.take <= 0) return
        turn++
        // The first to come stay, when no order is asked.
        if (!ordered && best.size >= q.take) return
        val called = name?.let { Condition.words(properties[it]) }?.takeIf { it.isNotBlank() }
        val ranked = if (q.near != null) {
            val at = nearest(q.near, geometry) ?: return
            val metres = Geodesic.distance(q.near, at)
            Ranked(Named(layer, fid, called, at, metres, Geodesic.azimuth(q.near, at)), metres, turn)
        } else {
            val value = q.order?.let { properties[it] }
            val words = Condition.words(value)?.takeIf { it.isNotBlank() }
            if (q.order != null && words == null) return
            Ranked(Named(layer, fid, called, middle(geometry), value = value), words?.let { Condition.number(it) ?: it }, turn)
        }
        best += ranked
        if (best.size > q.take) best.poll()
    }

    /** The features to name, the first first. */
    fun named(): List<Named> = PriorityQueue(best).let { q -> generateSequence { q.poll() }.map { it.named }.toList() }.reversed()

    companion object {
        /** How many of the features found are told by fid: enough to show in a table. */
        const val MOST_FIDS = 2_000

        private fun middle(geometry: JsonObject?): Xy? = Shapes.points(geometry).firstOrNull() ?: Shapes.box(geometry)?.let { Xy((it.minX + it.maxX) / 2, (it.minY + it.maxY) / 2) }

        /** The place of [geometry] nearest to [p], all in degrees: [p] itself within an area. Null for no shape. */
        internal fun nearest(p: Xy, geometry: JsonObject?): Xy? {
            val areas = Shapes.areas(geometry)
            if (Shapes.inAreas(p, areas)) return p
            // On a plane at p, true enough to tell which place is nearest; how far that is, the ellipsoid says.
            val east = cos(Math.toRadians(p.y))
            fun off(q: Xy): Pair<Double, Double> {
                var d = q.x - p.x
                if (d > 180) d -= 360 else if (d < -180) d += 360
                return d * east to q.y - p.y
            }
            var best: Xy? = null
            var least = Double.POSITIVE_INFINITY
            fun see(q: Xy) {
                val (x, y) = off(q)
                val d = x * x + y * y
                if (d < least) {
                    least = d
                    best = q
                }
            }
            Shapes.points(geometry).forEach(::see)
            for (line in Shapes.lines(geometry) + areas.flatten()) {
                line.singleOrNull()?.let(::see)
                for ((a, b) in line.zipWithNext()) {
                    val (ax, ay) = off(a)
                    val (bx, by) = off(b)
                    val length = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
                    val t = if (length == 0.0) 0.0 else (-(ax * (bx - ax) + ay * (by - ay)) / length).coerceIn(0.0, 1.0)
                    var dx = b.x - a.x
                    if (dx > 180) dx -= 360 else if (dx < -180) dx += 360
                    see(Xy(a.x + dx * t, a.y + (b.y - a.y) * t))
                }
            }
            return best
        }
    }
}
