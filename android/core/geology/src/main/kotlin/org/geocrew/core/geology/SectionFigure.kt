package org.geocrew.core.geology

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

/** What a section's figure says besides numbers: [height] at its side when the first stop's height is known, [rise] when it is not; [scale] and [direction] before theirs. */
class SectionWords(val height: String, val rise: String, val scale: String, val direction: String, val dip: (Planes.Plane) -> String)

/**
 * A measured section as it is drawn: the ground as walked, level and height
 * at one scale, and under it a strip of each bed at its apparent dip on the
 * line of the drawing, filled with its rock's pattern; the stops, the beds'
 * numbers and the attitudes measured. Not turned: the traverse runs from left to right.
 */
object SectionFigure {
    val SCALES: List<Int> = listOf(10, 20, 25, 50, 100, 200, 250, 500, 1_000, 2_000, 2_500, 5_000, 10_000, 20_000, 25_000, 50_000)

    enum class Size(val width: Double, internal val strip: Double) { PAGE(250.0, 15.0), SCREEN(100.0, 9.0) }

    private const val TEXT = 2.6
    private const val MARGIN = 3.0
    private const val SIDE = 11.0

    private fun wide(s: MeasuredSection, unfolded: Boolean): Pair<Double, Double> {
        val xs = s.legs.indices.flatMap { listOf(s.drawn(it, 0.0, unfolded).x, s.drawn(it, s.legs[it].length, unfolded).x) }
        return xs.min() to xs.max()
    }

    /** The largest scale at which [section] is no wider than a page of [size]: of those people use, or on a screen, where nobody measures with a ruler, the one that fills it. */
    fun scaleFor(section: MeasuredSection, unfolded: Boolean, size: Size = Size.PAGE): Int {
        val (a, b) = wide(section, unfolded)
        val room = size.width - 2 * MARGIN - SIDE - 1.6 * size.strip
        val tall = section.stations.maxOf { it.up } - section.stations.minOf { it.up }
        // No higher than wide: a cliff's section would leave the page.
        val least = max((b - a) * 1000 / room, tall * 1000 / (size.width * 0.6))
        if (size == Size.SCREEN) {
            val tens = Math.pow(10.0, Math.floor(Math.log10(max(least, 1.0))) - 1)
            return max((Math.ceil(least / tens - 1e-9) * tens).toInt(), 1)
        }
        return SCALES.firstOrNull { it >= least } ?: Math.ceil(least / 10_000).toInt() * 10_000
    }

    /**
     * The way a bed runs into the ground in the drawing, of length 1 with y
     * down: as steep as its apparent dip going [azimuth], away from a ground
     * that rises [slope] degrees in the drawing to the right.
     */
    internal fun into(plane: Planes.Plane, azimuth: Double, slope: Double): Xy {
        val d = Math.toRadians(plane.dip)
        // Along the drawing 1, down tan(dip) cos(angle between): kept as two parts, for upright beds.
        var x = cos(d)
        var y = sin(d) * (plane.dipDirection?.let { cos(Math.toRadians(azimuth - it)) } ?: 0.0)
        // Upright beds along the drawing show as upright all the same.
        if (abs(x) < 1e-9 && abs(y) < 1e-9) y = 1.0
        val n = hypot(x, y)
        x /= n
        y /= n
        val g = Math.toRadians(slope)
        // Down from the ground: (sin g, cos g), with y down.
        if (x * sin(g) + y * cos(g) < 0) {
            x = -x
            y = -y
        }
        return Xy(x, y)
    }

    private fun between(a: Xy, b: Xy): Xy {
        val x = a.x + b.x
        val y = a.y + b.y
        val n = hypot(x, y)
        return if (n < 0.2) a else Xy(x / n, y / n)
    }

    // Whether the lines from [p] going [v] and from [q] going [w] meet within [reach].
    private fun crossing(p: Xy, v: Xy, q: Xy, w: Xy, reach: Double): Boolean {
        val d = v.x * w.y - v.y * w.x
        if (abs(d) < 1e-9) return false
        val s = ((q.x - p.x) * w.y - (q.y - p.y) * w.x) / d
        val t = ((q.x - p.x) * v.y - (q.y - p.y) * v.x) / d
        return s in 0.0..reach && t in 0.0..reach
    }

    fun of(section: MeasuredSection, scale: Int, unfolded: Boolean, words: SectionWords, width: TextWidth, size: Size = Size.PAGE, title: String = "", notes: List<String> = emptyList()): Figure {
        require(scale > 0) { "a scale is 1 to more than 0" }
        val unit = 1000.0 / scale
        val (x0, x1) = wide(section, unfolded)
        val base = section.legs.first().height ?: 0.0
        val high = section.stations.maxOf { it.up }
        val low = section.stations.minOf { it.up }
        // A figure wider than the page when the scale asked for makes it so.
        val whole = max(size.width, 2 * MARGIN + SIDE + 1.6 * size.strip + (x1 - x0) * unit)
        val frame = FigureFrame(whole, title, notes, width)
        // Attitudes stand on the ground, at a slant.
        val over = 15.0
        val left = MARGIN + SIDE + size.strip * 0.6
        fun at(p: Xy) = Xy(left + (p.x - x0) * unit, frame.top + 5.0 + over + (high - p.y) * unit)
        fun ground(leg: Int, s: Double) = at(section.drawn(leg, s, unfolded))
        fun azimuth(leg: Int) = if (unfolded) section.legs[leg].azimuth else section.direction

        // The way each bed runs into the ground; two beds share the line between them, at the middle of their ways.
        val tops = section.layers.map { l ->
            l.pieces.flatMap { p -> listOf(ground(p.leg, p.from), ground(p.leg, p.to)) }.fold(ArrayList<Xy>()) { out, p -> out.apply { if (isEmpty() || hypot(last().x - p.x, last().y - p.y) > 1e-6) add(p) } }
        }
        val own = section.layers.mapIndexed { i, l ->
            val top = tops[i]
            val slope = Math.toDegrees(kotlin.math.atan2(top.first().y - top.last().y, max(top.last().x - top.first().x, 1e-9)))
            l.plane?.let { into(it, azimuth(l.pieces.maxBy { p -> p.to - p.from }.leg), slope) }
        }
        class Strip(val layer: SectionLayer, val top: List<Xy>, val foot: List<Xy>, val way: Xy?)
        val strips = ArrayList<Strip>()
        var before: Xy? = null
        for ((i, l) in section.layers.withIndex()) {
            val way = own[i]
            val top = tops[i]
            if (way == null) {
                strips += Strip(l, top, top.map { Xy(it.x, it.y + size.strip) }, null)
                continue
            }
            val start = before ?: way
            var next = own.getOrNull(i + 1)?.let { between(way, it) } ?: way
            // Lines that would cross within the strip are kept side by side: a thin bed between two that dip otherwise.
            if (crossing(top.first(), start, top.last(), next, size.strip * 1.05)) next = start
            before = next
            // From one side's way to the other's along the ground.
            val far = top.zipWithNext().runningFold(0.0) { sum, (a, b) -> sum + hypot(b.x - a.x, b.y - a.y) }
            val foot = top.mapIndexed { k, p -> (far[k] / max(far.last(), 1e-9)).let { t -> Xy(p.x + (start.x + (next.x - start.x) * t) * size.strip, p.y + (start.y + (next.y - start.y) * t) * size.strip) } }
            strips += Strip(l, top, foot, way)
        }
        val stops = section.stations.indices.map { i -> if (i == 0) ground(0, 0.0) else ground(i - 1, section.legs[i - 1].length) }
        val foot = max(at(Xy(0.0, low)).y, strips.flatMap { it.foot }.maxOfOrNull { it.y } ?: 0.0) + 6.0
        val rocks = section.layers.mapNotNull { RockPatterns.of(it.bed.rock) }.distinct()
        val chinese = words.scale.any { it.code > 0x2e80 }
        // The legend: a box of each pattern and its name.
        val swatches = ArrayList<Triple<RockPattern, Double, Double>>()
        var lx = MARGIN
        var ly = foot + 5.0
        for (r in rocks) {
            val w = 9.0 + width(r.name(chinese), TEXT, false) + 4.0
            if (lx + w > whole - MARGIN && lx > MARGIN) {
                lx = MARGIN
                ly += 6.5
            }
            swatches += Triple(r, lx, ly)
            lx += w
        }
        val end = if (rocks.isEmpty()) foot + 4.0 else ly + 6.0

        val patches = strips.mapIndexed { i, s -> Patch(s.top + s.foot.reversed(), listOf(s.layer.bed.id), i) }
        return Figure(whole, frame.height(end), patches = patches) { inks ->
            frame.title(this, inks)
            frame.notes(this, inks, end)
            for (s in strips) {
                val ring = s.top + s.foot.reversed()
                RockPatterns.of(s.layer.bed.rock)?.takeIf { s.way != null }?.let { fill(listOf(ring), it, inks.ink, size = if (size == Size.SCREEN) 0.8 else 1.0) }
                if (s.way != null) {
                    line(listOf(s.top.first(), s.foot.first()), 0.25, inks.ink)
                    line(listOf(s.top.last(), s.foot.last()), 0.25, inks.ink)
                } else {
                    // Where it begins and ends is known, how it dips is not.
                    for (p in listOf(s.top.first(), s.top.last())) line(listOf(p, Xy(p.x, p.y + 3.0)), 0.25, inks.faint)
                }
            }
            // The beds' numbers under their strips, those that would run into the last left out.
            val named = ArrayList<Xy>()
            for (s in strips) {
                val m = Xy((s.foot.first().x + s.foot.last().x) / 2, (s.foot.first().y + s.foot.last().y) / 2)
                val w = s.way ?: Xy(0.0, 1.0)
                val c = Xy(m.x + w.x * 2.8, m.y + w.y * 2.8)
                val wide = width(s.layer.bed.name, TEXT, false)
                if (s.layer.bed.name.isEmpty() || named.any { abs(it.x - c.x) < wide + 1.0 && abs(it.y - c.y) < TEXT + 0.6 }) continue
                named += c
                text(s.layer.bed.name, Xy(c.x - wide / 2, c.y + TEXT * 0.36), TEXT, inks.ink, halo = inks.paper)
            }
            for (i in section.legs.indices) line(listOf(stops[i], stops[i + 1]), 0.45, inks.ink)
            // The stops, then the attitudes between them where there is room.
            val taken = ArrayList<Double>()
            stops.forEachIndexed { i, p ->
                line(listOf(p, Xy(p.x, p.y - 2.6)), 0.2, inks.faint)
                circle(p, 0.6, inks.ink)
                val name = section.stations[i].name
                if (taken.none { abs(it - p.x) < width(name, TEXT, false) + 0.8 }) text(name, Xy(p.x - width(name, TEXT, false) / 2, p.y - 3.2), TEXT, inks.faint, halo = inks.paper)
                taken += p.x
            }
            for (s in strips) if (s.layer.bed.attitude != null) {
                val half = s.top.first().let { a -> s.top.last().let { b -> Xy((a.x + b.x) / 2, 0.0) } }
                // On the ground at that place.
                val p = s.top.zipWithNext().firstOrNull { (a, b) -> half.x in min(a.x, b.x)..max(a.x, b.x) && a.x != b.x }?.let { (a, b) -> Xy(half.x, a.y + (b.y - a.y) * (half.x - a.x) / (b.x - a.x)) } ?: s.top.first()
                if (taken.any { abs(it - p.x) < TEXT + 0.9 }) continue
                taken += p.x
                line(listOf(p, Xy(p.x, p.y - 1.4)), 0.2, inks.series[0])
                text(words.dip(s.layer.bed.attitude), Xy(p.x + TEXT * 0.3, p.y - 1.8), TEXT, inks.series[0], turn = -65.0, halo = inks.paper)
            }
            // The heights at the side.
            val step = STEPS.first { it * unit >= TEXT * 2 }
            val sx = MARGIN + SIDE - 1.0
            val lowest = base + low
            val highest = base + high
            val first = Math.floor(lowest / step + 1e-9).toLong()
            val last = Math.ceil(highest / step - 1e-9).toLong().coerceAtLeast(first + 1)
            fun side(h: Double) = at(Xy(0.0, h - base)).y
            line(listOf(Xy(sx, side(first * step)), Xy(sx, side(last * step))), 0.25, inks.ink)
            for (k in first..last) {
                val y = side(k * step)
                line(listOf(Xy(sx - 1.0, y), Xy(sx, y)), 0.25, inks.ink)
                val t = ColumnFigure.plain(k * step)
                text(t, Xy(sx - 1.6 - width(t, TEXT, false), y + TEXT * 0.36), TEXT, inks.ink)
            }
            text(if (section.legs.first().height != null) words.height else words.rise, Xy(MARGIN, frame.top + 3.0), TEXT, inks.ink)
            val way = "${words.scale} 1:$scale" + if (unfolded) "" else "    ${words.direction} ${String.format(Locale.ROOT, "%.0f", section.direction % 360).let { if (it == "360") "0" else it }}°  →"
            text(way, Xy(whole - MARGIN - width(way, TEXT, false), frame.top + 3.0), TEXT, inks.ink)
            for ((r, x, y) in swatches) {
                val box = listOf(Xy(x, y), Xy(x + 8.0, y), Xy(x + 8.0, y + 4.6), Xy(x, y + 4.6))
                fill(listOf(box), r, inks.ink, Xy(x, y), if (size == Size.SCREEN) 0.8 else 1.0)
                line(box + box.first(), 0.2, inks.ink)
                text(r.name(chinese), Xy(x + 9.0, y + 3.4), TEXT, inks.ink)
            }
        }
    }

    private val STEPS = generateSequence(0.1) { it * 10 }.take(7).flatMap { sequenceOf(it, it * 2, it * 5) }.toList()
}
