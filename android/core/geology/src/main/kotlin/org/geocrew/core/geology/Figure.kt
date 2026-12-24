package org.geocrew.core.geology

import java.util.Locale
import kotlin.math.hypot
import org.geocrew.core.project.Paper
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** What a figure is drawn on: [Paper], with circles that stay circles and drawing kept inside a shape. */
interface FigurePaper : Paper {
    /** A circle about [centre], filled with [fill] and with a [rim] [width] wide, either left out when null. */
    fun circle(centre: Xy, radius: Double, fill: Int?, rim: Int? = null, width: Double = 0.0)

    /** Runs [draw] with nothing drawn outside [rings], an outline and its holes. */
    fun inside(rings: List<List<Xy>>, draw: () -> Unit)
}

/** How wide a text comes out: the text, its size in mm, whether it is bold; in mm. */
typealias TextWidth = (text: String, size: Double, bold: Boolean) -> Double

/**
 * The colours of a figure, as ARGB: the [paper], the text in [ink] and the
 * lesser text in [faint], [grid] lines and [axis] lines, the [series] in
 * their order, a [ramp] from little to much, and [alert] for what stands out.
 * Of the series the colour-blind can tell neighbours apart, and figures give
 * each a shape of its own as well.
 */
class Inks(val paper: Int, val ink: Int, val faint: Int, val grid: Int, val axis: Int, val series: List<Int>, val ramp: List<Int>, val alert: Int, val other: Int) {
    companion object {
        private fun rgb(vararg colors: Long): List<Int> = colors.map { (0xff000000L or it).toInt() }

        /** For white paper: what a figure is saved in. */
        val LIGHT = Inks(
            rgb(0xffffff)[0], rgb(0x191919)[0], rgb(0x5a5a5a)[0], rgb(0xdedede)[0], rgb(0x8a8a8a)[0],
            rgb(0x257de0, 0xf47230, 0x00b894, 0xf2a600, 0xee7fac, 0x008a17, 0x6a4ce2, 0xec4647),
            rgb(0x84b9f3, 0x519ced, 0x257de0, 0x1b64be, 0x0f4a96, 0x0a2f63), rgb(0xdc3c3d)[0], rgb(0x9a9a9a)[0],
        )

        /** For the phone's dark screen. */
        val DARK = Inks(
            rgb(0x191919)[0], rgb(0xefefef)[0], rgb(0xb0b0b0)[0], rgb(0x383838)[0], rgb(0x767676)[0],
            rgb(0x338ced, 0xe76624, 0x00a888, 0xd28e05, 0xe24d8b, 0x0aac23, 0x9887ef, 0xeb6263),
            rgb(0x1757ac, 0x2370cd, 0x338ced, 0x6aabf1, 0x9dc8f7, 0xcce3fd), rgb(0xf06a6b)[0], rgb(0x8a8a8a)[0],
        )
    }

    /** The colour of series [at]; [other] for the rest, below 0 or past the last. */
    fun of(at: Int): Int = series.getOrNull(at) ?: other

    /** The colour of step [at] of [of], spread over the [ramp]. */
    fun step(at: Int, of: Int): Int = if (of <= 1) ramp[ramp.size / 2] else ramp[at * (ramp.size - 1) / (of - 1)]
}

/** A mark of a figure that stands for features ([ids]): where it is, and how far it reaches, in mm. */
class Mark(val at: Xy, val reach: Double, val ids: List<Long>)

/** A patch of a figure, a petal or a bar, that stands for features ([ids]): its [ring], and which of the figure's it is ([index]). */
class Patch(val ring: List<Xy>, val ids: List<Long>, val index: Int)

/**
 * A drawing [width] by [height] mm, worked out once and drawn by [draw] on
 * whatever paper, on the screen, as a picture, as SVG or as a page of a PDF,
 * the same on each. Its [marks] and [patches] stand for features, for a tap to find.
 */
class Figure(val width: Double, val height: Double, val marks: List<Mark> = emptyList(), val patches: List<Patch> = emptyList(), private val content: FigurePaper.(Inks) -> Unit) {
    /** Draws it on [paper], on a ground of its own colour. */
    fun draw(paper: FigurePaper, inks: Inks = Inks.LIGHT) {
        paper.area(listOf(listOf(Xy(0.0, 0.0), Xy(width, 0.0), Xy(width, height), Xy(0.0, height))), inks.paper)
        paper.content(inks)
    }

    /**
     * What a tap at [at] is on: the features of the mark nearest it, and of
     * those in the same place, no farther than [within] mm from its edge;
     * empty for none.
     */
    fun hit(at: Xy, within: Double): List<Long> {
        fun off(m: Mark) = hypot(m.at.x - at.x, m.at.y - at.y)
        val nearest = marks.filter { off(it) <= it.reach + within }.minByOrNull(::off) ?: return emptyList()
        return marks.filter { hypot(it.at.x - nearest.at.x, it.at.y - nearest.at.y) < SAME }.flatMap { it.ids }.distinct()
    }

    /** The patch at [at]; the last drawn of several, null for none. */
    fun patchAt(at: Xy): Patch? = patches.lastOrNull { Shapes.inAreas(at, listOf(listOf(it.ring))) }

    private companion object {
        // Marks nearer than this lie on one another.
        const val SAME = 0.05
    }
}

/** The shapes series are told apart by besides their colours, in the series' order. */
enum class MarkShape { CIRCLE, SQUARE, TRIANGLE, DIAMOND, DOWN, CROSS, PLUS, RING;

    companion object {
        /** The shape of series [at]; a circle for the rest. */
        fun of(at: Int): MarkShape = entries.getOrElse(at) { CIRCLE }
    }
}

/** Draws [shape] about [at], [radius] big, in [color], in a thin rim of [rim] that sets it off from what it lies on. */
fun FigurePaper.mark(shape: MarkShape, at: Xy, radius: Double, color: Int, rim: Int? = null) {
    fun ring(vararg corners: Pair<Double, Double>) {
        val placed = corners.map { (x, y) -> Xy(at.x + x * radius, at.y + y * radius) }
        if (rim != null) line(placed + placed.first(), 2 * RIM, rim)
        area(listOf(placed), color)
    }
    fun strokes(vararg ends: Pair<Pair<Double, Double>, Pair<Double, Double>>) {
        val lines = ends.map { (a, b) -> listOf(Xy(at.x + a.first * radius, at.y + a.second * radius), Xy(at.x + b.first * radius, at.y + b.second * radius)) }
        if (rim != null) for (l in lines) line(l, radius * 0.5 + 2 * RIM, rim)
        for (l in lines) line(l, radius * 0.5, color)
    }
    when (shape) {
        MarkShape.CIRCLE -> circle(at, radius, color, rim, RIM)
        MarkShape.SQUARE -> ring(-0.88 to -0.88, 0.88 to -0.88, 0.88 to 0.88, -0.88 to 0.88)
        MarkShape.TRIANGLE -> ring(0.0 to -1.15, 1.05 to 0.7, -1.05 to 0.7)
        MarkShape.DIAMOND -> ring(0.0 to -1.25, 1.0 to 0.0, 0.0 to 1.25, -1.0 to 0.0)
        MarkShape.DOWN -> ring(0.0 to 1.15, 1.05 to -0.7, -1.05 to -0.7)
        MarkShape.CROSS -> strokes((-0.8 to -0.8) to (0.8 to 0.8), (-0.8 to 0.8) to (0.8 to -0.8))
        MarkShape.PLUS -> strokes((-1.0 to 0.0) to (1.0 to 0.0), (0.0 to -1.0) to (0.0 to 1.0))
        MarkShape.RING -> {
            if (rim != null) circle(at, radius, null, rim, radius * 0.5 + 2 * RIM)
            circle(at, radius * 0.8, null, color, radius * 0.5)
        }
    }
}

// How wide the rim round a mark is.
private const val RIM = 0.12

/** [points] as dashes [on] mm long, [off] mm apart: drawn as lines of their own they come out alike on any paper. */
fun dashes(points: List<Xy>, on: Double, off: Double): List<List<Xy>> {
    require(on > 0 && off > 0) { "dashes and gaps have a length" }
    val out = ArrayList<List<Xy>>()
    var dash = ArrayList<Xy>()
    var drawing = true
    var left = on
    points.firstOrNull()?.let(dash::add)
    for ((a, b) in points.zipWithNext()) {
        val length = hypot(b.x - a.x, b.y - a.y)
        var gone = 0.0
        while (length - gone > left) {
            gone += left
            val at = Xy(a.x + (b.x - a.x) * gone / length, a.y + (b.y - a.y) * gone / length)
            if (drawing) {
                dash.add(at)
                out += dash
                dash = ArrayList()
            } else {
                dash.add(at)
            }
            drawing = !drawing
            left = if (drawing) on else off
        }
        left -= length - gone
        if (drawing) dash.add(b)
    }
    if (drawing && dash.size > 1) out += dash
    return out
}

/** [text] cut to [most] mm with … where it is longer. */
fun fitted(text: String, size: Double, most: Double, width: TextWidth, bold: Boolean = false): String {
    if (width(text, size, bold) <= most) return text
    var n = text.length
    while (n > 0) {
        n--
        // Never half of a character of two.
        if (n > 0 && text[n - 1].isHighSurrogate()) continue
        val cut = text.take(n).trimEnd() + "…"
        if (width(cut, size, bold) <= most) return cut
    }
    return "…"
}

/** [text] in lines no wider than [most] mm: broken at spaces, and between Chinese characters. */
fun wrapped(text: String, size: Double, most: Double, width: TextWidth): List<String> {
    val lines = ArrayList<String>()
    for (paragraph in text.split('\n')) {
        // Words and single Chinese characters, each with the space before it.
        val parts = PARTS.findAll(paragraph).map { it.value }.toList()
        var line = ""
        for (part in parts) {
            if (line.isEmpty()) {
                line = part.trimStart()
            } else if (width(line + part, size, false) <= most) {
                line += part
            } else {
                lines += line
                line = part.trimStart()
            }
            // One word wider than the line is cut into it.
            while (width(line, size, false) > most && line.length > 1) {
                var n = line.length - 1
                while (n > 1 && width(line.take(n), size, false) > most) n--
                if (line[n - 1].isHighSurrogate() && n > 1) n--
                lines += line.take(n)
                line = line.drop(n)
            }
        }
        lines += line
    }
    return lines
}

// A Chinese character (with a mark that may not begin a line after it), or a run of anything else up to the next space or Chinese character.
private val PARTS = Regex("""\s*(?:[\u2E80-\u9FFF\uF900-\uFAFF][，。；：、）》」！？]*|[^\s\u2E80-\u9FFF\uF900-\uFAFF]+)""")

/**
 * [FigurePaper] as SVG, sizes in millimetres: text stays text and lines stay
 * lines, to go on with in a drawing program.
 */
class SvgPaper(private val width: Double, private val height: Double, private val measure: TextWidth) : FigurePaper {
    private val out = StringBuilder()
    private var clips = 0

    /** The whole file. */
    fun text(): String = buildString(out.length + 300) {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<svg xmlns="http://www.w3.org/2000/svg" width="${n(width)}mm" height="${n(height)}mm" viewBox="0 0 ${n(width)} ${n(height)}">""").append('\n')
        append(out)
        append("</svg>\n")
    }

    private fun n(v: Double): String = Math.round(v * 1000).let { t ->
        val whole = Math.abs(t) / 1000
        val part = Math.abs(t) % 1000
        (if (t < 0) "-" else "") + whole + if (part == 0L) "" else "." + part.toString().padStart(3, '0').trimEnd('0')
    }

    private fun paint(name: String, color: Int): String {
        val alpha = color ushr 24
        val see = if (alpha == 255) "" else """ $name-opacity="${n(alpha / 255.0)}""""
        return """ $name="#${String.format(Locale.ROOT, "%06x", color and 0xffffff)}"$see"""
    }

    private fun path(points: List<Xy>): String = points.withIndex().joinToString("") { (i, p) -> (if (i == 0) "M" else "L") + n(p.x) + " " + n(p.y) }

    override fun area(rings: List<List<Xy>>, color: Int) {
        out.append("""<path d="${rings.joinToString("") { path(it) + "Z" }}" fill-rule="evenodd"${paint("fill", color)}/>""").append('\n')
    }

    override fun line(points: List<Xy>, width: Double, color: Int, dashes: List<Double>) {
        if (points.isEmpty()) return
        val ends = if (dashes.isEmpty()) """ stroke-linecap="round"""" else """ stroke-dasharray="${dashes.joinToString(" ", transform = ::n)}""""
        out.append("""<path d="${path(points)}" fill="none"${paint("stroke", color)} stroke-width="${n(width)}"$ends stroke-linejoin="round"/>""").append('\n')
    }

    override fun circle(centre: Xy, radius: Double, fill: Int?, rim: Int?, width: Double) {
        val inner = if (fill == null) """ fill="none"""" else paint("fill", fill)
        val edge = if (rim == null) "" else paint("stroke", rim) + """ stroke-width="${n(width)}""""
        out.append("""<circle cx="${n(centre.x)}" cy="${n(centre.y)}" r="${n(radius)}"$inner$edge/>""").append('\n')
    }

    override fun text(text: String, at: Xy, size: Double, color: Int, bold: Boolean, turn: Double, halo: Int?) {
        val weight = if (bold) """ font-weight="bold"""" else ""
        val turned = if (turn == 0.0) "" else """ transform="rotate(${n(turn)} ${n(at.x)} ${n(at.y)})""""
        val rim = if (halo == null) "" else paint("stroke", halo) + """ stroke-width="${n(size / 4)}" stroke-linejoin="round" paint-order="stroke""""
        out.append("""<text x="${n(at.x)}" y="${n(at.y)}" font-family="sans-serif" font-size="${n(size)}"$weight${paint("fill", color)}$rim$turned xml:space="preserve">${escaped(text)}</text>""").append('\n')
    }

    override fun width(text: String, size: Double, bold: Boolean): Double = measure(text, size, bold)

    override fun within(box: Box, draw: () -> Unit) =
        inside(listOf(listOf(Xy(box.minX, box.minY), Xy(box.maxX, box.minY), Xy(box.maxX, box.maxY), Xy(box.minX, box.maxY))), draw)

    override fun inside(rings: List<List<Xy>>, draw: () -> Unit) {
        val id = "c${clips++}"
        out.append("""<clipPath id="$id"><path clip-rule="evenodd" d="${rings.joinToString("") { path(it) + "Z" }}"/></clipPath><g clip-path="url(#$id)">""").append('\n')
        draw()
        out.append("</g>\n")
    }

    companion object {
        /** [text] for XML: its marks written out, and the characters XML 1.0 has no place for left out. */
        fun escaped(text: String): String = buildString(text.length) {
            var i = 0
            while (i < text.length) {
                val code = text.codePointAt(i)
                i += Character.charCount(code)
                when {
                    code == '<'.code -> append("&lt;")
                    code == '>'.code -> append("&gt;")
                    code == '&'.code -> append("&amp;")
                    code == '"'.code -> append("&quot;")
                    code == 9 || code == 10 || code == 13 || code in 0x20..0xD7FF || code in 0xE000..0xFFFD || code in 0x10000..0x10FFFF -> appendCodePoint(code)
                }
            }
        }

        /** [figure] as an SVG file, its texts as wide as [measure] says. */
        fun of(figure: Figure, measure: TextWidth, inks: Inks = Inks.LIGHT): String =
            SvgPaper(figure.width, figure.height, measure).also { figure.draw(it, inks) }.text()
    }
}
