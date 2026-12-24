package org.geocrew.core.report

import java.io.OutputStream
import org.geocrew.core.geology.Inks
import org.geocrew.core.geology.wrapped
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/** Lays a report out on A4 and writes it as a PDF, a page at a time. */
class PdfReport private constructor(private val file: PdfFile, private val footer: (Int) -> String, private val look: () -> Unit) {
    // What is drawn on the page being filled, run when it is full; and how far down it is filled.
    private var drawn = ArrayList<(PdfPaper) -> Unit>()
    private var y = ReportPage.MARGIN
    private var number = 0

    // The page being filled: A4, but for one with a wide drawing on it.
    private var width = ReportPage.WIDTH
    private var height = ReportPage.HEIGHT

    private val bottom = ReportPage.HEIGHT - ReportPage.MARGIN
    private val left = ReportPage.MARGIN

    private fun measure(text: String, size: Double, bold: Boolean) = file.width(text, bold) * size

    private fun turn() {
        number++
        val marks = drawn
        val foot = footer(number)
        val (wide, high) = width to height
        file.page(wide, high) { paper ->
            for (m in marks) m(paper)
            if (foot.isNotEmpty()) paper.text(foot, Xy((wide - measure(foot, SMALL, false)) / 2, high - 10), SMALL, FAINT)
        }
        width = ReportPage.WIDTH
        height = ReportPage.HEIGHT
        drawn = ArrayList()
        y = ReportPage.MARGIN
    }

    // Goes on on a new page unless [high] mm are left on this one.
    private fun room(high: Double) {
        if (y + high > bottom && y > ReportPage.MARGIN) turn()
    }

    private fun line(text: String, x: Double, size: Double, color: Int = INK, bold: Boolean = false, foot: Double = y) {
        if (text.isNotEmpty()) drawn += { it.text(text, Xy(x, foot), size, color, bold) }
    }

    private fun heading(h: Block.Heading) {
        val size = HEADS[h.level.coerceIn(1, 4) - 1]
        val lines = wrapped(h.text, size, ReportPage.INSIDE, ::measure)
        if (y > ReportPage.MARGIN) y += size * 0.7
        // Never alone at the foot of a page: some of what follows goes with it.
        room(lines.size * size * LEAD + FOLLOWS)
        if (h.level < 3) y.let { at -> drawn += { it.mark(h.text, at) } }
        for (l in lines) {
            y += size * LEAD
            line(l, left, size, bold = true, foot = y - size * 0.35)
        }
        y += size * 0.3
    }

    private fun paragraph(p: Block.Paragraph) {
        val size = if (p.small) SMALL else TEXT
        val before = if (p.name.isEmpty()) 0.0 else measure(p.name, size, true) + 1
        // The first line leaves room for the name; the others take the whole width.
        val lines = if (before == 0.0) {
            wrapped(p.text, size, ReportPage.INSIDE, ::measure)
        } else {
            val first = wrapped(p.text, size, (ReportPage.INSIDE - before).coerceAtLeast(20.0), ::measure).first()
            val rest = p.text.drop(p.text.indexOf(first).coerceAtLeast(0) + first.length).removePrefix("\n").trimStart(' ')
            listOf(first) + if (rest.isEmpty()) emptyList() else wrapped(rest, size, ReportPage.INSIDE, ::measure)
        }
        lines.forEachIndexed { i, l ->
            room(size * LEAD)
            y += size * LEAD
            val foot = y - size * 0.35
            if (i == 0 && before > 0) line(p.name, left, size, bold = true, foot = foot)
            line(l, left + if (i == 0) before else 0.0, size, if (p.small) FAINT else INK, foot = foot)
        }
        y += size * 0.25
    }

    private fun table(t: Block.Table) {
        val shares = t.columns.sum()
        val edges = t.columns.runningFold(left) { x, c -> x + c / shares * ReportPage.INSIDE }
        val pad = 1.2
        fun broken(row: List<String>) = t.columns.indices.map { c -> wrapped(row.getOrElse(c) { "" }, CELL, edges[c + 1] - edges[c] - 2 * pad, ::measure) }
        val head = if (t.head.isEmpty()) null else broken(t.head)

        // Lines [from] until [to] of a row's cells, in a box of its own.
        fun part(cells: List<List<String>>, from: Int, to: Int, bold: Boolean) {
            val high = (to - from) * CELL * LEAD + 2 * pad
            val top = y
            if (bold) drawn += { it.area(listOf(listOf(Xy(edges.first(), top), Xy(edges.last(), top), Xy(edges.last(), top + high), Xy(edges.first(), top + high))), SHADE) }
            cells.forEachIndexed { c, lines ->
                for (i in from until minOf(to, lines.size)) line(lines[i], edges[c] + pad, CELL, bold = bold, foot = top + pad + (i - from + 1) * CELL * LEAD - CELL * 0.35)
            }
            drawn += { paper ->
                for (x in edges) paper.line(listOf(Xy(x, top), Xy(x, top + high)), 0.15, RULE)
                for (at in listOf(top, top + high)) paper.line(listOf(Xy(edges.first(), at), Xy(edges.last(), at)), 0.15, RULE)
            }
            y += high
        }
        fun headed() { head?.let { h -> part(h, 0, h.maxOf { it.size }, true) } }
        val least = 2 * pad + CELL * LEAD
        room((head?.let { h -> h.maxOf { it.size } * CELL * LEAD + 2 * pad } ?: 0.0) + least)
        headed()
        for (row in t.rows) {
            look()
            val cells = broken(row)
            val lines = cells.maxOf { it.size }
            var from = 0
            // A row that fits a page stays whole; a longer one is cut where the page ends.
            if (y + lines * CELL * LEAD + 2 * pad > bottom && lines * CELL * LEAD < (bottom - ReportPage.MARGIN) / 2) { turn(); headed() }
            while (from < lines) {
                val fit = ((bottom - y - 2 * pad) / (CELL * LEAD)).toInt()
                if (fit < 1) { turn(); headed(); continue }
                val to = minOf(lines, from + fit)
                part(cells, from, to, false)
                from = to
            }
        }
        y += 3
    }

    private fun pictures(p: Block.Pictures) {
        val wide = (ReportPage.INSIDE - (p.across - 1) * ReportPage.GAP) / p.across
        for (row in p.pictures.chunked(p.across)) {
            look()
            val sized = row.map { (picture, says) ->
                val scale = minOf(wide / picture.width, ReportPage.TALLEST / picture.height)
                Triple(picture, picture.width * scale to picture.height * scale, wrapped(says, SMALL, wide, ::measure).takeIf { says.isNotEmpty() }.orEmpty())
            }
            val high = sized.maxOf { it.second.second }
            val words = sized.maxOf { it.third.size } * SMALL * LEAD
            room(high + words + 2)
            val top = y
            sized.forEachIndexed { i, (picture, size, lines) ->
                val x = left + i * (wide + ReportPage.GAP)
                drawn += { it.picture(picture, Box(x, top, x + size.first, top + size.second)) }
                lines.forEachIndexed { k, l -> line(l, x, SMALL, FAINT, foot = top + high + (k + 1) * SMALL * LEAD - SMALL * 0.2) }
            }
            y += high + words + 3
        }
    }

    private fun drawing(d: Block.Drawing) {
        val f = d.figure
        val wide = ReportPage.wide(f)
        if (wide != null) {
            // On its side with the heading over it, when no more than that is on the page.
            if (y > ReportPage.MARGIN && y + f.height > wide.second - ReportPage.MARGIN) turn()
            width = wide.first
            height = wide.second
            val at = Xy((width - f.width) / 2, y)
            drawn += { it.moved(at) { paper -> f.draw(paper, Inks.LIGHT) } }
            turn()
            return
        }
        room(f.height + 2)
        val top = y
        drawn += { it.moved(Xy(left + (ReportPage.INSIDE - f.width) / 2, top)) { paper -> f.draw(paper, Inks.LIGHT) } }
        y += f.height + 2
    }

    private fun add(b: Block) {
        look()
        when (b) {
            is Block.Heading -> heading(b)
            is Block.Paragraph -> paragraph(b)
            is Block.Table -> table(b)
            is Block.Pictures -> pictures(b)
            is Block.Drawing -> drawing(b)
            Block.NewPage -> if (y > ReportPage.MARGIN) turn()
        }
    }

    companion object {
        private const val INK = 0xff191919.toInt()
        private const val FAINT = 0xff5a5a5a.toInt()
        private const val RULE = 0xff8a8a8a.toInt()
        private const val SHADE = 0xffececec.toInt()
        private val HEADS = listOf(6.6, 5.2, 4.3, 3.9)
        private const val TEXT = 3.7
        private const val CELL = 3.3
        private const val SMALL = 3.0
        private const val LEAD = 1.5
        private const val FOLLOWS = 18.0

        /** Writes [blocks] to [out] as a PDF called [title], in the shapes of [glyphs], with [footer] under each page; [look] is asked now and then whether to go on. */
        fun write(blocks: Sequence<Block>, out: OutputStream, glyphs: Glyphs, title: String, footer: (Int) -> String = { "$it" }, look: () -> Unit = {}) {
            val file = PdfFile(out, glyphs, title)
            val report = PdfReport(file, footer, look)
            for (b in blocks) report.add(b)
            if (report.drawn.isNotEmpty() || report.number == 0) report.turn()
            file.finish()
        }
    }
}
