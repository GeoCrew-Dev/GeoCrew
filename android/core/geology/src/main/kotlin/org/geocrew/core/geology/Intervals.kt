package org.geocrew.core.geology

import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Templates

/**
 * The fields a table of depths is read by: [from] and [to] in metres down
 * from the top, one of the two enough ([from] null: each bed begins where the
 * one before ends; [to] null: each ends where the next begins), [hole] says
 * which borehole, pit or profile a row is of, and the rest what it holds.
 */
class IntervalFields(val from: String?, val to: String?, val hole: String? = null, val name: String? = null, val rock: String? = null, val unit: String? = null, val text: String? = null) {
    init {
        require(from != null || to != null) { "a depth is needed" }
    }

    companion object {
        // A field's name without its unit: 层底埋深(m), 起始深度/m, FROM_M.
        private fun plain(name: String): String = name.trim().lowercase().substringBefore('（').substringBefore('(').replace('_', ' ').trim().replace(Regex("[/ ](m|米)$"), "").replace(Regex("(?<=[\\u4e00-\\u9fff])(m|米)$"), "").trim()

        private fun find(fields: List<String>, vararg words: String): String? = words.firstNotNullOfOrNull { w -> fields.firstOrNull { plain(it) == w } }

        /** Those plain by their names among [fields]; null when no depth is: nothing is guessed. */
        fun of(fields: List<String>): IntervalFields? {
            val from = find(fields, "起始深度", "起深", "起始孔深", "层顶深度", "层顶埋深", "顶深", "顶板深度", "顶板埋深", "深度自", "深度从", "从", "自", "from", "depth from", "from depth", "top", "top depth")
            val to = find(fields, "终止深度", "止深", "终止孔深", "层底深度", "层底埋深", "底深", "底板深度", "底板埋深", "深度至", "深度到", "到", "至", "to", "depth to", "to depth", "bottom", "base", "bottom depth", "base depth")
            if (from == null && to == null) return null
            return of(fields, from, to)
        }

        /** With the depths in [from] and [to], and the others as far as they are plain by their names among [fields]. */
        fun of(fields: List<String>, from: String?, to: String?): IntervalFields =
            IntervalFields(
                from, to, find(fields, "孔号", "钻孔编号", "钻孔号", "勘探点编号", "剖面号", "井号", "hole", "hole id", "holeid", "borehole", "bhid", "well"), find(fields, "层号", "层序", "地层编号", "bed", "layer", "bed no", "no", "no."),
                find(fields, "岩性", "岩土名称", "岩性名称", "岩石名称", "土层名称", "rock", "lithology", "lith", "soil"), find(fields, "地层", "地层代号", "时代", "年代成因", "地层时代", "unit", "formation", "age"),
                find(fields, "描述", "岩性描述", "岩土描述", "地质描述", "备注", "description", "remarks", "notes"),
            )
    }
}

/** What is odd about a row of depths; [name] is the bed's, [id] its feature, [value] how many metres. */
class IntervalProblem(val kind: Kind, val name: String, val id: Long, val value: Double = 0.0) {
    enum class Kind {
        /** No depth, or something that is no number: left out. */
        NO_DEPTH,
        /** The last of a hole told by tops alone: how deep it goes nobody said, so it is left out. */
        OPEN,
        /** It ends where it begins, or above: left out. */
        UPSIDE_DOWN,
        /** [value] metres of it lie in the bed above: drawn from where that one ends, or left out when nothing of it is left. */
        OVERLAP,
        /** [value] metres between it and the bed above belong to none: left blank. */
        GAP,
        /** Its rock is not filled in, or has no pattern: it is drawn blank. */
        NO_PATTERN,
    }
}

/** Reads the beds of boreholes, pits and profiles out of tables of depths, as layer.features gives them. */
object Intervals {
    private fun JsonObject.value(field: String?) = field?.let { (this["properties"] as? JsonObject)?.get(it) }

    // Depths nearer than this are the same: a centimetre read two ways.
    private const val SAME = 0.005

    /** The holes there are, by their numbers; one without is "". */
    fun holes(rows: List<JsonObject>, fields: IntervalFields): List<String> = rows.map { Values.text(it.value(fields.hole)).orEmpty() }.distinct().sortedWith(NumberOrder)

    /** The rows of each hole, in the order of their numbers; those without one under "". */
    fun byHole(rows: List<JsonObject>, fields: IntervalFields): Map<String, List<JsonObject>> = rows.groupBy { Values.text(it.value(fields.hole)).orEmpty() }.toSortedMap(NumberOrder)

    /**
     * What to fill in for a new row of a layer of boreholes' beds
     * ([Templates.BORE_BED]) with the fields [names], after [features]. Null
     * for any other layer: what goes into its fields is not known.
     */
    fun next(names: List<String>, features: List<JsonObject>, hole: String? = null): Map<String, String>? {
        val t = Templates.BORE_BED
        if (listOf(Templates.NAME, Templates.HOLE, Templates.FROM, Templates.TO).any { t.column(it, names) == null }) return null
        return next(features, IntervalFields.of(names)!!, hole)
    }

    /** The bed after those of [hole] among [rows], or after those of the hole the last row is of: where the deepest one ends, with the number that comes next. */
    fun next(rows: List<JsonObject>, fields: IntervalFields, hole: String? = null): Map<String, String> {
        val of = hole ?: if (rows.isEmpty()) "ZK1" else Values.text(rows.last().value(fields.hole)).orEmpty()
        val there = rows.filter { Values.text(it.value(fields.hole)).orEmpty() == of }
        val deep = there.mapNotNull { Values.number(it.value(fields.to ?: fields.from)) }.maxOrNull() ?: 0.0
        return buildMap {
            fields.hole?.let { put(it, of) }
            fields.name?.let { put(it, Sections.nextBed(there.mapNotNull { r -> Values.text(r.value(it)) })) }
            // With the depths of tops alone, where the last bed ends is what this one says.
            if (fields.from != null && fields.to != null) put(fields.from, ColumnFigure.plain(deep))
        }
    }

    /** The beds of hole [hole] from the top down, none over another, and what was odd about them. */
    fun of(hole: String, rows: List<JsonObject>, fields: IntervalFields): Pair<List<ColumnBed>, List<IntervalProblem>> {
        class Row(val id: Long, val name: String, val from: Double?, val to: Double?, val f: JsonObject)
        val problems = ArrayList<IntervalProblem>()
        val read = rows.filter { Values.text(it.value(fields.hole)).orEmpty() == hole }.mapNotNull { f ->
            val id = Values.id(f) ?: return@mapNotNull null
            val name = Values.text(f.value(fields.name)).orEmpty()
            val from = Values.number(f.value(fields.from))
            val to = Values.number(f.value(fields.to))
            if ((fields.from != null && from == null) || (fields.to != null && to == null) || (from ?: 0.0) < 0 || (to ?: 0.0) < 0) {
                problems += IntervalProblem(IntervalProblem.Kind.NO_DEPTH, name, id)
                return@mapNotNull null
            }
            Row(id, name, from, to, f)
        }.sortedWith(compareBy({ it.from ?: it.to }, { it.to }))
        val beds = ArrayList<ColumnBed>()
        read.forEachIndexed { i, r ->
            val above = beds.lastOrNull()?.bottom
            var from = r.from ?: above ?: 0.0
            // With depths of tops alone, how deep the last bed goes is not known.
            val to = r.to ?: read.getOrNull(i + 1)?.from
            if (to == null) {
                problems += IntervalProblem(IntervalProblem.Kind.OPEN, r.name, r.id)
                return@forEachIndexed
            }
            if (to - from < SAME) {
                problems += IntervalProblem(IntervalProblem.Kind.UPSIDE_DOWN, r.name, r.id)
                return@forEachIndexed
            }
            if (above != null && from < above - SAME) {
                problems += IntervalProblem(IntervalProblem.Kind.OVERLAP, r.name, r.id, minOf(above, to) - from)
                if (to - above < SAME) return@forEachIndexed
                from = above
            } else if (above != null && from > above + SAME) {
                problems += IntervalProblem(IntervalProblem.Kind.GAP, r.name, r.id, from - above)
            } else if (above != null) {
                from = above
            }
            val rock = Values.text(r.f.value(fields.rock))
            if (fields.rock != null && RockPatterns.of(rock) == null) problems += IntervalProblem(IntervalProblem.Kind.NO_PATTERN, r.name, r.id)
            beds += ColumnBed(r.id, r.name.ifEmpty { "${beds.size + 1}" }, from, to, rock, Values.text(r.f.value(fields.unit)), Values.text(r.f.value(fields.text)))
        }
        return beds to problems
    }
}
