package org.geocrew.core.report

import org.geocrew.core.geology.Figure

/** A piece of a report, one under the other as they come. */
sealed interface Block {
    /** A heading of [level] 1 (the largest) to 4; those of 1 and 2 are listed for jumping to. */
    data class Heading(val level: Int, val text: String) : Block

    /** Text, its lines broken where it says so; [name] stands before it in bold ("描述："), and [small] is for notes. */
    data class Paragraph(val text: String, val name: String = "", val small: Boolean = false) : Block

    /** A table: [columns], as shares of the page's width, a [head] row repeated on each page (none when empty) and [rows]. */
    data class Table(val columns: List<Double>, val head: List<String>, val rows: List<List<String>>) : Block

    /** Photos [across] to a row, each no higher than it needs, its words under it. */
    data class Pictures(val across: Int, val pictures: List<Pair<Picture, String>>) : Block

    /** A figure, true to its size: one wider than the page gets a page of its own on its side ([ReportPage.wide]). [picture] is the same drawn as a picture, for a format that takes no drawing. */
    class Drawing(val figure: Figure, val picture: Picture) : Block

    /** What follows begins on a new page. */
    data object NewPage : Block
}

/** Paper reports are laid out on: A4 with margins, in mm. */
object ReportPage {
    const val WIDTH = 210.0
    const val HEIGHT = 297.0
    const val MARGIN = 20.0
    const val INSIDE = WIDTH - 2 * MARGIN

    /** The tallest a photo gets: half a page, so that an upright one still leaves room for its point. */
    const val TALLEST = 120.0
    const val GAP = 4.0

    /** The width and height of the page [figure] needs when it does not go on an upright one: A4 on its side, or larger. Null when it does. */
    fun wide(figure: Figure): Pair<Double, Double>? =
        if (figure.width <= INSIDE + MARGIN) null else maxOf(HEIGHT, figure.width + 2 * MARGIN) to maxOf(WIDTH, figure.height + 2 * MARGIN + 10)
}
