package org.geocrew.core.geology

import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy

/** What a stereonet shows and how. */
data class NetOptions(
    val net: Stereonet.Net = Stereonet.Net.EQUAL_AREA,
    /** Each plane as its pole, the line at right angles to it; lines always show. */
    val poles: Boolean = true,
    /** Each plane as the curve it cuts the half sphere in. */
    val circles: Boolean = false,
    /** Lines of equal density, over all the directions; none when null. */
    val density: Stereonet.Density? = null,
    val means: Boolean = false,
    val axes: Boolean = false,
    /** The net's own lines, every 10 degrees. */
    val grid: Boolean = false,
)

/**
 * What the directions of one group come to: their [name] (null without
 * groups, or for the rest), its [series] (-1 for the rest), the mean of its
 * planes and of its lines, and the axis its planes fold about, or why none.
 */
class NetGroup(val name: String?, val series: Int, val readings: List<Reading>) {
    val planes: List<Planes.Plane> = readings.mapNotNull { it.plane }
    val lines: List<Planes.Line> = readings.mapNotNull { it.line }
    val meanPlane: Planes.Mean? = Planes.mean(planes)

    /**
     * Whether [meanPlane] stands for none of the planes: they are scattered
     * all ways, or are of two sets such as a fold's limbs, which may lie
     * close together each (k is then not small) with the mean between them.
     */
    val meanIsNone: Boolean = meanPlane != null && planes.size > 2 && ((meanPlane.k ?: Double.MAX_VALUE) < 5 || planes.none { Planes.between(it, meanPlane.plane) <= 20 })

    // A line is the pole of the plane at right angles to it, so their means are worked out alike.
    val meanLine: Planes.Mean? = Planes.mean(lines.map { Planes.Plane((it.trend + 180) % 360, 90 - it.plunge) })

    /** The mean of the lines as a line. */
    val line: Planes.Line? = meanLine?.let { Planes.lineOf(Planes.pole(it.plane)) }

    /** The axis the planes fold about, or why there is none to be told. */
    val axis: Pair<Planes.Line?, Planes.NoAxis?> = Planes.foldAxis(planes)
}

/** The directions of a stereonet in their groups, worked out once for however it is drawn. */
class NetData(val readings: Readings, grouped: Boolean) {
    val groups: List<NetGroup> = if (!grouped) {
        listOf(NetGroup(null, 0, readings.items))
    } else {
        val names = Groups.of(readings.items.map { it.group })
        val rest = readings.items.filter { it.group !in names }
        val by = readings.items.groupBy { it.group }
        names.mapIndexed { i, name -> NetGroup(name, i, by.getValue(name)) } + if (rest.isEmpty()) emptyList() else listOf(NetGroup(null, -1, rest))
    }
}

/** A stereonet drawn ([figure]), with the levels its lines of equal density stand at and the highest density. */
class NetDrawn(val figure: Figure, val levels: List<Double>, val highest: Double)

/** The words on a stereonet: north and the other three, what the rest of the groups and one without a name are called, and what its lines of equal density count. */
class NetWords(val north: String, val east: String, val south: String, val west: String, val rest: String, val levels: String)

object StereonetFigure {
    const val WIDTH = 100.0
    private const val RADIUS = 41.0
    private const val POLE = 0.95
    private const val TEXT = 3.0
    private const val ROW = 4.6

    /**
     * Draws [data] as [options] say, under [title] and over [notes] (both
     * may be empty). [look] is asked now and then whether to go on.
     */
    fun of(data: NetData, options: NetOptions, words: NetWords, width: TextWidth, title: String = "", notes: List<String> = emptyList(), look: () -> Unit = {}): NetDrawn {
        val frame = FigureFrame(WIDTH, title, notes, width)
        val centre = Xy(WIDTH / 2, frame.top + 6.0 + RADIUS)
        fun on(p: Xy) = Xy(centre.x + p.x * RADIUS, centre.y - p.y * RADIUS)
        val net = options.net
        val items = data.groups.flatMap { g -> g.readings.map { g to it } }

        val levels: List<Double>
        val highest: Double
        val lines: List<Pair<Double, List<List<Xy>>>>
        if (options.density != null && items.isNotEmpty()) {
            val grid = Stereonet.density(items.map { it.second.direction }, net, options.density, look = look)
            highest = grid.highest
            levels = Isolines.levels(highest, if (options.density == Stereonet.Density.KAMB) 2.0 else 1.0)
            lines = levels.map { level -> look(); level to Isolines.at(grid, level).flatMap { Isolines.withinCircle(it, 1.0) }.map { it.map(::on) } }
        } else {
            highest = 0.0
            levels = emptyList()
            lines = emptyList()
        }

        val circles = if (options.circles) items.mapNotNull { (g, r) -> r.plane?.let { p -> look(); g.series to Stereonet.greatCircle(p, net).map(::on) } } else emptyList()
        val spots = items.filter { (_, r) -> r.line != null || options.poles }.map { (g, r) -> Triple(g.series, on(Stereonet.place(r.direction, net)), r.id) }
        val grid = if (options.grid) {
            (10..80 step 10).flatMap { d ->
                listOf(
                    Stereonet.greatCircle(Planes.Plane(90.0, d.toDouble()), net, 5.0), Stereonet.greatCircle(Planes.Plane(270.0, d.toDouble()), net, 5.0),
                    Stereonet.smallCircle(d.toDouble(), net), Stereonet.smallCircle(180.0 - d, net),
                )
            } + listOf(listOf(Xy(0.0, 1.0), Xy(0.0, -1.0)), listOf(Xy(-1.0, 0.0), Xy(1.0, 0.0)))
        } else {
            emptyList()
        }.map { it.map(::on) }

        val named = data.groups.size > 1 || data.groups.any { it.name != null }
        val legend = Legend.of(if (named) data.groups.map { Triple(it.series, it.name ?: words.rest, it.readings.size) } else emptyList(), WIDTH - 2 * FigureFrame.MARGIN, width)
        val below = centre.y + RADIUS + 7.0
        val scale = if (levels.isEmpty()) 0.0 else ROW + 1.0
        val foot = below + legend.height + scale
        val height = frame.height(foot)
        val figure = Figure(WIDTH, height, spots.map { (_, at, id) -> Mark(at, POLE, listOf(id)) }) { inks ->
            frame.title(this, inks)
            for (l in grid) line(l, 0.1, inks.grid)
            for ((series, l) in circles) line(l, 0.15, faded(inks.of(series), if (circles.size > 200) 0.35 else 0.75))
            lines.forEachIndexed { i, (_, parts) -> for (l in parts) line(l, 0.35, inks.step(i, levels.size)) }
            for ((series, at, _) in spots) mark(MarkShape.of(series), at, POLE, inks.of(series), inks.paper)
            for (g in data.groups) {
                val color = inks.of(g.series)
                if (options.means) {
                    g.meanPlane?.takeIf { g.planes.size > 1 }?.let { m ->
                        val round = Stereonet.greatCircle(m.plane, net).map(::on)
                        line(round, 1.0, inks.paper)
                        line(round, 0.6, color)
                        star(on(Stereonet.place(Planes.pole(m.plane), net)), color, inks)
                    }
                    g.line?.takeIf { g.lines.size > 1 }?.let { star(on(Stereonet.place(Stereonet.line(it.trend, it.plunge), net)), color, inks) }
                }
                if (options.axes) g.axis.first?.let { target(on(Stereonet.place(Stereonet.line(it.trend, it.plunge), net)), color, inks) }
            }
            // The rim over all of it, a tick every 10 degrees and a longer one at the four winds.
            circle(centre, RADIUS, null, inks.ink, 0.35)
            for (d in 0 until 360 step 10) {
                val v = Stereonet.line(d.toDouble(), 0.0)
                val out = 1 + (if (d % 90 == 0) 1.8 else 1.0) / RADIUS
                line(listOf(on(Xy(v[0], v[1])), on(Xy(v[0] * out, v[1] * out))), if (d % 90 == 0) 0.35 else 0.2, inks.ink)
            }
            winds(this, inks, centre, RADIUS, TEXT, width, words.north, words.east, words.south, words.west)
            legend.draw(this, inks, FigureFrame.MARGIN, below) { at, series -> mark(MarkShape.of(series), at, POLE * 1.15, inks.of(series)) }
            if (levels.isNotEmpty()) levels(this, inks, levels, words, width, below + legend.height)
            frame.notes(this, inks, foot)
        }
        return NetDrawn(figure, levels, highest)
    }

    // The levels, each a piece of its line and its number.
    private fun levels(paper: FigurePaper, inks: Inks, levels: List<Double>, words: NetWords, width: TextWidth, top: Double) {
        val foot = top + ROW * 0.8
        val name = words.levels
        paper.text(name, Xy(FigureFrame.MARGIN, foot), TEXT, inks.faint)
        var x = FigureFrame.MARGIN + width(name, TEXT, false) + 2.0
        levels.forEachIndexed { i, level ->
            val text = plain(level)
            val y = foot - TEXT * 0.35
            paper.line(listOf(Xy(x, y), Xy(x + 4, y)), 0.5, inks.step(i, levels.size))
            paper.text(text, Xy(x + 5, foot), TEXT, inks.ink)
            x += 5 + width(text, TEXT, false) + 2.5
        }
    }

    private fun FigurePaper.star(at: Xy, color: Int, inks: Inks) {
        val points = (0 until 10).map { i -> (Math.PI * i / 5).let { a -> (if (i % 2 == 0) 2.2 else 0.95).let { r -> Xy(at.x + r * Math.sin(a), at.y - r * Math.cos(a)) } } }
        line(points + points.first(), 0.7, inks.paper)
        area(listOf(points), color)
        line(points + points.first(), 0.2, inks.ink)
    }

    private fun FigurePaper.target(at: Xy, color: Int, inks: Inks) {
        circle(at, 1.7, inks.paper, inks.ink, 0.3)
        circle(at, 1.0, color)
    }
}

/** A number as it is said on a scale: 5, 2.5, 0.05. */
internal fun plain(v: Double): String = org.geocrew.core.project.Numbers.significant(v)

/** [color] seen through by the share [by] less. */
internal fun faded(color: Int, by: Double): Int = (Math.round((color ushr 24) * by).toInt() shl 24) or (color and 0xffffff)

/** What stands round every figure alike: its [title] above and [notes] below, broken into lines. */
internal class FigureFrame(private val wide: Double, title: String, notes: List<String>, private val width: TextWidth) {
    private val head = if (title.isBlank()) "" else fitted(title.trim(), HEAD, wide - 2 * MARGIN, width, bold = true)
    private val lines = notes.filter { it.isNotBlank() }.flatMap { wrapped(it, NOTE, wide - 2 * MARGIN, width) }

    /** Where the drawing may begin. */
    val top: Double = if (head.isEmpty()) 1.0 else MARGIN + HEAD + 2.0

    /** How high the figure is with the notes below [foot]. */
    fun height(foot: Double): Double = foot + (if (lines.isEmpty()) 0.0 else 1.5 + lines.size * LINE) + (if (head.isEmpty() && lines.isEmpty()) 1.0 else MARGIN - 1)

    fun title(paper: FigurePaper, inks: Inks) {
        if (head.isNotEmpty()) paper.text(head, Xy((wide - width(head, HEAD, true)) / 2, MARGIN + HEAD * 0.85), HEAD, inks.ink, bold = true)
    }

    fun notes(paper: FigurePaper, inks: Inks, foot: Double) = lines.forEachIndexed { i, text ->
        paper.text(text, Xy(MARGIN, foot + 1.5 + (i + 0.8) * LINE), NOTE, inks.ink)
    }

    companion object {
        const val MARGIN = 5.0
        private const val HEAD = 4.2
        private const val NOTE = 2.8
        private const val LINE = 4.2
    }
}

/** A legend's entries in rows, as many to a row as fit. */
internal class Legend private constructor(private val rows: List<List<Entry>>) {
    class Entry(val series: Int, val text: String, val x: Double)

    val height: Double get() = rows.size * ROW

    /** Draws it from [x], [top] on; [swatch] draws what stands before each name about a place. */
    fun draw(paper: FigurePaper, inks: Inks, x: Double, top: Double, swatch: (Xy, Int) -> Unit) = rows.forEachIndexed { r, row ->
        val foot = top + (r + 0.75) * ROW
        for (e in row) {
            swatch(Xy(x + e.x + 1.5, foot - TEXT * 0.35), e.series)
            paper.text(e.text, Xy(x + e.x + 4.0, foot), TEXT, inks.ink)
        }
    }

    companion object {
        private const val TEXT = 3.0
        private const val ROW = 4.8

        /** The legend of [entries]: the series, its name and how many it holds. */
        fun of(entries: List<Triple<Int, String, Int>>, most: Double, width: TextWidth): Legend {
            val rows = ArrayList<ArrayList<Entry>>()
            var x = 0.0
            for ((series, name, count) in entries) {
                val many = " ($count)"
                val text = fitted(name, TEXT, most - 4.0 - width(many, TEXT, false), width) + many
                val wide = 4.0 + width(text, TEXT, false)
                if (rows.isEmpty() || x + wide > most) {
                    rows += ArrayList<Entry>()
                    x = 0.0
                }
                rows.last() += Entry(series, text, x)
                x += wide + 4.0
            }
            return Legend(rows)
        }
    }
}
