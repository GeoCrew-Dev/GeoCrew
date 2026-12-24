package org.geocrew.core.report

/**
 * The form that goes to a laboratory with samples: who sends them ([about],
 * a name and what is filled in, blank to be written by hand), then the
 * samples, numbered: [head] and [rows], each cell a text, a number or nothing.
 */
class SampleForm(val title: String, val about: List<Pair<String, String>>, head: List<String>, rows: List<List<Any?>>, private val zh: Boolean) {
    private val head = listOf(if (zh) "序号" else "No.") + head
    private val rows = rows.mapIndexed { i, r -> listOf<Any?>(i + 1) + r }

    /** As a sheet for Excel. */
    fun sheet(): Sheet = Sheet(title, title, about, head, rows)

    /** As a report, for Word and PDF. */
    fun blocks(): Sequence<Block> = sequence {
        yield(Block.Heading(1, title))
        // Two to a line; what is not filled in leaves its cell empty to write in.
        yield(Block.Table(listOf(1.0, 2.2, 1.0, 2.2), emptyList(), about.chunked(2).map { pair -> pair.flatMap { (n, v) -> listOf(n, v) } + if (pair.size == 1) listOf("", "") else emptyList() }))
        yield(Block.Paragraph(""))
        yield(Block.Table(shares(), head, rows.map { r -> r.map { it?.toString().orEmpty() } }))
        yield(Block.Paragraph(""))
        yield(Block.Table(listOf(1.0, 2.2, 1.0, 2.2), emptyList(), listOf(if (zh) listOf("送样人签字", "", "收样人签字", "") else listOf("Sent by (signature)", "", "Received by (signature)", ""))))
    }

    // Each column by its longest line, a Chinese character counting as two, so that none is squeezed out by another.
    private fun shares(): List<Double> = head.indices.map { i ->
        (listOf(head[i]) + rows.map { it.getOrNull(i)?.toString().orEmpty() }).maxOf { t -> t.lineSequence().maxOf { l -> l.sumOf { (if (it.code > 0x2e80) 2 else 1).toInt() } } }.coerceIn(5, 26).toDouble()
    }
}
