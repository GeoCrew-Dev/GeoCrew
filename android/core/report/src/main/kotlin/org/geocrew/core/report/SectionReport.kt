package org.geocrew.core.report

import kotlin.math.cos
import org.geocrew.core.geology.Figure
import org.geocrew.core.geology.MeasuredSection
import org.geocrew.core.geology.SectionLayer
import org.geocrew.core.geology.SectionProblem

/**
 * What a measured section comes to, for paper: the table of its legs, the
 * table of its beds, and with them the section and the column as drawn.
 * [title] names it. Lengths are to a hundredth of a metre.
 */
class SectionReport(private val section: MeasuredSection, private val title: String, private val zh: Boolean) {
    private fun round(v: Double): Double = (Math.round(v * 100) / 100.0).let { if (it == 0.0) 0.0 else it }
    private fun whole(v: Double): Number = if (v % 1 == 0.0 && Math.abs(v) < 1e15) v.toLong() else v
    private fun angle(v: Double): Number = whole(Math.round(v * 10) / 10.0)

    private val start = section.legs.first().height

    /** The traverse: a row a leg, with how far and how high it has come by its end. */
    fun legs(): Sheet {
        val name = if (zh) "导线表" else "Legs"
        val head = if (zh) listOf("导线号", "方位（°）", "坡度（°）", "斜距（米）", "水平距（米）", "高差（米）", "累计水平距（米）", if (start != null) "终点高程（米）" else "累计高差（米）", "终点往东（米）", "终点往北（米）", "描述")
        else listOf("Leg", "Azimuth (°)", "Slope (°)", "Slope length (m)", "Level distance (m)", "Rise (m)", "Level distance so far (m)", if (start != null) "Height at its end (m)" else "Rise so far (m)", "East of the start (m)", "North of the start (m)", "Description")
        val rows = section.legs.mapIndexed { i, l ->
            val end = section.stations[i + 1]
            listOf<Any?>(
                l.name, angle(l.azimuth), angle(l.slope), round(l.length), round(l.length * cos(Math.toRadians(l.slope))), round(end.up - section.stations[i].up), round(end.along), round((start ?: 0.0) + end.up),
                round(end.east), round(end.north), l.note,
            )
        }
        return Sheet("$name", "$title $name", mind() + ((if (zh) "方位" else "Azimuths") to AS_WRITTEN.getValue(zh)), head, rows)
    }

    // From where to where a bed lies: 0-1 at 12.5.
    private fun place(leg: Int, at: Double) = section.legs[leg].name + (if (zh) " 的 " else " at ") + whole(round(at)) + (if (zh) " 米" else " m")

    /** The beds in the order walked: where each lies, its attitude, how thick it truly is and how thick all are up to it. */
    fun beds(): Sheet {
        val name = if (zh) "分层表" else "Beds"
        val head = if (zh) listOf("层号", "地层", "岩性", "从", "到", "斜距（米）", "倾向（°）", "倾角（°）", "产状来自", "真厚度（米）", "累计厚度（米）", "描述")
        else listOf("Bed", "Unit", "Rock", "From", "To", "Slope length (m)", "Dip direction (°)", "Dip (°)", "Attitude from", "True thickness (m)", "Thickness so far (m)", "Description")
        // The beds whose ground is counted as another's.
        val taken = section.problems.filter { it.spoils && it.next != null && it.kind != SectionProblem.Kind.LEG_GAP }.groupBy({ it.next }, { it.name })
        var sum = 0.0
        val rows = section.layers.map { l ->
            val with = taken[l.bed.name]?.joinToString(if (zh) "、" else ", ")?.let { if (zh) "（含没算进去的第 $it 层）" else "(with bed $it, left out)" }
            val t = section.forward(l)
            sum += t ?: 0.0
            listOf<Any?>(
                l.bed.name, l.bed.unit, l.bed.rock, l.pieces.first().let { place(it.leg, it.from) }, l.pieces.last().let { place(it.leg, it.to) }, round(l.length), l.plane?.dipDirection?.let(::angle), l.plane?.dip?.let(::angle), from(l),
                t?.let(::round), t?.let { round(sum) }, listOfNotNull(l.bed.note, with).joinToString(" ").ifEmpty { null },
            )
        }
        return Sheet(name, "$title $name", mind(), head, rows)
    }

    private fun from(l: SectionLayer): String = if (l.plane == null) "" else if (l.borrowed != null) (if (zh) "第 ${l.borrowed} 层" else "Bed ${l.borrowed}") else if (zh) "本层" else "Its own"

    /** What the tables do not say of themselves, a line each. */
    fun notes(): List<String> = buildList {
        val total = section.layers.sumOf { section.forward(it) ?: 0.0 }
        val measured = section.layers.any { it.thickness != null }
        if (measured) add(if (zh) "真厚度按 斜距 ×（sin 倾角 × cos 坡度 × cos（导线方位 − 倾向）＋ sin 坡度 × cos 倾角）算。各层合计 ${whole(round(total))} 米。" else "True thickness is slope length × (sin dip × cos slope × cos(azimuth − dip direction) + sin slope × cos dip). All beds together: ${whole(round(total))} m.")
        if (section.layers.any { it.borrowed != null }) add(if (zh) "没量产状的层，用的是离它最近的那一层的，见「产状来自」。" else "Beds whose attitude was not measured go by the nearest one's: see Attitude from.")
        if (section.layers.any { (section.forward(it) ?: 0.0) < -0.005 }) add(if (zh) "真厚度带负号的层，是往回走的（多半过了褶皱的轴，或者产状、方位写错了），累计时减掉。" else "Beds with a minus are walked back through, as past a fold's hinge, or their attitude or azimuth is written wrong; they are taken off the sum.")
        add(AS_WRITTEN.getValue(zh))
    }

    /** What makes the numbers wrong, a line each: whoever reads the file has not seen the page. */
    fun warnings(): List<String> = section.problems.filter { it.spoils }.map { p ->
        if (p.kind == SectionProblem.Kind.LEG_GAP) {
            if (zh) "${p.name} 到 ${p.next} 之间少一条导线，后面的位置和厚度都不对。" else "A leg is missing between ${p.name} and ${p.next}: places and thicknesses after it are wrong."
        } else {
            if (zh) "第 ${p.name} 层填得不对，没有算进去" + (p.next?.let { "，它那一段算到了第 $it 层里" } ?: "") + "。"
            else "Bed ${p.name} is filled in wrong and left out" + (p.next?.let { "; its ground is counted as bed $it" } ?: "") + "."
        }
    }

    private fun mind(): List<Pair<String, String>> = warnings().map { (if (zh) "注意" else "Mind") to it }

    /** All of it as a report: [figure] the section, [columns] its column's pages, each drawn as a picture too by [draw] for a format that takes no drawing. */
    fun blocks(figure: Figure?, columns: List<Figure>, draw: (Figure) -> Picture): Sequence<Block> = sequence {
        yield(Block.Heading(1, title))
        for (w in warnings()) yield(Block.Paragraph(w, name = if (zh) "注意：" else "Mind: "))
        if (figure != null) yield(Block.Drawing(figure, draw(figure)))
        for (table in listOf(legs(), beds())) if (table.rows.isNotEmpty()) {
            yield(Block.Heading(2, table.name))
            yield(Block.Table(shares(table), table.head, table.rows.map { r -> r.map { it?.toString().orEmpty() } }))
        }
        for (note in notes()) yield(Block.Paragraph(note, small = true))
        for (page in columns) {
            yield(Block.NewPage)
            yield(Block.Drawing(page, draw(page)))
        }
    }

    // As wide as its longest cell needs, words that run on no wider than four short ones.
    private fun shares(t: Sheet): List<Double> = t.head.indices.map { i ->
        t.rows.maxOf { r -> r.getOrNull(i)?.toString().orEmpty().sumOf { (if (it.code > 0x2e80) 2 else 1).toInt() } }.coerceIn(6, 18).toDouble()
    }

    private companion object {
        // A compass points off true north by a few degrees; thicknesses are right all the same, as legs and beds are off alike.
        val AS_WRITTEN = mapOf(true to "方位和倾向照记录的写，没有改磁偏角。", false to "Azimuths and dip directions are as written down, with no magnetic declination taken off.")
    }
}
