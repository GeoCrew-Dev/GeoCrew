package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** What a map for paper is drawn on: places and sizes in millimetres from the top left corner, y downwards; colours as ARGB. */
interface Paper {
    /** Fills what is inside [rings], an outline and its holes. */
    fun area(rings: List<List<Xy>>, color: Int)

    /** A line with round ends and corners; broken into strokes and gaps in turn as long as [dashes], with square ends, when there are any. */
    fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double> = emptyList())

    /** [text] from [at], the left end of its foot, [size] high, turned [turn] degrees clockwise about there, in a rim of [halo]. */
    fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean = false, turn: Double = 0.0, halo: Int? = null)

    /** How wide [text] comes out. */
    fun width(text: String, size: Double, bold: Boolean = false): Double

    /** Runs [draw] with nothing drawn outside [box]. */
    fun within(box: Box, draw: () -> Unit)
}

/** What a layer is drawn like in the legend and on the map: a point's [outline] for a size of 1 (none for a circle) and [size], a line's [width] and [dashes], strokes and gaps in turn (none for an unbroken one), an area's [fill], as a share; sizes in mm. [stroke] is the colour round a point or an area; null for the usual one. */
class PrintLook(
    val kind: String,
    val color: Int,
    val size: Double,
    val width: Double,
    val fill: Double,
    val outline: List<Xy> = emptyList(),
    val stroke: Int? = null,
    val dashes: List<Double> = emptyList(),
    /** Draws what goes over an area's colour, a rock's pattern, inside the rings given; null for nothing. */
    val over: ((Paper, List<List<Xy>>) -> Unit)? = null,
    /** Draws what stands along a line given, a fault's teeth; null for nothing. */
    val beside: ((Paper, List<Xy>) -> Unit)? = null,
)

/**
 * A feature as a map for paper shows it: its [geometry] in the map's metres,
 * its [label] ([labelSize] mm high), and for a point drawn as an attitude the
 * whole degrees of its dip direction (null when level) and dip, with
 * [reach], how far right of the point that symbol goes, in mm.
 */
class PrintFeature(
    val geometry: JsonObject?,
    val look: PrintLook,
    val label: String? = null,
    val labelSize: Double = 2.0,
    val labelColor: Int = MapDrawing.INK,
    val attitude: Pair<Int?, Int>? = null,
    val reach: Double = 0.0,
    /** The colour round the label's letters; null for none. */
    val labelHalo: Int? = MapDrawing.WHITE,
    /** How far the label is moved from its place, in mm to the right and down; along a line for a line's. */
    val labelOffset: Xy = Xy(0.0, 0.0),
)

/** A cell of the title block: [what] it is, small at its left, and its [value]; [wide] quarters of a row long. */
class BlockCell(val what: String, val value: String, val wide: Int = 1)

/**
 * What stands round a map for paper: its [title], [notes] under the scale (its CRS, the date), the [legend], and what says that so many of that did not fit.
 * The legend is read last, once the map is drawn. [block] is what the title block says: the title and the CRS, whose zone must not be cut off, half a row each, then number and scale a quarter each and the rest as they come.
 */
class PrintWords(val title: String, val notes: List<String>, val legend: List<Pair<String, PrintLook>>, val block: List<BlockCell> = emptyList(), val more: (Int) -> String)

/**
 * A small map in a corner of the big one that shows where it lies: the ground of [whole], drawn as [lines] and [points] in metres, and the
 * [sheets] there are, this one, [here], filled. [right] and [low] say which corner.
 */
class Locator(val whole: Box, val lines: List<List<Xy>>, val points: List<Xy>, val sheets: List<Box>, val here: Box, val right: Boolean = true, val low: Boolean = false)

/**
 * Draws a map for paper (ADR 0006): the layers over a grid of metres in a
 * frame, a title, north, the scale and the legend round it. As vectors,
 * at sizes in millimetres, whatever [Paper] it goes on.
 */
class MapDrawing(private val paper: Paper, private val sheet: MapSheet, private val words: PrintWords, private val north: Double, private val locator: Locator? = null) {
    private val frame = sheet.frame

    // What is a little outside the frame still shows in it by its width.
    private val near = Box(frame.minX - NEAR, frame.minY - NEAR, frame.maxX + NEAR, frame.maxY + NEAR)

    // Where names are written already, for none to lie on another.
    private val written = ArrayList<Box>()

    /**
     * Draws it all. [layers] bottom first, each gone through twice, for its names lie over every layer; [look] is asked now and then whether to go on.
     * [under] draws, before the layer of that number (their count: over the last), what is no layer: a raster.
     */
    fun draw(layers: List<Sequence<PrintFeature>>, under: Map<Int, (Paper) -> Unit> = emptyMap(), look: () -> Unit = {}) {
        locator?.let { written.add(cornerOf(it)) }
        paper.within(frame) {
            // A raster at the bottom would hide the grid.
            under[0]?.invoke(paper)
            grid()
            layers.forEachIndexed { i, layer ->
                if (i > 0) under[i]?.invoke(paper)
                for (f in layer) {
                    look()
                    shape(f)
                }
            }
            if (layers.isNotEmpty()) under[layers.size]?.invoke(paper)
            for (layer in layers.reversed()) for (f in layer) {
                look()
                name(f)
            }
        }
        locator?.let(::place)
        border()
        header()
        foot()
        block()
    }

    // Where the small map goes: as long as a share of the frame, in the proportions of what it shows.
    private fun cornerOf(l: Locator): Box {
        val most = minOf(frame.maxX - frame.minX, frame.maxY - frame.minY) * LOCATOR
        val (wide, high) = maxOf(l.whole.maxX - l.whole.minX, 1e-6) to maxOf(l.whole.maxY - l.whole.minY, 1e-6)
        val times = most / maxOf(wide, high)
        val (w, h) = maxOf(wide * times, most / 3) to maxOf(high * times, most / 3)
        val x = if (l.right) frame.maxX - w else frame.minX
        val y = if (l.low) frame.maxY - h else frame.minY
        return Box(x, y, x + w, y + h)
    }

    private fun place(l: Locator) {
        val box = cornerOf(l)
        val ring = corners(box)
        paper.area(listOf(ring), WHITE)
        val times = minOf((box.maxX - box.minX) / maxOf(l.whole.maxX - l.whole.minX, 1e-6), (box.maxY - box.minY) / maxOf(l.whole.maxY - l.whole.minY, 1e-6)) * 0.94
        val (cx, cy) = (l.whole.minX + l.whole.maxX) / 2 to (l.whole.minY + l.whole.maxY) / 2
        val (mx, my) = (box.minX + box.maxX) / 2 to (box.minY + box.maxY) / 2
        fun at(p: Xy) = Xy(mx + (p.x - cx) * times, my - (p.y - cy) * times)
        fun around(b: Box) = listOf(Xy(b.minX, b.minY), Xy(b.maxX, b.minY), Xy(b.maxX, b.maxY), Xy(b.minX, b.maxY)).map(::at)
        paper.within(box) {
            for (line in l.lines) paper.line(line.map(::at), 0.08, FAINT)
            for (p in l.points) at(p).let { m -> paper.area(listOf(listOf(Xy(m.x - 0.2, m.y - 0.2), Xy(m.x + 0.2, m.y - 0.2), Xy(m.x + 0.2, m.y + 0.2), Xy(m.x - 0.2, m.y + 0.2))), FAINT) }
            for (s in l.sheets) paper.line(closed(around(s)), 0.12, HERE)
            // Seen through, or no smaller than can be seen.
            val here = around(l.here)
            val small = Shapes.box(here)!!.let { b -> maxOf(b.maxX - b.minX, b.maxY - b.minY) < 1.5 }
            val shown = if (small) at(Xy((l.here.minX + l.here.maxX) / 2, (l.here.minY + l.here.maxY) / 2)).let { m -> corners(Box(m.x - 0.75, m.y - 0.75, m.x + 0.75, m.y + 0.75)) } else here
            paper.area(listOf(shown), faded(HERE, 0.3))
            paper.line(closed(shown), 0.3, HERE)
        }
        paper.line(closed(ring), 0.25, INK)
    }

    private fun corners(b: Box) = listOf(Xy(b.minX, b.minY), Xy(b.maxX, b.minY), Xy(b.maxX, b.maxY), Xy(b.minX, b.maxY))

    // The title block: a frame of cells, what each is small at its left; those left empty are to be written in by hand.
    private fun block() {
        if (!sheet.block) return
        if (words.block.isEmpty()) return
        val top = sheet.height - MapSheet.BLOCK - 5
        val high = MapSheet.BLOCK / 3 - 0.5
        val quarter = (frame.maxX - frame.minX) / 4
        var (row, column) = 0 to 0
        for (cell in words.block) {
            if (column + cell.wide > 4) {
                row++
                column = 0
            }
            if (row > 2) break
            val x = frame.minX + column * quarter
            val y = top + row * high
            val wide = cell.wide * quarter
            val foot = y + high / 2 + SMALL * CAP / 2
            paper.line(closed(corners(Box(x, y, x + wide, y + high))), 0.18, INK)
            paper.text(cell.what, Xy(x + 1.2, foot), SMALL, FAINT)
            val from = x + 2.4 + paper.width(cell.what, SMALL)
            paper.text(fitted(cell.value, SMALL, x + wide - 1 - from), Xy(from, foot), SMALL, INK)
            column += cell.wide
        }
        paper.line(closed(corners(Box(frame.minX, top, frame.maxX, top + (row.coerceAtMost(2) + 1) * high))), 0.35, INK)
    }

    private fun grid() {
        for (e in sheet.eastings) sheet.place(Xy(e, 0.0)).x.let { x -> paper.line(listOf(Xy(x, frame.minY), Xy(x, frame.maxY)), HAIR, GRID) }
        for (n in sheet.northings) sheet.place(Xy(0.0, n)).y.let { y -> paper.line(listOf(Xy(frame.minX, y), Xy(frame.maxX, y)), HAIR, GRID) }
    }

    private fun shape(f: PrintFeature) {
        val look = f.look
        for (rings in Shapes.areas(f.geometry)) {
            val placed = rings.map(::place)
            val inside = placed.map { cut(it, near) }.filter { it.size >= 3 }
            if (inside.isNotEmpty() && look.fill > 0) paper.area(inside, faded(look.color, look.fill))
            if (inside.isNotEmpty()) look.over?.invoke(paper, inside)
            for (ring in placed) for (run in runs(closed(ring))) paper.line(run, look.width, look.stroke ?: look.color, look.dashes)
        }
        for (line in Shapes.lines(f.geometry)) for (run in runs(place(line))) {
            paper.line(run, look.width, look.color, look.dashes)
            look.beside?.invoke(paper, run)
        }
        for (p in Shapes.points(f.geometry)) {
            val at = sheet.place(p)
            if (!near.contains(at)) continue
            f.attitude?.let { attitude(at, it, look) } ?: point(at, look)
        }
    }

    private fun point(at: Xy, look: PrintLook) {
        fun around(radius: Double) = List(CORNERS) { i -> (2 * Math.PI * i / CORNERS).let { a -> Xy(at.x + radius * cos(a), at.y + radius * sin(a)) } }
        val ring = if (look.outline.isEmpty()) around(look.size) else look.outline.map { Xy(at.x + it.x * look.size, at.y + it.y * look.size) }
        paper.line(closed(ring), 2 * RIM, look.stroke ?: WHITE)
        paper.area(listOf(ring), look.color)
    }

    // The plane's strike and dip, as the phone's map draws them; true north is [north] degrees off the sheet's.
    private fun attitude(at: Xy, attitude: Pair<Int?, Int>, look: PrintLook) {
        val (direction, dip) = attitude
        fun toward(bearing: Double, length: Double) = Math.toRadians(bearing + north).let { Xy(at.x + length * sin(it), at.y - length * cos(it)) }
        val lines = if (direction == null) {
            listOf(listOf(toward(0.0, LEVEL), toward(180.0, LEVEL)), listOf(toward(90.0, LEVEL), toward(270.0, LEVEL)))
        } else {
            listOf(listOf(toward(direction - 90.0, STRIKE), toward(direction + 90.0, STRIKE)), listOf(at, toward(direction.toDouble(), TICK)))
        }
        for (l in lines) paper.line(l, STROKE + 2 * RIM, WHITE)
        for (l in lines) paper.line(l, STROKE, look.color)
        if (direction == null) return
        val text = dip.toString()
        val wide = paper.width(text, ANGLE)
        val middle = toward(direction.toDouble(), TICK + 0.4 + hypot(wide, ANGLE * CAP) / 2)
        paper.text(text, Xy(middle.x - wide / 2, middle.y + ANGLE * CAP / 2), ANGLE, INK, halo = WHITE)
    }

    private fun name(f: PrintFeature) {
        val text = f.label ?: return
        val high = f.labelSize
        val move = f.labelOffset
        val wide by lazy { paper.width(text, high) }
        for (p in Shapes.points(f.geometry)) {
            val at = sheet.place(p)
            if (!frame.contains(at)) continue
            val off = (if (f.attitude != null) f.reach else f.look.size * (f.look.outline.maxOfOrNull { it.x } ?: 1.0)) + 0.6
            // Right of it, else left of it.
            write(text, Xy(at.x + off + move.x, at.y + high * CAP / 2 + move.y), wide, f) || write(text, Xy(at.x - off - wide - move.x, at.y + high * CAP / 2 + move.y), wide, f)
        }
        // In the middle of the longest stretch of a line that shows, along it and never upside down.
        Shapes.lines(f.geometry).flatMap { runs(place(it)) }.maxByOrNull(::length)?.let { run ->
            val (at, bearing) = middle(run) ?: return@let
            val turn = if (bearing > 90 || bearing <= -90) bearing + 180 else bearing
            val r = Math.toRadians(turn)
            val foot = high * CAP / 2 + move.y
            val from = move.x - wide / 2
            write(text, Xy(at.x + from * cos(r) - foot * sin(r), at.y + from * sin(r) + foot * cos(r)), wide, f, if (turn > 180) turn - 360 else turn)
        }
        // In the biggest part of an area that shows.
        Shapes.areas(f.geometry).map { rings -> rings.map { cut(place(it), frame) } }.filter { it.first().size >= 3 }.maxByOrNull { abs(signed(it.first())) }?.let { rings ->
            val at = inside(rings) ?: return@let
            write(text, Xy(at.x - wide / 2 + move.x, at.y + high * CAP / 2 + move.y), wide, f)
        }
    }

    // Writes a name with its left foot [at], unless it would lie on another or run out of the frame; whether it did.
    private fun write(text: String, at: Xy, wide: Double, f: PrintFeature, turn: Double = 0.0): Boolean {
        val r = Math.toRadians(turn)
        val corners = listOf(0.0 to 0.0, wide to 0.0, 0.0 to -f.labelSize * CAP, wide to -f.labelSize * CAP).map { (x, y) -> Xy(at.x + x * cos(r) - y * sin(r), at.y + x * sin(r) + y * cos(r)) }
        val box = checkNotNull(Shapes.box(corners))
        if (!frame.contains(Xy(box.minX, box.minY)) || !frame.contains(Xy(box.maxX, box.maxY)) || written.any(box::meets)) return false
        written.add(box)
        paper.text(text, at, f.labelSize, f.labelColor, turn = turn, halo = f.labelHalo)
        return true
    }

    private fun border() {
        paper.line(listOf(Xy(frame.minX, frame.minY), Xy(frame.maxX, frame.minY), Xy(frame.maxX, frame.maxY), Xy(frame.minX, frame.maxY), Xy(frame.minX, frame.minY)), 0.35, INK)
        for (e in sheet.eastings) {
            val x = sheet.place(Xy(e, 0.0)).x
            val text = "%d".format(java.util.Locale.ROOT, Math.round(e))
            val wide = paper.width(text, FIGURE)
            paper.text(text, Xy(x - wide / 2, frame.minY - 1), FIGURE, INK)
            paper.text(text, Xy(x - wide / 2, frame.maxY + 1 + FIGURE * CAP), FIGURE, INK)
        }
        for (n in sheet.northings) {
            val y = sheet.place(Xy(0.0, n)).y + FIGURE * CAP / 2
            val text = "%d".format(java.util.Locale.ROOT, Math.round(n))
            paper.text(text, Xy(frame.minX - 1 - paper.width(text, FIGURE), y), FIGURE, INK)
            paper.text(text, Xy(frame.maxX + 1, y), FIGURE, INK)
        }
    }

    private fun header() {
        // North: true north, which the grid's lines are a little off.
        val at = Xy(frame.maxX - 5, 12.0)
        val r = Math.toRadians(north)
        fun turned(x: Double, y: Double) = Xy(at.x + x * cos(r) - y * sin(r), at.y + x * sin(r) + y * cos(r))
        paper.area(listOf(listOf(turned(0.0, -5.0), turned(2.0, 4.0), turned(0.0, 2.5), turned(-2.0, 4.0))), INK)
        val n = turned(0.0, -6.0)
        paper.text("N", Xy(n.x - paper.width("N", 3.0, true) / 2, n.y), 3.0, INK, bold = true)
        val title = fitted(words.title, TITLE, frame.maxX - frame.minX - 30, bold = true)
        paper.text(title, Xy(sheet.width / 2 - paper.width(title, TITLE, true) / 2, 14.0), TITLE, INK, bold = true)
    }

    private fun foot() {
        val left = frame.minX
        val top = frame.maxY + 7
        paper.text("1:" + "%,d".format(java.util.Locale.ROOT, sheet.scale).replace(',', ' '), Xy(left, top + 3), 3.6, INK, bold = true)
        // The bar in two halves, one filled.
        val bar = sheet.bar * 1000 / sheet.scale
        val y = top + 5.5
        fun box(from: Double, to: Double) = listOf(Xy(left + from, y), Xy(left + to, y), Xy(left + to, y + 1.2), Xy(left + from, y + 1.2))
        paper.area(listOf(box(0.0, bar / 2)), INK)
        paper.line(closed(box(0.0, bar)), 0.15, INK)
        paper.text("0", Xy(left, y + 4), FIGURE, INK)
        paper.text(metres(sheet.bar), Xy(left + bar - 2, y + 4), FIGURE, INK)
        words.notes.forEachIndexed { i, note -> paper.text(fitted(note, SMALL, NOTES - 4), Xy(left, y + 9 + i * 4), SMALL, INK) }

        val columns = ((frame.maxX - left - NOTES) / COLUMN).toInt()
        val room = columns * ROWS
        val shown = if (words.legend.size <= room) words.legend else words.legend.take(room - 1)
        fun place(i: Int) = Xy(left + NOTES + i / ROWS * COLUMN, top + 2 + i % ROWS * ROW)
        shown.forEachIndexed { i, (name, look) ->
            val at = place(i)
            swatch(Xy(at.x + 3, at.y), look)
            paper.text(fitted(name, SMALL, COLUMN - 9), Xy(at.x + 7.5, at.y + SMALL * CAP / 2), SMALL, INK)
        }
        val left0 = words.legend.size - shown.size
        if (left0 > 0) place(room - 1).let { paper.text(fitted(words.more(left0), SMALL, COLUMN - 2), Xy(it.x, it.y + SMALL * CAP / 2), SMALL, INK) }
    }

    private fun swatch(at: Xy, look: PrintLook) {
        when (look.kind) {
            Shapes.POINT -> point(at, if (look.size <= SWATCH) look else PrintLook(look.kind, look.color, SWATCH, look.width, look.fill, look.outline, look.stroke))
            Shapes.LINE -> {
                val line = listOf(Xy(at.x - 3, at.y), Xy(at.x + 3, at.y))
                paper.line(line, minOf(look.width, SWATCH), look.color, short(look, minOf(look.width, SWATCH)))
                look.beside?.invoke(paper, line)
            }
            else -> {
                val ring = listOf(Xy(at.x - 3, at.y - SWATCH), Xy(at.x + 3, at.y - SWATCH), Xy(at.x + 3, at.y + SWATCH), Xy(at.x - 3, at.y + SWATCH))
                if (look.fill > 0) paper.area(listOf(ring), faded(look.color, look.fill))
                look.over?.invoke(paper, listOf(ring))
                paper.line(closed(ring), minOf(look.width, 0.6), look.stroke ?: look.color, short(look, minOf(look.width, 0.6)))
            }
        }
    }

    // [look]'s dashes for a line [width] wide in the legend's six millimetres: with the longest strokes such that two of each at least show.
    private fun short(look: PrintLook, width: Double): List<Double> {
        val whole = look.dashes.sum()
        if (whole <= 0 || look.width <= 0) return emptyList()
        val times = minOf(width / look.width, 6.0 / (2 * whole))
        return look.dashes.map { it * times }
    }

    // [text], cut to fit in [most] millimetres.
    private fun fitted(text: String, size: Double, most: Double, bold: Boolean = false): String {
        if (paper.width(text, size, bold) <= most) return text
        val points = text.codePoints().toArray()
        // As many characters as fit, looked for by halves.
        var fits = 0
        var not = points.size
        while (not - fits > 1) {
            val at = (fits + not) / 2
            if (paper.width(String(points, 0, at) + "…", size, bold) <= most) fits = at else not = at
        }
        return String(points, 0, fits).trimEnd() + "…"
    }

    // The positions on the sheet, those that would come out in the very same place left out.
    private fun place(line: List<Xy>): List<Xy> {
        val out = ArrayList<Xy>()
        line.forEachIndexed { i, p ->
            val at = sheet.place(p)
            val last = out.lastOrNull()
            if (last == null || i == line.lastIndex || hypot(at.x - last.x, at.y - last.y) >= FINE) out.add(at)
        }
        return out
    }

    // The stretches of [line] that may show: a line off the sheet, or most of a long one, is not in the file.
    private fun runs(line: List<Xy>): List<List<Xy>> {
        val out = ArrayList<List<Xy>>()
        var run = ArrayList<Xy>()
        for ((a, b) in line.zipWithNext()) {
            val seen = near.meets(Box(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y)))
            val piece = if (seen) clipped(a, b) else null
            if (piece == null) {
                if (run.size > 1) out.add(run)
                run = ArrayList()
                continue
            }
            if (run.isEmpty() || run.last() != piece.first) {
                if (run.size > 1) out.add(run)
                run = arrayListOf(piece.first)
            }
            run.add(piece.second)
        }
        if (run.size > 1) out.add(run)
        return out
    }

    // The part of a to b within [near] (Liang and Barsky's way); null for none.
    private fun clipped(a: Xy, b: Xy): Pair<Xy, Xy>? {
        val dx = b.x - a.x
        val dy = b.y - a.y
        var from = 0.0
        var to = 1.0
        for ((p, q) in listOf(-dx to a.x - near.minX, dx to near.maxX - a.x, -dy to a.y - near.minY, dy to near.maxY - a.y)) {
            if (p == 0.0) {
                if (q < 0) return null
            } else if (p < 0) {
                from = maxOf(from, q / p)
            } else {
                to = minOf(to, q / p)
            }
        }
        if (from > to) return null
        return (if (from == 0.0) a else Xy(a.x + from * dx, a.y + from * dy)) to (if (to == 1.0) b else Xy(a.x + to * dx, a.y + to * dy))
    }

    companion object {
        const val INK = 0xff202020.toInt()
        const val WHITE = 0xffffffff.toInt()
        private const val GRID = 0xffb0b0b0.toInt()
        private const val FAINT = 0xff707070.toInt()
        private const val HERE = 0xffd32f2f.toInt()

        // How much of the frame's shorter side the small map takes.
        private const val LOCATOR = 0.2

        /** Millimetres to one dp, as a phone's map draws it: a 160th of an inch. */
        const val MM_PER_DP = 25.4 / 160

        private const val HAIR = 0.1
        private const val NEAR = 5.0
        private const val FINE = 0.04
        private const val RIM = 0.2
        private const val STRIKE = 11 * MM_PER_DP
        private const val TICK = 6 * MM_PER_DP
        private const val LEVEL = 8 * MM_PER_DP
        private const val STROKE = 2 * MM_PER_DP
        private const val ANGLE = 1.8
        private const val CORNERS = 36

        // How high figures and capitals are, for a type size of 1.
        private const val CAP = 0.72
        private const val TITLE = 6.0
        private const val FIGURE = 2.2
        private const val SMALL = 2.6
        private const val SWATCH = 1.4

        // The foot: how wide the notes are, and the legend's columns and rows.
        private const val NOTES = 66.0
        private const val COLUMN = 38.0
        private const val ROW = 5.0
        private const val ROWS = 7

        /** [color] with [share] of its own opacity. */
        fun faded(color: Int, share: Double): Int = (Math.round((color ushr 24) * share.coerceIn(0.0, 1.0)).toInt() shl 24) or (color and 0xffffff)

        private fun metres(m: Double) = if (m >= 1000) "%d km".format(java.util.Locale.ROOT, Math.round(m / 1000)) else "%d m".format(java.util.Locale.ROOT, Math.round(m))

        private fun closed(ring: List<Xy>) = if (ring.size > 1 && ring.first() != ring.last()) ring + ring.first() else ring

        private fun length(line: List<Xy>) = line.zipWithNext().sumOf { (a, b) -> hypot(b.x - a.x, b.y - a.y) }

        private fun signed(ring: List<Xy>) = closed(ring).zipWithNext().sumOf { (a, b) -> a.x * b.y - b.x * a.y } / 2

        // Halfway along [line], and which way it runs there, in degrees clockwise from the sheet's right.
        private fun middle(line: List<Xy>): Pair<Xy, Double>? {
            var left = length(line) / 2
            for ((a, b) in line.zipWithNext()) {
                val d = hypot(b.x - a.x, b.y - a.y)
                if (d > 0 && d >= left) return Xy(a.x + (b.x - a.x) * left / d, a.y + (b.y - a.y) * left / d) to Math.toDegrees(atan2(b.y - a.y, b.x - a.x))
                left -= d
            }
            return null
        }

        // A place inside [rings]: the middle of the widest stretch inside them halfway up the outline.
        private fun inside(rings: List<List<Xy>>): Xy? {
            val y = (rings.first().minOf { it.y } + rings.first().maxOf { it.y }) / 2
            val crossings = rings.flatMap { ring ->
                closed(ring).zipWithNext().mapNotNull { (a, b) -> if ((a.y > y) != (b.y > y)) a.x + (y - a.y) * (b.x - a.x) / (b.y - a.y) else null }
            }.sorted()
            val widest = crossings.chunked(2).filter { it.size == 2 }.maxByOrNull { it[1] - it[0] } ?: return null
            return Xy((widest[0] + widest[1]) / 2, y)
        }

        /** What of the area in [ring] lies in [box], a side at a time (Sutherland and Hodgman's way). */
        internal fun cut(ring: List<Xy>, box: Box): List<Xy> {
            fun side(points: List<Xy>, within: (Xy) -> Boolean, cross: (Xy, Xy) -> Xy): List<Xy> = closed(points).zipWithNext().flatMap { (a, b) ->
                when {
                    within(a) && within(b) -> listOf(b)
                    within(a) -> listOf(cross(a, b))
                    within(b) -> listOf(cross(a, b), b)
                    else -> emptyList()
                }
            }
            fun atX(x: Double) = { a: Xy, b: Xy -> Xy(x, a.y + (x - a.x) * (b.y - a.y) / (b.x - a.x)) }
            fun atY(y: Double) = { a: Xy, b: Xy -> Xy(a.x + (y - a.y) * (b.x - a.x) / (b.y - a.y), y) }
            var out = side(ring, { it.x >= box.minX }, atX(box.minX))
            out = side(out, { it.x <= box.maxX }, atX(box.maxX))
            out = side(out, { it.y >= box.minY }, atY(box.minY))
            return side(out, { it.y <= box.maxY }, atY(box.maxY))
        }
    }
}
