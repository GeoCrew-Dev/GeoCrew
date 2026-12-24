package org.geocrew.core.geology

import java.util.Locale
import kotlin.math.abs
import org.geocrew.core.project.Shapes.Xy

/**
 * A bed of a column: feature [id], its number [name], from [top] to [bottom]
 * metres below the column's top, what it is of ([rock]), the unit it belongs
 * to and what is said of it.
 */
class ColumnBed(val id: Long, val name: String, val top: Double, val bottom: Double, val rock: String? = null, val unit: String? = null, val text: String? = null) {
    val thickness: Double get() = bottom - top
}

/** The words of a column's head and what stands in it. */
class ColumnWords(val depth: String, val height: String, val unit: String, val bed: String, val thickness: String, val column: String, val text: String, val scale: String, val page: String, val goesOn: String)

/**
 * A column of beds one on the other, each filled with the pattern of its rock
 * ([RockPatterns]), true to scale, with its number, thickness and
 * description beside it: of a borehole, a pit or a measured section. A long
 * one goes over several pages; a bed's words never lie on the next one's: they
 * are moved down and joined to their bed by a line.
 */
object ColumnFigure {
    /** The scales offered, as 1 to so many. */
    val SCALES: List<Int> = listOf(10, 20, 50, 100, 200, 500, 1_000, 2_000, 5_000, 10_000, 20_000, 50_000)

    /** Paper for an A4 page of a report, and for a phone's screen: narrower, so that the words are large enough. */
    enum class Size(val width: Double, val height: Double, internal val text: Double, internal val pattern: Double) {
        PAGE(180.0, 252.0, 2.7, 30.0), SCREEN(100.0, 130.0, 2.7, 20.0)
    }

    private const val MARGIN = 3.0
    private const val HEAD = 9.0
    private const val LEAD = 5.0

    // What is left of a page for the beds.
    private fun room(size: Size) = size.height - 2 * MARGIN - 12.0 - HEAD - 4.0

    /** The largest scale at which [beds] go on one page of [size]; the smallest there is when none does. */
    fun scaleFor(beds: List<ColumnBed>, size: Size = Size.PAGE): Int {
        val tall = beds.maxOfOrNull { it.bottom }?.minus(beds.minOf { it.top }) ?: 0.0
        return SCALES.firstOrNull { tall * 1000 / it <= room(size) } ?: SCALES.last()
    }

    // One bed's part of a page: what of it is drawn, and its words, which stand where it begins alone.
    private class Row(val bed: ColumnBed, val from: Double, val to: Double, val lines: List<String>, val begun: Boolean)

    /**
     * The pages of [beds] (from the top down, none over another) at 1 to
     * [scale], called [title]. With [rising] the scale beside it counts
     * from the foot up, as a measured section's thickness does.
     */
    fun of(beds: List<ColumnBed>, scale: Int, title: String, words: ColumnWords, width: TextWidth, size: Size = Size.PAGE, rising: Boolean = false, look: () -> Unit = {}): List<Figure> {
        require(beds.isNotEmpty() && scale > 0) { "a column has beds and a scale" }
        val top = beds.minOf { it.top }
        val foot = beds.maxOf { it.bottom }
        val unit = 1000.0 / scale
        val room = room(size)
        val line = size.text * 1.35
        val edges = columns(size, beds, width, words)
        val textWide = edges[7] - edges[6] - 2.0

        // How thick the run of beds of its unit is in the drawing, one after the other: under a line of text its name has no room.
        val runs = HashMap<ColumnBed, Double>()
        run {
            var first = 0
            for (k in 1..beds.size) if (k == beds.size || beds[k].unit != beds[first].unit || beds[k].top - beds[k - 1].bottom > 1e-9) {
                for (j in first until k) runs[beds[j]] = (beds[k - 1].bottom - beds[first].top) * unit
                first = k
            }
        }

        fun wordsOf(b: ColumnBed): List<String> {
            // The number too, and the thickness and the unit: a thin bed has no room for them beside the column.
            val thin = if (b.thickness * unit < line) "${plain(b.thickness)} m" else ""
            val of = b.unit?.takeIf { runs.getValue(b) < line }.orEmpty()
            val said = listOfNotNull(b.rock, b.text?.takeIf { it != b.rock }).map { it.trim() }.filter { it.isNotEmpty() }
            val lines = wrapped((listOf(b.name, thin, of) + said.joinToString(if (said.any { t -> t.any { it.code > 0x2e80 } }) "：" else ": ")).filter { it.isNotBlank() }.joinToString("  "), size.text, textWide, width)
            // One that alone would fill a page is cut, and says so.
            val most = (room / line).toInt() - 1
            return if (lines.size > most) lines.take(most - 1) + (lines[most - 1].trimEnd() + " …") else lines
        }

        val pages = ArrayList<List<Row>>()
        val starts = ArrayList<Double>()
        var from = top
        var i = 0
        val said = beds.map { look(); wordsOf(it) }
        while (i < beds.size) {
            look()
            val until = from + room / unit
            val rows = ArrayList<Row>()
            var used = 0.0
            var end = from
            while (i < beds.size) {
                val b = beds[i]
                if (b.top >= until - 1e-9) break
                val begun = b.top >= from - 1e-9
                val lines = if (begun) said[i] else listOf(words.goesOn)
                val high = maxOf(lines.size, 1) * line + 1.0
                if (rows.isNotEmpty() && used + high > room) break
                used += high
                end = minOf(b.bottom, until)
                rows += Row(b, maxOf(b.top, from), end, lines, begun)
                if (b.bottom > until + 1e-9) break
                i++
            }
            pages += rows
            starts += from
            from = if (i < beds.size && beds[i].top > end) beds[i].top else end
        }

        return pages.mapIndexed { n, rows ->
            val start = starts[n]
            val y0 = MARGIN + 12.0 + HEAD
            fun y(depth: Double) = y0 + (depth - start) * unit
            val last = y(rows.maxOf { it.to })
            // The words' places: each beside its bed, pushed down by those before it, then up from the page's foot.
            val highs = rows.map { maxOf(it.lines.size, 1) * line + 1.0 }
            val at = DoubleArray(rows.size)
            var free = y0
            for (k in rows.indices) {
                at[k] = maxOf(y(rows[k].from), free)
                free = at[k] + highs[k]
            }
            var most = maxOf(y0 + room, last)
            for (k in rows.indices.reversed()) {
                at[k] = minOf(at[k], most - highs[k])
                most = at[k]
            }
            val bottom = maxOf(last, at.last() + highs.last())
            val patches = rows.map { r -> Patch(rect(edges[4], y(r.from), edges[5], maxOf(y(r.to), y(r.from) + 0.01)), listOf(r.bed.id), beds.indexOf(r.bed)) }
            Figure(size.width, if (size == Size.SCREEN) bottom + MARGIN + 1.0 else size.height, patches = patches) { inks ->
                text(fitted(title, 4.4, size.width - 2 * MARGIN, width, bold = true), Xy(MARGIN, MARGIN + 4.2), 4.4, inks.ink, bold = true)
                val note = listOfNotNull("${words.scale} 1:$scale", words.page.format(Locale.ROOT, n + 1, pages.size).takeIf { pages.size > 1 }).joinToString("   ")
                text(note, Xy(MARGIN, MARGIN + 9.2), size.text, inks.faint)
                // The head.
                val names = listOf(if (rising) words.height else words.depth, words.unit, words.bed, words.thickness, words.column, "", words.text)
                for (k in 0 until 7) if (names[k].isNotEmpty()) {
                    val lines = wrapped(names[k], size.text, edges[k + 1] - edges[k] - 0.6, width).take(2)
                    lines.forEachIndexed { j, t -> text(t, Xy((edges[k] + edges[k + 1] - width(t, size.text, false)) / 2, y0 - HEAD + (HEAD - lines.size * line) / 2 + (j + 0.78) * line), size.text, inks.ink) }
                }
                line(listOf(Xy(edges[0], y0 - HEAD), Xy(edges[7], y0 - HEAD)), 0.3, inks.ink)
                line(listOf(Xy(edges[0], y0), Xy(edges[7], y0)), 0.3, inks.ink)
                for (k in edges.indices) line(listOf(Xy(edges[k], y0 - HEAD), Xy(edges[k], if (k <= 5) last else bottom)), if (k == 0 || k == 7) 0.3 else 0.18, inks.ink)

                // The scale beside it: a number at every step, which never run into one another.
                val step = STEPS.first { it * unit >= size.text * 2.2 }
                val base = if (rising) foot else top
                var k = Math.ceil((if (rising) foot - (start + (last - y0) / unit) else start - top) / step - 1e-6).toLong()
                while (true) {
                    val value = k * step
                    val depth = if (rising) base - value else base + value
                    if (depth < start - 1e-6 || depth > start + (last - y0) / unit + 1e-6) break
                    val py = y(depth)
                    line(listOf(Xy(edges[0], py), Xy(edges[0] + 1.6, py)), 0.18, inks.ink)
                    val shown = if (rising) value else top + value
                    text(plain(shown), Xy(edges[0] + 2.0, (py + size.text * 0.36).coerceIn(y0 + size.text * 0.8, maxOf(y0 + size.text * 0.8, last - 0.3))), size.text * 0.92, inks.ink)
                    k++
                }

                units(rows, start).forEach { (name, a, b) ->
                    line(listOf(Xy(edges[1], y(b)), Xy(edges[2], y(b))), 0.18, inks.ink)
                    val lines = wrapped(name, size.text, edges[2] - edges[1] - 1.0, width).take(((y(b) - y(a)) / line).toInt())
                    lines.forEachIndexed { j, t -> text(t, Xy((edges[1] + edges[2] - width(t, size.text, false)) / 2, (y(a) + y(b) - lines.size * line) / 2 + (j + 0.78) * line), size.text, inks.ink) }
                }

                var free2 = Double.NEGATIVE_INFINITY
                rows.forEachIndexed { r, row ->
                    val (a, b) = y(row.from) to y(row.to)
                    val shape = rect(edges[4], a, edges[5], b)
                    RockPatterns.of(row.bed.rock)?.let { fill(listOf(shape), it, inks.ink, Xy(edges[4], y0)) }
                    line(listOf(Xy(edges[4], a), Xy(edges[5], a)), 0.22, inks.ink)
                    line(listOf(Xy(edges[4], b), Xy(edges[5], b)), 0.22, inks.ink)
                    // Its number and thickness, where there is room under the last ones.
                    val middle = (a + b) / 2 + size.text * 0.36
                    if (row.begun && middle - size.text > free2) {
                        val name = fitted(row.bed.name, size.text, edges[3] - edges[2] - 0.8, width)
                        text(name, Xy((edges[2] + edges[3] - width(name, size.text, false)) / 2, middle), size.text, inks.ink)
                        val thick = plain(row.bed.thickness)
                        text(thick, Xy((edges[3] + edges[4] - width(thick, size.text, false)) / 2, middle), size.text, inks.ink)
                        free2 = middle
                    }
                    // The line from the bed to its words, and the words.
                    line(listOf(Xy(edges[5], a), Xy(edges[6], at[r]), Xy(edges[7], at[r])), 0.18, inks.ink)
                    row.lines.forEachIndexed { j, t -> text(t, Xy(edges[6] + 1.0, at[r] + 0.5 + (j + 0.78) * line), size.text, inks.ink) }
                }
                line(listOf(Xy(edges[5], last), Xy(edges[6], bottom), Xy(edges[7], bottom)), 0.18, inks.ink)
                line(listOf(Xy(edges[0], last), Xy(edges[5], last)), 0.3, inks.ink)
            }
        }
    }

    // Where the head's columns begin, and the last ends: the scale, the unit, the bed, its thickness, the pattern, the way to the words, the words.
    private fun columns(size: Size, beds: List<ColumnBed>, width: TextWidth, words: ColumnWords): List<Double> {
        val t = size.text
        val most = beds.maxOf { it.bottom }
        val scale = maxOf(width(plain(most), t, false) + 3.5, 9.0)
        val unit = if (beds.any { it.unit != null }) (beds.maxOf { width(it.unit.orEmpty(), t, false) } + 2.0).coerceIn(9.0, size.width * 0.14) else 0.0
        val name = (beds.maxOf { width(it.name, t, false) } + 2.0).coerceIn(7.0, size.width * 0.13)
        val thick = maxOf(beds.maxOf { width(plain(it.thickness), t, false) } + 2.0, 9.0)
        val edges = ArrayList<Double>()
        var x = MARGIN
        for (w in listOf(scale, unit, name, thick, size.pattern, LEAD)) {
            edges += x
            x += w
        }
        edges += x
        edges += size.width - MARGIN
        return edges
    }

    // Beds of one unit one after the other, as one: its name, from where to where.
    private fun units(rows: List<Row>, start: Double): List<Triple<String, Double, Double>> {
        val out = ArrayList<Triple<String, Double, Double>>()
        for (r in rows) {
            val name = r.bed.unit.orEmpty()
            val last = out.lastOrNull()
            if (last != null && last.first == name && abs(last.third - r.from) < 1e-9) out[out.size - 1] = Triple(name, last.second, r.to) else out += Triple(name, maxOf(r.from, start), r.to)
        }
        return out.filter { it.first.isNotEmpty() }
    }

    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double) = listOf(Xy(x0, y0), Xy(x1, y0), Xy(x1, y1), Xy(x0, y1))

    private val STEPS = generateSequence(0.1) { it * 10 }.take(7).flatMap { sequenceOf(it, it * 2, it * 5) }.toList()

    /** [v] to a hundredth with no zeros after it. */
    internal fun plain(v: Double): String = String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }
}
