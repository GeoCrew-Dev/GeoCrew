package org.geocrew.core.report

import java.io.OutputStream
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.dashes
import org.geocrew.core.geology.fitted
import org.geocrew.core.geology.wrapped
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** A label: the sample's [number], what else it says ([lines]), and its QR [code], rows of dark and light squares without a margin (null for none). */
class SampleLabel(val number: String, val lines: List<String>, val code: List<BooleanArray>?)

/** How labels lie on an A4 page, edge to edge: 70 by 37 mm for 24, as label paper has them. */
enum class LabelSheet(val columns: Int, val rows: Int) {
    TEN(2, 5), TWENTY_FOUR(3, 8), FORTY(4, 10);

    val count get() = columns * rows
    val width get() = ReportPage.WIDTH / columns

    /** Label paper's heights are whole millimetres; what is left of the page is above and below. */
    val height get() = when (this) { TEN -> 59.0; TWENTY_FOUR -> 37.0; FORTY -> 29.0 }
    val top get() = (ReportPage.HEIGHT - rows * height) / 2

    companion object {
        fun of(count: Int): LabelSheet? = entries.firstOrNull { it.count == count }
    }
}

/** Labels for samples, several to an A4 page, with a line to cut along (ADR 0027). */
object SampleLabels {
    // The least a label keeps clear of its edge, in mm: printers leave that much blank.
    private const val EDGE = 4.0
    private const val SMALL = 2.7
    private const val INK = 0xff191919.toInt()
    private const val CUT = 0xffbdbdbd.toInt()

    /** The pages [labels] fill, the first [skip] places left empty: they were used off that sheet before. */
    fun pages(labels: List<SampleLabel>, sheet: LabelSheet, skip: Int = 0): Sequence<Figure> {
        require(skip in 0 until sheet.count) { "a sheet has ${sheet.count} places" }
        return (List<SampleLabel?>(skip) { null } + labels).chunked(sheet.count).asSequence().map { page ->
            Figure(ReportPage.WIDTH, ReportPage.HEIGHT) {
                page.forEachIndexed { i, label ->
                    if (label == null) return@forEachIndexed
                    val x = i % sheet.columns * sheet.width
                    val y = sheet.top + i / sheet.columns * sheet.height
                    // Each its own cuts to the right and below, the first row and those above it too: none is drawn twice.
                    val corner = Xy(x + sheet.width, y + sheet.height)
                    val cuts = ArrayList<List<Xy>>()
                    if (i % sheet.columns < sheet.columns - 1) cuts += listOf(Xy(corner.x, y), corner)
                    cuts += listOf(Xy(x, corner.y), corner)
                    if (i < sheet.columns || page[i - sheet.columns] == null) cuts += listOf(Xy(x, y), Xy(corner.x, y))
                    for (c in cuts) for (d in dashes(c, 1.0, 1.0)) line(d, 0.1, CUT)
                    within(Box(x, y, corner.x, corner.y)) { label(label, x, y, sheet) }
                }
            }
        }
    }

    private fun org.geocrew.core.geology.FigurePaper.label(label: SampleLabel, x: Double, y: Double, sheet: LabelSheet) {
        val side = sheet.height - 2 * EDGE
        var left = x + EDGE
        label.code?.let { code ->
            val square = side / code.size
            // Runs of dark squares, all filled at once: no seams between them.
            val runs = ArrayList<List<Xy>>()
            code.forEachIndexed { row, squares ->
                var c = 0
                while (c < squares.size) {
                    val from = c
                    while (c < squares.size && squares[c]) c++
                    if (c > from) {
                        val (x0, x1) = left + from * square to left + c * square
                        val (y0, y1) = y + EDGE + row * square to y + EDGE + (row + 1) * square
                        runs += listOf(Xy(x0, y0), Xy(x1, y0), Xy(x1, y1), Xy(x0, y1))
                    }
                    c++
                }
            }
            area(runs, INK)
            // A code is read only with four squares clear about it.
            left += side + maxOf(2.5, 4 * square)
        }
        val wide = x + sheet.width - EDGE - left
        // The number as large as it goes in one line; a long one in two or three small ones, never cut: it is what the label is for.
        val sizes = generateSequence(side * 0.2) { it - 0.2 }.takeWhile { it >= 2.4 }
        val size = sizes.firstOrNull { width(label.number, it, true) <= wide } ?: 2.4
        val number = if (width(label.number, size, true) <= wide) listOf(label.number) else wrapped(label.number, size, wide) { t, s, _ -> width(t, s, true) }
        var foot = y + EDGE + size * 0.9
        for (l in number) {
            text(l, Xy(left, foot), size, INK, bold = true)
            foot += size * 1.2
        }
        foot += SMALL * 0.5
        val lines = label.lines.filter { it.isNotBlank() }.flatMap { l -> wrapped(l.replace('\n', ' '), SMALL, wide) { t, s, b -> width(t, s, b) }.let { if (it.size > 2) listOf(it[0], fitted(it.drop(1).joinToString(""), SMALL, wide, { t, s, b -> width(t, s, b) })) else it } }
        for (l in lines) {
            if (foot > y + sheet.height - EDGE + 0.5) break
            text(l, Xy(left, foot), SMALL, INK)
            foot += SMALL * 1.3
        }
    }

    /** Writes them as a PDF, a page at a time; [look] is asked now and then whether to go on. */
    fun write(labels: List<SampleLabel>, sheet: LabelSheet, skip: Int, out: OutputStream, glyphs: Glyphs, title: String, look: () -> Unit = {}) {
        val file = PdfFile(out, glyphs, title)
        for (page in pages(labels, sheet, skip)) {
            look()
            file.page(page.width, page.height) { page.draw(it) }
        }
        file.finish()
    }
}

/** Numbers in the order people read them: YP2 before YP10, whatever stands between the digits. */
object NumberOrder : Comparator<String> {
    private val parts = Regex("[0-9]+|[^0-9]+")

    override fun compare(a: String, b: String): Int {
        val (x, y) = parts.findAll(a).map { it.value }.toList() to parts.findAll(b).map { it.value }.toList()
        for ((p, q) in x zip y) {
            val c = if (p[0] in '0'..'9' && q[0] in '0'..'9') p.trimStart('0').let { m -> q.trimStart('0').let { n -> compareValuesBy(m, n, { it.length }, { it }) } } else p.compareTo(q)
            if (c != 0) return c
        }
        return compareValues(x.size, y.size).takeIf { it != 0 } ?: a.compareTo(b)
    }
}
