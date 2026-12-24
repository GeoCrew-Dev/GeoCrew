package org.geocrew.core.geology

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.Templates

/**
 * One leg of a traverse, as measured along the ground: feature [id], called
 * [name] (0-1, 1-2, …), going [azimuth] degrees from north, [slope] degrees
 * up (down with a minus), [length] metres along the slope. [height] is that
 * of its start, where it was measured.
 */
class SectionLeg(val id: Long, val name: String, val azimuth: Double, val slope: Double, val length: Double, val height: Double? = null, val note: String? = null)

/**
 * A bed as noted on the way: feature [id], number [name], from where the one
 * before it ends to [at] metres along leg [leg] (null: that leg's end), what
 * it is of ([rock]), the unit it belongs to and its [attitude] where it was
 * measured.
 */
class SectionBed(val id: Long, val name: String, val leg: String, val at: Double?, val rock: String?, val unit: String?, val attitude: Planes.Plane?, val note: String? = null)

/** What is in the way of working a section out, or was left out of it, or is odd about it; [name] is the leg's or bed's, [id] its feature; [next] a second name, that of the bed or stop after it. */
class SectionProblem(val kind: Kind, val name: String, val id: Long?, val value: Double? = null, val next: String? = null) {
    /** Whether nothing can be worked out until it is put right. */
    val stops: Boolean get() = kind.stops

    /** Whether what is worked out in spite of it is wrong: lengths, places or thicknesses. */
    val spoils: Boolean get() = stops || kind in SPOILS

    private companion object {
        val SPOILS = setOf(Kind.LEG_GAP, Kind.BED_NO_LEG, Kind.BED_PAST_END, Kind.BED_NOTHING, Kind.BED_NOT_NUMBER)
    }

    enum class Kind(val stops: Boolean) {
        /** A leg without a direction of 0 to 360, a slope of -90 to 90 or a length. */
        LEG_VALUES(true),
        /** Two legs of one name. */
        LEG_TWICE(true),
        /** Between a leg's end [name] and the next one's start [next] a leg is missing, as their numbers say: all after it lies too near. */
        LEG_GAP(false),
        /** A bed on a leg that is not there. */
        BED_NO_LEG(false),
        /** A bed that ends past the end of its leg, by [value] metres. */
        BED_PAST_END(false),
        /** A bed that ends where the one before it does, or before its leg begins. */
        BED_NOTHING(false),
        /** A bed whose distance is written as something that is no number. */
        BED_NOT_NUMBER(false),
        /** A bed whose number comes out of turn on the way: its leg or its distance may be wrong. */
        BED_OUT_OF_TURN(false),
        /** A bed whose attitude is filled in but is none. */
        BED_ATTITUDE(false),
        /** No bed has an attitude: no thickness can be worked out. */
        NO_ATTITUDE(false),
        /** [value] metres of the traverse after the last bed belong to none. */
        REST(false),
        /** A bed walked through the other way than most: down through beds when most go up, as past a fold's hinge. */
        OTHER_WAY(false),
    }
}

/** A stop of the traverse: [east], [north] and [up] metres from where it starts, [along] metres of level ground walked, [name] as the legs call it. */
class SectionStation(val east: Double, val north: Double, val up: Double, val along: Double, val name: String)

/** A bed's part within leg [leg] (its place in the list): [from] to [to] metres along it, and the [thickness] of it: more than 0 going up through the beds, less going down. */
class SectionPiece(val leg: Int, val from: Double, val to: Double, val thickness: Double?)

/**
 * A bed worked out: its [pieces], its [plane] (its own, or a neighbour's when
 * [borrowed] names the bed it was measured in), and its [thickness] with the
 * sign of its pieces; null without an attitude anywhere.
 */
class SectionLayer(val bed: SectionBed, val pieces: List<SectionPiece>, val plane: Planes.Plane?, val borrowed: String?, val thickness: Double?) {
    /** Metres along the slope. */
    val length: Double get() = pieces.sumOf { it.to - it.from }
}

/**
 * A section measured along a traverse ([legs], in their order) with the beds
 * met on it, worked out: level distances, heights, true thicknesses.
 *
 * A bed's true thickness for a piece L long going α, up by β, across beds
 * dipping δ toward λ: L (sin δ cos β cos(α − λ) + sin β cos δ), the sum of
 * the way walked and the beds' upward normal. It is Leontovsky's formula,
 * L (sin δ cos β sin γ ± sin β cos δ) with γ from the strike, in the one form
 * that needs no choice of sign (Xu Bianyuan, Regional Geology of China 17(1),
 * 1998, 81-86).
 */
class MeasuredSection private constructor(val legs: List<SectionLeg>, val stations: List<SectionStation>, val layers: List<SectionLayer>, val problems: List<SectionProblem>) {
    /** Degrees from north from where the traverse starts to where it ends; the first leg's when it ends where it starts. */
    val direction: Double = stations.last().let { e -> if (hypot(e.east, e.north) < 1e-6) legs.first().azimuth else turn(Math.toDegrees(atan2(e.east, e.north))) }

    /** How thick all beds are together, one way less the other. */
    val thickness: Double = layers.sumOf { it.thickness ?: 0.0 }

    /** Whether the traverse goes up through the beds, from the old to the young unless they are overturned; null when it goes neither way. */
    val upward: Boolean? = if (abs(thickness) < 1e-9) null else thickness > 0

    /** Whether some legs go back against [direction], so that a drawing on that line would lie on itself. */
    val doubles: Boolean = legs.any { cos(Math.toRadians(it.azimuth - direction)) * cos(Math.toRadians(it.slope)) < -1e-6 }

    /** How thick [layer] is: more than 0 when it is walked through the way most are, less when it goes back; null without an attitude. */
    fun forward(layer: SectionLayer): Double? = layer.thickness?.let { if (upward == false) -it else it }

    /**
     * The beds one on the other as a column has them, the last walked through
     * on top when [lastOnTop], and how many are not among them: those with
     * no thickness, and those walked through once more. Past a fold's hinge
     * the way goes back through beds that are there already, and may turn and
     * go up through them a third time: only what lies above, or below, all
     * walked through before is new.
     */
    fun column(lastOnTop: Boolean): Pair<List<ColumnBed>, Int> {
        class Part(val layer: SectionLayer, val from: Double, val to: Double)
        val parts = ArrayList<Part>()
        var here = 0.0
        var low = 0.0
        var high = 0.0
        for (l in layers) {
            val end = here + (forward(l) ?: continue)
            if (end > high + 0.005) {
                parts += Part(l, maxOf(here, high), end)
                high = end
            } else if (end < low - 0.005) {
                parts += Part(l, end, minOf(here, low))
                low = end
            }
            here = end
        }
        parts.sortBy { it.from }
        val beds = parts.map { p ->
            val (a, b) = if (lastOnTop) high - p.to to high - p.from else p.from - low to p.to - low
            ColumnBed(p.layer.bed.id, p.layer.bed.name, a, b, p.layer.bed.rock, p.layer.bed.unit, p.layer.bed.note)
        }
        return (if (lastOnTop) beds.asReversed() else beds) to layers.size - parts.size
    }

    /** The place [at] metres along leg [leg]: east, north and up from the start. */
    fun place(leg: Int, at: Double): Triple<Double, Double, Double> {
        val l = legs[leg]
        val s = stations[leg]
        val level = at * cos(Math.toRadians(l.slope))
        val a = Math.toRadians(l.azimuth)
        return Triple(s.east + level * sin(a), s.north + level * cos(a), s.up + at * sin(Math.toRadians(l.slope)))
    }

    /** Where that place comes in a drawing: metres to the right and up, on the line of [direction], or with [unfolded] as the traverse goes. */
    fun drawn(leg: Int, at: Double, unfolded: Boolean): Xy {
        val (east, north, up) = place(leg, at)
        if (unfolded) return Xy(stations[leg].along + at * cos(Math.toRadians(legs[leg].slope)), up)
        val d = Math.toRadians(direction)
        return Xy(east * sin(d) + north * cos(d), up)
    }

    companion object {
        /** A bed may end this much past its leg before it is said: tapes and rounding. */
        const val SLACK = 0.05

        /** A piece of [length] metres going [azimuth], up by [slope], through beds as [plane]: how thick they are, less than 0 going down through them. */
        fun thickness(length: Double, azimuth: Double, slope: Double, plane: Planes.Plane): Double {
            val b = Math.toRadians(slope)
            val d = Math.toRadians(plane.dip)
            val across = plane.dipDirection?.let { cos(Math.toRadians(azimuth - it)) } ?: 0.0
            return length * (sin(d) * cos(b) * across + sin(b) * cos(d))
        }

        private fun turn(d: Double) = ((d % 360) + 360) % 360

        /** Works out [legs] and [beds], both in their order; [problems] are those found in reading them. Null when what is wrong is in the way ([SectionProblem.stops]) or there is no leg; then the problems say what. */
        fun of(legs: List<SectionLeg>, beds: List<SectionBed>, problems: List<SectionProblem> = emptyList()): Pair<MeasuredSection?, List<SectionProblem>> {
            val said = ArrayList(problems)
            for ((name, same) in legs.groupBy { it.name }) if (same.size > 1) said += SectionProblem(SectionProblem.Kind.LEG_TWICE, name, same[1].id)
            if (legs.isEmpty() || said.any { it.stops }) return null to said
            for ((a, b) in legs.zipWithNext()) {
                val (end, start) = a.name.substringAfterLast('-', "") to b.name.substringBefore('-', "")
                // Only where both are numbered by their stops.
                if (end.isNotEmpty() && start.isNotEmpty() && NumberOrder.compare(end, start) != 0) said += SectionProblem(SectionProblem.Kind.LEG_GAP, end, b.id, null, start)
            }
            val stations = ArrayList<SectionStation>()
            var here = SectionStation(0.0, 0.0, 0.0, 0.0, legs.first().name.substringBefore('-', "0"))
            stations += here
            legs.forEachIndexed { i, l ->
                val level = l.length * cos(Math.toRadians(l.slope))
                val a = Math.toRadians(l.azimuth)
                here = SectionStation(here.east + level * sin(a), here.north + level * cos(a), here.up + l.length * sin(Math.toRadians(l.slope)), here.along + level, l.name.substringAfterLast('-', "").ifEmpty { "${i + 1}" })
                stations += here
            }

            val places = legs.withIndex().associate { it.value.name to it.index }
            // Where each bed ends; one that cannot be placed is left out, and its ground goes to the next.
            val placed = ArrayList<Triple<SectionBed, Pair<Int, Double>, Pair<Int, Double>>>()
            val out = ArrayList<Triple<SectionProblem.Kind, SectionBed, Double?>>()
            var from = 0 to 0.0
            for (bed in beds) {
                val leg = places[bed.leg]
                if (leg == null) {
                    out += Triple(SectionProblem.Kind.BED_NO_LEG, bed, null)
                    continue
                }
                val length = legs[leg].length
                val at = bed.at ?: length
                if (at > length + SLACK) {
                    out += Triple(SectionProblem.Kind.BED_PAST_END, bed, at - length)
                    continue
                }
                val to = leg to at.coerceAtMost(length)
                if (at.isNaN() || at < 0 || to.first < from.first || (to.first == from.first && to.second <= from.second)) {
                    out += Triple(if (at.isNaN()) SectionProblem.Kind.BED_NOT_NUMBER else SectionProblem.Kind.BED_NOTHING, bed, null)
                    continue
                }
                placed += Triple(bed, from, to)
                from = to
            }
            // Its ground went to the bed after it by number, which is thicker than it should be.
            for ((kind, bed, value) in out) {
                val next = placed.map { it.first.name }.filter { NumberOrder.compare(it, bed.name) > 0 }.minWithOrNull(NumberOrder)
                said += SectionProblem(kind, bed.name, bed.id, value, next)
            }
            // What is left after the last bed.
            val left = legs.withIndex().sumOf { (i, l) -> if (i < from.first) 0.0 else if (i == from.first) l.length - from.second else l.length }
            if (placed.isNotEmpty() && left > SLACK) said += SectionProblem(SectionProblem.Kind.REST, placed.last().first.name, null, left)
            if (placed.isNotEmpty() && placed.none { it.first.attitude != null }) said += SectionProblem(SectionProblem.Kind.NO_ATTITUDE, "", null)

            // A bed not measured goes by the nearest that was, by the way between their middles.
            fun way(at: Pair<Int, Double>) = legs.take(at.first).sumOf { it.length } + at.second
            fun middle(p: Triple<SectionBed, Pair<Int, Double>, Pair<Int, Double>>) = (way(p.second) + way(p.third)) / 2
            val measured = placed.filter { it.first.attitude != null }
            val layers = placed.map { p ->
                val (bed, start, end) = p
                val near = if (bed.attitude != null) p else measured.minByOrNull { abs(middle(it) - middle(p)) }
                val plane = near?.first?.attitude
                val pieces = (start.first..end.first).mapNotNull { i ->
                    val a = if (i == start.first) start.second else 0.0
                    val b = if (i == end.first) end.second else legs[i].length
                    if (b - a <= 1e-9) null else SectionPiece(i, a, b, plane?.let { thickness(b - a, legs[i].azimuth, legs[i].slope, it) })
                }
                SectionLayer(bed, pieces, plane, near?.takeIf { it !== p }?.first?.name, plane?.let { pieces.sumOf { piece -> piece.thickness!! } })
            }
            val up = layers.sumOf { it.thickness ?: 0.0 } >= 0
            for (l in layers) l.thickness?.let { t -> if (abs(t) > 0.005 && (t > 0) != up) said += SectionProblem(SectionProblem.Kind.OTHER_WAY, l.bed.name, l.bed.id) }
            return MeasuredSection(legs, stations, layers, said) to said
        }
    }
}

/** The fields a section's two layers have ([org.geocrew.core.project.Templates.SECTION_LEG], SECTION_BED), as they are called there; those not there are null. */
class SectionFields(
    val section: String?, val leg: String, val azimuth: String, val slope: String, val length: String, val height: String?, val legNote: String?,
    val bedSection: String?, val bed: String, val bedLeg: String, val at: String, val rock: String?, val unit: String?, val direction: String?, val dip: String?, val bedNote: String?,
)

/** Finds [SectionFields] among the names of two layers' fields. */
fun sectionFields(legs: List<String>, beds: List<String>): SectionFields? {
    fun leg(key: String) = Templates.SECTION_LEG.column(key, legs)
    fun bed(key: String) = Templates.SECTION_BED.column(key, beds)
    return SectionFields(
        leg(Templates.SECTION), leg(Templates.NAME) ?: return null, leg(Templates.AZIMUTH) ?: return null, leg(Templates.SLOPE) ?: return null, leg(Templates.SLOPE_LENGTH) ?: return null,
        leg(Templates.START_HEIGHT), leg(Templates.DESCRIPTION),
        bed(Templates.SECTION), bed(Templates.NAME) ?: return null, bed(Templates.END_LEG) ?: return null, bed(Templates.END_AT) ?: return null, bed(Templates.ROCK), bed(Templates.UNIT),
        bed(Templates.DIP_DIRECTION), bed(Templates.DIP), bed(Templates.DESCRIPTION),
    )
}

/** Reads sections out of features as layer.features gives them. */
object Sections {
    private fun JsonObject.value(field: String?) = field?.let { (this["properties"] as? JsonObject)?.get(it) }

    /** The sections there are, by the numbers in both layers, in their order; one with no number is "". */
    fun numbers(legs: List<JsonObject>, beds: List<JsonObject>, fields: SectionFields): List<String> =
        (legs.map { Values.text(it.value(fields.section)).orEmpty() } + beds.map { Values.text(it.value(fields.bedSection)).orEmpty() }).distinct().sortedWith(NumberOrder)

    /** The features section [number] is made of: its legs and its beds. */
    fun rows(number: String, legs: List<JsonObject>, beds: List<JsonObject>, fields: SectionFields): Pair<Set<Long>, Set<Long>> =
        legs.filter { Values.text(it.value(fields.section)).orEmpty() == number }.mapNotNull(Values::id).toSet() to beds.filter { Values.text(it.value(fields.bedSection)).orEmpty() == number }.mapNotNull(Values::id).toSet()

    /** Section [number] worked out from [legs] and [beds]; null with the problems when it cannot be. */
    fun of(number: String, legs: List<JsonObject>, beds: List<JsonObject>, fields: SectionFields): Pair<MeasuredSection?, List<SectionProblem>> {
        val problems = ArrayList<SectionProblem>()
        val mine = legs.filter { Values.text(it.value(fields.section)).orEmpty() == number }.mapNotNull { f ->
            val id = Values.id(f) ?: return@mapNotNull null
            val name = legName(Values.text(f.value(fields.leg)))
            val azimuth = Values.number(f.value(fields.azimuth))
            val slope = Values.number(f.value(fields.slope)) 
            val length = Values.number(f.value(fields.length))
            if (name.isEmpty() || azimuth == null || azimuth !in 0.0..360.0 || slope == null || slope !in -90.0..90.0 || length == null || length <= 0) {
                problems += SectionProblem(SectionProblem.Kind.LEG_VALUES, name, id)
                return@mapNotNull null
            }
            SectionLeg(id, name, azimuth, slope, length, Values.number(f.value(fields.height)), Values.text(f.value(fields.legNote)))
        }.sortedWith(compareBy(NumberOrder) { it.name })
        val order = mine.withIndex().associate { it.value.name to it.index }
        val noted = beds.filter { Values.text(it.value(fields.bedSection)).orEmpty() == number }.mapNotNull { f ->
            val id = Values.id(f) ?: return@mapNotNull null
            val name = Values.text(f.value(fields.bed)).orEmpty()
            val direction = f.value(fields.direction)
            val dip = f.value(fields.dip)
            val attitude = Planes.of(Values.number(direction), Values.number(dip))
            if (attitude == null && (Values.text(direction) != null || Values.text(dip) != null)) problems += SectionProblem(SectionProblem.Kind.BED_ATTITUDE, name, id)
            // Something written that is no distance is not the leg's end.
            val at = Values.number(f.value(fields.at)) ?: if (Values.text(f.value(fields.at)) == null) null else Double.NaN
            SectionBed(id, name, legName(Values.text(f.value(fields.bedLeg))), at, Values.text(f.value(fields.rock)), Values.text(f.value(fields.unit)), attitude, Values.text(f.value(fields.bedNote)))
        }
        // As they come on the way; those of one place, or of no leg, by their numbers.
        val sorted = noted.sortedWith(compareBy<SectionBed> { order[it.leg] ?: Int.MAX_VALUE }.thenBy { it.at ?: Double.MAX_VALUE }.thenBy(NumberOrder) { it.name })
        problems += outOfTurn(sorted.filter { it.leg in order })
        return MeasuredSection.of(mine, sorted, problems)
    }

    /** The leg after the last of [legs]: 2-3 after 1-2; 0-1 when there is none, or they are not numbered so. */
    fun nextLeg(legs: List<String>): String {
        val last = legs.map(::legName).filter { it.isNotEmpty() }.maxWithOrNull(NumberOrder) ?: return "0-1"
        val end = last.substringAfterLast('-', "").toLongOrNull()?.takeIf { it < 1_000_000 } ?: return "0-1".takeIf { it !in legs } ?: ""
        return "$end-${end + 1}"
    }

    /** The bed after the highest of [beds] that is a whole number; 1 when none is. */
    fun nextBed(beds: List<String>): String = ((beds.mapNotNull { it.trim().toLongOrNull() }.maxOrNull() ?: 0) + 1).toString()

    /**
     * What to fill in for a new row of a layer with the fields [names], one
     * of a section's two layers, after [features]: the section the last one
     * is of, or [of] when given, and the number that comes next in it. Null for any other layer.
     */
    fun next(names: List<String>, features: List<JsonObject>, of: String? = null): Map<String, String>? {
        val leg = Templates.SECTION_LEG.column(Templates.NAME, names)
        val template = if (leg != null && Templates.SECTION_LEG.column(Templates.SLOPE_LENGTH, names) != null) Templates.SECTION_LEG
        else if (Templates.SECTION_BED.column(Templates.NAME, names) != null && Templates.SECTION_BED.column(Templates.END_LEG, names) != null) Templates.SECTION_BED else return null
        val name = template.column(Templates.NAME, names)!!
        val section = template.column(Templates.SECTION, names)
        val last = features.lastOrNull { of == null || section == null || Values.text(it.value(section)).orEmpty() == of }
        val number = if (section == null) "" else of ?: Values.text(last?.value(section)) ?: "P1"
        val there = features.filter { Values.text(it.value(section)).orEmpty() == number }.mapNotNull { Values.text(it.value(name)) }
        return buildMap {
            put(name, if (template === Templates.SECTION_LEG) nextLeg(there) else nextBed(there))
            if (section != null) put(section, number)
            // The bed most likely ends on the leg the last one does.
            if (template === Templates.SECTION_BED) template.column(Templates.END_LEG, names)?.let { f -> put(f, Values.text(last?.value(f)) ?: "0-1") }
        }
    }

    // The beds whose numbers go the other way than most from one to the next: numbers run up or down the way, not both.
    private fun outOfTurn(beds: List<SectionBed>): List<SectionProblem> {
        val steps = beds.zipWithNext().map { (a, b) -> if (a.name.isEmpty() || b.name.isEmpty()) 0 else Integer.signum(NumberOrder.compare(a.name, b.name)) }
        val most = if (steps.count { it > 0 } > steps.count { it < 0 }) 1 else -1
        return steps.withIndex().filter { it.value == -most }.map { (i, _) -> beds[i + 1] }.map { SectionProblem(SectionProblem.Kind.BED_OUT_OF_TURN, it.name, it.id) }
    }

    // 0-1 however its dash was typed: 0—1, 0－1, 0 ~ 1.
    private fun legName(text: String?): String = text.orEmpty().replace(DASH, "-")

    private val DASH = Regex("\\s*[-‐‑–—－~～→]+\\s*")

    /** [v] to a hundredth, with no more zeros than it needs not. */
    fun metres(v: Double): String = String.format(Locale.ROOT, "%.2f", v).let { if (it == "-0.00") "0.00" else it }
}
