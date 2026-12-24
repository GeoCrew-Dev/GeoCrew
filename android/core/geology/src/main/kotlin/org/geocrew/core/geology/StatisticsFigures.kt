package org.geocrew.core.geology

import kotlin.math.ceil
import kotlin.math.floor
import org.geocrew.core.project.Shapes.Xy

/** The words on the figures of numbers: how the count and the share are called, the mean, the mean and two standard deviations, the rest of the groups. */
class StatWords(val count: String, val share: String, val mean: String, val high: String, val rest: String)

/** Which numbers a scatter plot marks as standing out: above the mean and two standard deviations of either field. */
class Highs(val x: Double?, val y: Double? = null) {
    fun has(s: Sample): Boolean = (x != null && s.x > x) || (y != null && s.y > y)
}

/** The histogram, the box plot, the cumulative probability plot and the scatter plot of a layer's numbers. */
object StatisticsFigures {
    const val WIDTH = 100.0
    private const val HEIGHT = 62.0
    private const val TEXT = 2.8
    private const val DOT = 0.85

    // The chances a probability axis is marked at, in percent.
    private val CHANCES = listOf(0.01, 0.1, 1.0, 5.0, 10.0, 25.0, 50.0, 75.0, 90.0, 95.0, 99.0, 99.9, 99.99)

    /** An axis from [low] to [high] with marks at [ticks], each with what it says. */
    private class Scale(val low: Double, val high: Double, val ticks: List<Pair<Double, String>>) {
        fun part(v: Double) = if (high > low) (v - low) / (high - low) else 0.5
    }

    /** The axis for numbers from [low] to [high]; with [log], powers of ten, marked at round numbers. */
    private fun scale(low: Double, high: Double, log: Boolean, parts: Int = 6): Scale {
        // One number, or numbers all alike, stand in the middle.
        val pad = if (high > low) (high - low) * 0.04 else if (low == 0.0 || log) 0.5 else Math.abs(low) * 0.1
        val a = low - pad
        val b = high + pad
        if (log) {
            val decades = (floor(a).toInt()..ceil(b).toInt())
            val by = listOf(listOf(1.0, 2.0, 5.0), listOf(1.0, 3.0), listOf(1.0)).map { marks -> decades.flatMap { d -> marks.map { Math.log10(it) + d } }.filter { it in a..b } }
            val found = by.firstOrNull { it.size in 2..8 } ?: by.last().let { all -> all.filterIndexed { i, _ -> i % ceil(all.size / 8.0).toInt().coerceAtLeast(1) == 0 } }
            if (found.size >= 2) return Scale(a, b, found.map { it to Distribution.said(it, true, 3) })
            return Scale(a, b, listOf(low, high).distinct().map { it to Distribution.said(it, true, 3) })
        }
        return Scale(a, b, Rounds.multiples(a, b, Rounds.step(b - a, parts)).map { it to plain(it) })
    }

    /** The plot's frame: the axes with their marks and names, and places in it. */
    private class Plot(val x: Scale, val y: Scale, val xName: String, val yName: String, val frame: FigureFrame, val width: TextWidth, high: Double = HEIGHT) {
        val left = 7.0 + (y.ticks.maxOfOrNull { width(it.second, TEXT, false) } ?: 0.0)
        val right = WIDTH - 6.0
        val top = frame.top + if (yName.isEmpty()) 2.0 else 6.5
        val bottom = top + high
        val foot = bottom + 11.0

        fun at(vx: Double, vy: Double) = Xy(left + x.part(vx) * (right - left), bottom - y.part(vy) * (bottom - top))

        fun axes(paper: FigurePaper, inks: Inks, across: Boolean = true) {
            if (across) for ((v, _) in y.ticks) at(x.low, v).y.let { paper.line(listOf(Xy(left, it), Xy(right, it)), 0.1, inks.grid) }
            for ((v, text) in y.ticks) paper.text(text, Xy(left - 1.5 - width(text, TEXT, false), at(x.low, v).y + TEXT * 0.36), TEXT, inks.faint)
            var free = Double.NEGATIVE_INFINITY
            for ((v, text) in x.ticks) {
                val px = at(v, y.low).x
                paper.line(listOf(Xy(px, bottom), Xy(px, bottom + 1.0)), 0.2, inks.axis)
                val wide = width(text, TEXT, false)
                // One that would run into the number before it is left out.
                if (px - wide / 2 > free) {
                    paper.text(text, Xy(px - wide / 2, bottom + 1.6 + TEXT), TEXT, inks.faint)
                    free = px + wide / 2 + 1.0
                }
            }
            paper.line(listOf(Xy(left, bottom), Xy(right, bottom)), 0.25, inks.axis)
            val name = fitted(xName, TEXT + 0.2, right - left, width)
            paper.text(name, Xy((left + right - width(name, TEXT + 0.2, false)) / 2, bottom + 5.6 + TEXT), TEXT + 0.2, inks.ink)
            if (yName.isNotEmpty()) paper.text(fitted(yName, TEXT + 0.2, WIDTH - 10, width), Xy(5.0, top - 3.0), TEXT + 0.2, inks.ink)
        }

        /** Lines at the mean and at what stands out, up the plot, with their names over them. */
        fun lines(paper: FigurePaper, inks: Inks, words: StatWords, mean: Double, high: Double?) {
            val marks = listOfNotNull(Triple(mean, words.mean, inks.ink), high?.let { Triple(it, words.high, inks.alert) }).filter { it.first in x.low..x.high }
            for ((v, _, color) in marks) at(v, y.low).x.let { px -> for (d in dashes(listOf(Xy(px, bottom), Xy(px, top)), 1.6, 1.1)) paper.line(d, 0.35, color) }
            var free = Double.NEGATIVE_INFINITY
            marks.forEachIndexed { i, (v, text, color) ->
                val wide = width(text, TEXT, false)
                val px = (at(v, y.low).x + 0.8).coerceAtMost(right - wide)
                val row = if (px > free) 0 else i
                paper.text(text, Xy(px, top + TEXT + row * (TEXT + 1.0)), TEXT, color, halo = inks.paper)
                free = px + wide + 1.0
            }
        }
    }

    // A legend of the groups, for more than one.
    private fun legend(names: List<String>, rest: Int, samples: List<Sample>, words: StatWords, width: TextWidth): Legend {
        val counts = samples.groupingBy { it.group }.eachCount()
        val entries = names.mapIndexed { i, n -> Triple(i, n, counts[n] ?: 0) } + if (rest > 0 && names.isNotEmpty()) listOf(Triple(-1, words.rest, rest)) else emptyList()
        return Legend.of(entries, WIDTH - 2 * FigureFrame.MARGIN, width)
    }

    /** How many of [samples] fall in each class [width] wide: the mean and what stands out marked, those that do in a colour of their own. */
    fun histogram(samples: List<Sample>, classWidth: Double, log: Boolean, name: String, words: StatWords, width: TextWidth, title: String = "", notes: List<String> = emptyList()): Figure {
        val all = Summary(samples.map { it.x })
        val h = Histogram(samples, classWidth)
        val most = h.classes.maxOf { it.size }
        val step = Rounds.step(most.toDouble(), 5).coerceAtLeast(1.0)
        val x = scale(minOf(h.edge(0), all.min), maxOf(h.edge(h.classes.size), all.max), log)
        val y = Scale(0.0, most * 1.12, Rounds.multiples(0.0, most * 1.12, step).map { it to plain(it) })
        val frame = FigureFrame(WIDTH, title, notes, width)
        val plot = Plot(x, y, name, words.count, frame, width)
        val patches = h.classes.mapIndexedNotNull { k, inside ->
            if (inside.isEmpty()) return@mapIndexedNotNull null
            val a = plot.at(h.edge(k), 0.0)
            val b = plot.at(h.edge(k + 1), inside.size.toDouble())
            Patch(listOf(a, Xy(b.x, a.y), b, Xy(a.x, b.y)), inside.map { it.id }, k)
        }
        return Figure(WIDTH, frame.height(plot.foot), patches = patches) { inks ->
            frame.title(this, inks)
            plot.axes(this, inks)
            h.classes.forEachIndexed { k, inside ->
                val high = inside.count { all.high != null && it.x > all.high }
                fun bar(from: Int, to: Int, color: Int) {
                    if (to <= from) return
                    val a = plot.at(h.edge(k), from.toDouble())
                    val b = plot.at(h.edge(k + 1), to.toDouble())
                    val gap = minOf(0.15, (b.x - a.x) / 6)
                    area(listOf(listOf(Xy(a.x + gap, a.y), Xy(b.x - gap, a.y), Xy(b.x - gap, b.y), Xy(a.x + gap, b.y))), color)
                }
                bar(0, inside.size - high, inks.of(0))
                bar(inside.size - high, inside.size, inks.alert)
            }
            plot.lines(this, inks, words, all.mean, all.high)
            frame.notes(this, inks, plot.foot)
        }
    }

    /**
     * How large a share of [samples] lies at or below each, on a scale that
     * makes a straight line of normally distributed numbers, with the line
     * their mean and standard deviation give. The i-th of n stands at (i − ½) / n.
     */
    fun cumulative(samples: List<Sample>, log: Boolean, name: String, words: StatWords, width: TextWidth, title: String = "", notes: List<String> = emptyList()): Figure {
        val all = Summary(samples.map { it.x })
        val sorted = samples.sortedBy { it.x }
        val n = sorted.size
        val z = sorted.indices.map { Distribution.normalQuantile((it + 0.5) / n) }
        val low = minOf(z.first(), Distribution.normalQuantile(0.05))
        val high = maxOf(z.last(), Distribution.normalQuantile(0.95))
        val marks = CHANCES.map { Distribution.normalQuantile(it / 100) to plain(it) }.filter { it.first in low - 0.15..high + 0.15 }
        val y = Scale(low - 0.15, high + 0.15, marks)
        val frame = FigureFrame(WIDTH, title, notes, width)
        val plot = Plot(scale(all.min, all.max, log), y, name, words.share, frame, width)
        val spots = sorted.mapIndexed { i, s -> s to plot.at(s.x, z[i]) }
        val box = listOf(listOf(Xy(plot.left, plot.top), Xy(plot.right, plot.top), Xy(plot.right, plot.bottom), Xy(plot.left, plot.bottom)))
        return Figure(WIDTH, frame.height(plot.foot), spots.map { (s, at) -> Mark(at, DOT, listOf(s.id)) }) { inks ->
            frame.title(this, inks)
            plot.axes(this, inks)
            all.sd?.takeIf { it > 0 }?.let { sd -> inside(box) { line(listOf(plot.at(all.mean + sd * y.low, y.low), plot.at(all.mean + sd * y.high, y.high)), 0.25, inks.axis) } }
            for ((s, at) in spots) circle(at, DOT, if (all.high != null && s.x > all.high) inks.alert else inks.of(0), inks.paper, 0.1)
            plot.lines(this, inks, words, all.mean, all.high)
            frame.notes(this, inks, plot.foot)
        }
    }

    /**
     * A box for each group of [samples], or one for all without groups: the
     * middle half in the box, its middle a line, the whiskers as far as
     * numbers go within one and a half boxes of it, those beyond as dots,
     * the mean a diamond.
     */
    fun boxes(samples: List<Sample>, log: Boolean, name: String, words: StatWords, width: TextWidth, title: String = "", notes: List<String> = emptyList()): Figure {
        val all = Summary(samples.map { it.x })
        val names = Groups.of(samples.map { it.group })
        val rest = samples.filter { it.group !in names }
        val rows = names.mapIndexed { i, g -> Triple(i, g, samples.filter { it.group == g }) } +
            if (rest.isEmpty()) emptyList() else listOf(Triple(if (names.isEmpty()) 0 else -1, if (names.isEmpty()) "" else words.rest, rest))
        val frame = FigureFrame(WIDTH, title, notes, width)
        val row = 11.0
        val named = rows.map { (_, g, inside) -> if (g.isEmpty()) "" else "${fitted(g, TEXT, 24.0, width)} (${inside.size})" }
        // Each row's middle; the first on top.
        val y = Scale(-0.5, rows.size - 0.5, named.mapIndexed { i, g -> rows.size - 1.0 - i to g })
        val plot = Plot(scale(all.min, all.max, log), y, name, "", frame, width, high = rows.size * row + 6.0)
        val drawn = rows.mapIndexed { i, (series, _, inside) -> Triple(series, rows.size - 1.0 - i, inside) }.map { (series, at, inside) ->
            val s = Summary(inside.map { it.x })
            val (from, to) = s.whiskers
            Triple(series to at, s, inside.filter { it.x < from || it.x > to })
        }
        val marks = drawn.flatMap { (where, _, out) -> out.map { Mark(plot.at(it.x, where.second), DOT, listOf(it.id)) } }
        return Figure(WIDTH, frame.height(plot.foot), marks) { inks ->
            frame.title(this, inks)
            plot.axes(this, inks, across = false)
            plot.lines(this, inks, words, all.mean, all.high)
            for ((where, s, out) in drawn) {
                val (series, at) = where
                val color = inks.of(series)
                val middle = plot.at(all.min, at).y
                fun px(v: Double) = plot.at(v, at).x
                val half = 2.8
                val (from, to) = s.whiskers
                line(listOf(Xy(px(from), middle), Xy(px(to), middle)), 0.35, color)
                for (end in listOf(from, to)) line(listOf(Xy(px(end), middle - 1.4), Xy(px(end), middle + 1.4)), 0.35, color)
                val a = px(s.quantile(0.25))
                val b = px(s.quantile(0.75))
                val ring = listOf(Xy(a, middle - half), Xy(b, middle - half), Xy(b, middle + half), Xy(a, middle + half))
                area(listOf(ring), inks.paper)
                area(listOf(ring), faded(color, 0.3))
                line(ring + ring.first(), 0.35, color)
                px(s.quantile(0.5)).let { line(listOf(Xy(it, middle - half), Xy(it, middle + half)), 0.7, color) }
                mark(MarkShape.DIAMOND, Xy(px(s.mean), middle), 0.9, inks.ink, inks.paper)
                for (o in out) circle(Xy(px(o.x), middle), DOT, if (all.high != null && o.x > all.high) inks.alert else color, inks.paper, 0.1)
            }
            frame.notes(this, inks, plot.foot)
        }
    }

    /** Each of [samples] at its two numbers, those above the mean and two standard deviations of either in a colour of their own; else by group. */
    fun scatter(samples: List<Sample>, log: Boolean, xName: String, yName: String, words: StatWords, width: TextWidth, title: String = "", notes: List<String> = emptyList()): Figure {
        val xs = Summary(samples.map { it.x })
        val ys = Summary(samples.map { it.y })
        val highs = Highs(xs.high, ys.high)
        val names = Groups.of(samples.map { it.group })
        val series = names.withIndex().associate { (i, n) -> n to i }
        val frame = FigureFrame(WIDTH, title, notes, width)
        val plot = Plot(scale(xs.min, xs.max, log), scale(ys.min, ys.max, log), xName, yName, frame, width, high = 80.0)
        val spots = samples.map { it to plot.at(it.x, it.y) }
        val legend = legend(names, samples.count { it.group !in series }, samples, words, width)
        val foot = plot.foot + legend.height
        fun of(s: Sample) = if (names.isEmpty()) 0 else series[s.group] ?: -1
        return Figure(WIDTH, frame.height(foot), spots.map { (s, at) -> Mark(at, DOT, listOf(s.id)) }) { inks ->
            frame.title(this, inks)
            plot.axes(this, inks)
            for ((v, _) in plot.x.ticks) plot.at(v, plot.y.low).x.let { line(listOf(Xy(it, plot.top), Xy(it, plot.bottom)), 0.1, inks.grid) }
            for ((mean, vertical) in listOf(xs.high to true, ys.high to false)) if (mean != null) {
                val ends = if (vertical) plot.at(mean, plot.y.low).x.let { listOf(Xy(it, plot.bottom), Xy(it, plot.top)) } else plot.at(plot.x.low, mean).y.let { listOf(Xy(plot.left, it), Xy(plot.right, it)) }
                val shows = if (vertical) mean in plot.x.low..plot.x.high else mean in plot.y.low..plot.y.high
                if (shows) for (d in dashes(ends, 1.6, 1.1)) line(d, 0.3, inks.alert)
            }
            for ((s, at) in spots) {
                mark(MarkShape.of(of(s)), at, DOT, inks.of(of(s)), inks.paper)
                if (highs.has(s)) circle(at, DOT + 0.6, null, inks.alert, 0.35)
            }
            legend.draw(this, inks, FigureFrame.MARGIN, plot.foot) { at, k -> mark(MarkShape.of(k), at, DOT * 1.2, inks.of(k)) }
            frame.notes(this, inks, foot)
        }
    }

    /** How unlike the samples are by how far apart they are: a dot for each of [steps] (distance, half the mean square of the difference), the larger the more pairs it has, and the variogram [fitted] through them, its [range] marked; the names say what the axes are. */
    fun variogram(steps: List<Triple<Double, Double, Long>>, fitted: (Double) -> Double, range: Double, xName: String, yName: String, rangeName: String, width: TextWidth, title: String = "", notes: List<String> = emptyList()): Figure {
        val far = steps.maxOf { it.first } * 1.05
        val top = maxOf(steps.maxOf { it.second }, fitted(far)).let { if (it > 0) it else 1.0 } * 1.08
        fun axis(high: Double) = Scale(0.0, high, Rounds.multiples(0.0, high, Rounds.step(high, 6)).map { it to plain(it) })
        val frame = FigureFrame(WIDTH, title, notes, width)
        val plot = Plot(axis(far), axis(top), xName, yName, frame, width)
        val most = steps.maxOf { it.third }.toDouble()
        return Figure(WIDTH, frame.height(plot.foot)) { inks ->
            frame.title(this, inks)
            plot.axes(this, inks)
            if (range in 0.0..far) plot.at(range, 0.0).x.let { px ->
                for (d in dashes(listOf(Xy(px, plot.bottom), Xy(px, plot.top)), 1.6, 1.1)) line(d, 0.3, inks.faint)
                val wide = width(rangeName, TEXT, false)
                text(rangeName, Xy((px + 0.8).coerceAtMost(plot.right - wide), plot.bottom - 1.6), TEXT, inks.faint, halo = inks.paper)
            }
            line((0..CURVE).map { i -> (far * maxOf(i, 0) / CURVE).let { plot.at(it, fitted(maxOf(it, far * 1e-6))) } }, 0.5, inks.alert)
            for ((h, g, n) in steps) circle(plot.at(h, g), DOT * (0.8 + Math.sqrt(n / most)), inks.of(0), inks.paper, 0.15)
            frame.notes(this, inks, plot.foot)
        }
    }

    private const val CURVE = 120
}
