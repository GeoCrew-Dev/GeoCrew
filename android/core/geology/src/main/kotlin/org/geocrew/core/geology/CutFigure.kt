package org.geocrew.core.geology

import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

/** What a cut section's figure says besides numbers: [height] at its side, [across] and [up] before its two scales, [direction] before its way, [ends] at its start and end. */
class CutWords(val height: String, val across: String, val up: String, val direction: String, val ends: Pair<String, String>, val dip: (Planes.Plane) -> String)

/**
 * A section cut from the map as it is drawn: the ground, and under it a strip
 * of each unit with its rock's pattern, no deeper than what the map can say.
 * The lines between units run in as the attitude nearest on the section does,
 * dashed, as nobody saw them there; with no attitude they are not drawn.
 * Faults that say how they dip run in at that. Heights may be drawn larger
 * than distances; dips are then drawn steeper too, the numbers written stay true.
 */
object CutFigure {
    private const val TEXT = 2.6
    private const val MARGIN = 3.0
    private const val SIDE = 13.0
    // Room over the ground for attitudes at a slant, and the names of the ends.
    private const val OVER = 17.0

    /** How many times larger heights may be drawn. */
    val HIGHS: List<Int> = listOf(1, 2, 5, 10)

    private fun room(size: SectionFigure.Size) = size.width - 2 * MARGIN - SIDE - 1.6 * size.strip

    /** The largest scale at which a section of [length] metres is no wider than a page of [size]. */
    fun scaleFor(length: Double, size: SectionFigure.Size = SectionFigure.Size.PAGE): Int {
        val least = length * 1000 / room(size)
        if (size == SectionFigure.Size.SCREEN) {
            val tens = Math.pow(10.0, Math.floor(Math.log10(max(least, 1.0))) - 1)
            return max((Math.ceil(least / tens - 1e-9) * tens).toInt(), 1)
        }
        return SectionFigure.SCALES.firstOrNull { it >= least } ?: Math.ceil(least / 10_000).toInt() * 10_000
    }

    /** The figure of [section] at 1:[scale], heights [high] times as large; null when no height of the ground is known. */
    fun of(section: CutSection, scale: Int, high: Int, words: CutWords, width: TextWidth, size: SectionFigure.Size = SectionFigure.Size.PAGE, title: String = "", notes: List<String> = emptyList()): Figure? {
        require(scale > 0 && high > 0) { "a scale is 1 to more than 0" }
        val heights = section.ground.mapNotNull { it.second }
        if (heights.isEmpty()) return null
        val unit = 1000.0 / scale
        val top = heights.max()
        val low = heights.min()
        val line = section.line
        val whole = max(size.width, 2 * MARGIN + SIDE + 1.6 * size.strip + line.length * unit)
        val frame = FigureFrame(whole, title, notes, width)
        val left = MARGIN + SIDE + size.strip * 0.6
        fun up(h: Double) = frame.top + 5.0 + OVER + (top - h) * unit * high
        fun ground(s: Double): Xy? = section.height(s)?.let { Xy(left + s * unit, up(it)) }
        // How steep the drawn ground rises to the right about s.
        fun slope(s: Double): Double {
            val a = ground(max(s - 1.0 / unit, 0.0))
            val b = ground(minOf(s + 1.0 / unit, line.length))
            return if (a == null || b == null || b.x - a.x < 1e-9) 0.0 else Math.toDegrees(kotlin.math.atan2(a.y - b.y, b.x - a.x))
        }
        fun way(plane: Planes.Plane, s: Double) = SectionFigure.into(plane, line.azimuth(s), slope(s), high.toDouble())

        class Strip(val unit: CutUnit, val top: List<Xy>, val foot: List<Xy>)
        val strips = ArrayList<Strip>()
        val contacts = ArrayList<List<Xy>>()
        for (u in section.units) {
            // The ground of the unit; where a height is not known it is drawn in pieces.
            val marks = listOf(u.from) + section.ground.map { it.first }.filter { it > u.from && it < u.to } + u.to
            val runs = ArrayList<ArrayList<Pair<Double, Xy>>>().apply { add(ArrayList()) }
            for (s in marks) ground(s)?.let { runs.last() += s to it } ?: run { if (runs.last().isNotEmpty()) runs += ArrayList<Pair<Double, Xy>>() }
            for (run in runs) if (run.size > 1) {
                val (a, b) = run.first() to run.last()
                val start = section.attitudeAt(a.first)?.let { way(it.plane, a.first) }
                var end = section.attitudeAt(b.first)?.let { way(it.plane, b.first) }
                val deep = if (start == null) 4.0 else size.strip
                // Sides that would meet within the strip are kept side by side.
                if (start != null && end != null && SectionFigure.crossing(a.second, start, b.second, end, deep * 1.05)) end = start
                val (v, w) = (start ?: Xy(0.0, 1.0)) to (end ?: Xy(0.0, 1.0))
                val far = run.zipWithNext().runningFold(0.0) { sum, (p, q) -> sum + hypot(q.second.x - p.second.x, q.second.y - p.second.y) }
                strips += Strip(u, run.map { it.second }, run.mapIndexed { k, (_, p) -> (far[k] / max(far.last(), 1e-9)).let { t -> Xy(p.x + (v.x + (w.x - v.x) * t) * deep, p.y + (v.y + (w.y - v.y) * t) * deep) } })
                if (start != null && a.first > 0 && a.first == u.from) contacts += listOf(a.second, Xy(a.second.x + v.x * deep, a.second.y + v.y * deep))
            }
        }
        val faults = section.boundaries.mapNotNull { b -> ground(b.at)?.let { p -> Triple(b, p, b.plane?.let { way(it, b.at) }?.let { v -> Xy(p.x + v.x * size.strip * 1.3, p.y + v.y * size.strip * 1.3) }) } }
        val foot = max(up(low), max(strips.flatMap { it.foot }.maxOfOrNull { it.y } ?: 0.0, faults.mapNotNull { it.third?.y }.maxOrNull() ?: 0.0)) + 6.0
        val chinese = words.height.any { it.code > 0x2e80 }
        val legend = RockLegend(section.units.mapNotNull { RockPatterns.of(it.rock) }.distinct(), chinese, MARGIN, whole - MARGIN, foot, width)
        val side = HeightSide(MARGIN + SIDE - 1.0, low, top, unit * high)

        // Each by the unit it is of, by its place in the section's.
        val patches = strips.map { s -> Patch(s.top + s.foot.reversed(), listOf(s.unit.id), section.units.indexOf(s.unit)) }
        return Figure(whole, frame.height(legend.foot), patches = patches) { inks ->
            frame.title(this, inks)
            frame.notes(this, inks, legend.foot)
            for (s in strips) RockPatterns.of(s.unit.rock)?.let { fill(listOf(s.top + s.foot.reversed()), it, inks.ink, size = if (size == SectionFigure.Size.SCREEN) 0.8 else 1.0) }
            for (c in contacts) dashed(this, c.first(), c.last(), inks.ink)
            // The units' names under their strips, those that would run into the last left out.
            val named = ArrayList<Xy>()
            for (s in strips) {
                val m = Xy((s.foot.first().x + s.foot.last().x) / 2, max(s.foot.first().y, s.foot.last().y) + 3.2)
                val wide = width(s.unit.name, TEXT, false)
                if (s.unit.name.isEmpty() || named.any { kotlin.math.abs(it.x - m.x) < (wide + it.y) / 2 + 1.0 }) continue
                named += Xy(m.x, wide)
                text(s.unit.name, Xy(m.x - wide / 2, m.y), TEXT, inks.ink, halo = inks.paper)
            }
            for ((a, b) in section.ground.zipWithNext()) {
                val (p, q) = (ground(a.first) ?: continue) to (ground(b.first) ?: continue)
                line(listOf(p, q), 0.45, inks.ink)
            }
            // Faults over the rest, then the attitudes where there is room.
            val taken = Taken()
            for ((b, p, end) in faults) {
                line(listOf(Xy(p.x, p.y - 3.0), end ?: p), 0.5, inks.alert)
                if (b.name.isNotEmpty() && taken.free(p.x, TEXT + 0.9)) text(b.name, Xy(p.x + TEXT * 0.3, p.y - 3.4), TEXT, inks.alert, turn = -65.0, halo = inks.paper)
            }
            for (i in 1 until line.points.size - 1) ground(line.marks[i])?.let { p ->
                line(listOf(p, Xy(p.x, p.y - 6.0)), 0.2, inks.faint)
                val t = degrees(line.azimuth(line.marks[i])) + "→"
                if (taken.free(p.x, TEXT + 0.9)) text(t, Xy(p.x + 0.6, p.y - 6.4), TEXT, inks.faint, halo = inks.paper)
            }
            for (a in section.attitudes) {
                val p = ground(a.at) ?: continue
                val v = way(a.plane, a.at)
                line(listOf(p, Xy(p.x + v.x * 5.0, p.y + v.y * 5.0)), 0.35, inks.series[0])
                if (taken.free(p.x, TEXT + 0.9)) text(words.dip(a.plane), Xy(p.x + TEXT * 0.3, p.y - 1.8), TEXT, inks.series[0], turn = -65.0, halo = inks.paper)
            }
            for ((s, name) in listOf(0.0 to words.ends.first, line.length to words.ends.second)) {
                val x = left + s * unit
                text(name, Xy(x - width(name, 3.4, true) / 2, frame.top + 7.5), 3.4, inks.ink, bold = true)
            }
            side.draw(this, inks, width, ::up)
            text(words.height, Xy(MARGIN, frame.top + 3.0), TEXT, inks.ink)
            val said = "${words.across} 1:$scale    ${words.up} 1:${ColumnFigure.plain(scale.toDouble() / high)}    ${words.direction} ${degrees(line.azimuth(0.0))} →"
            text(said, Xy(whole - MARGIN - width(said, TEXT, false), frame.top + 3.0), TEXT, inks.ink)
            legend.draw(this, inks, if (size == SectionFigure.Size.SCREEN) 0.8 else 1.0)
        }
    }

    private fun degrees(a: Double) = String.format(Locale.ROOT, "%.0f", a).let { if (it == "360") "0" else it } + "°"

    private fun dashed(paper: FigurePaper, a: Xy, b: Xy, color: Int) {
        val far = hypot(b.x - a.x, b.y - a.y)
        if (far <= 0) return
        var s = 0.0
        while (s < far) {
            val e = minOf(s + 1.6, far)
            paper.line(listOf(Xy(a.x + (b.x - a.x) * s / far, a.y + (b.y - a.y) * s / far), Xy(a.x + (b.x - a.x) * e / far, a.y + (b.y - a.y) * e / far)), 0.25, color)
            s += 2.6
        }
    }
}
