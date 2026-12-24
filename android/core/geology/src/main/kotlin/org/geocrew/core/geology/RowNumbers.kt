package org.geocrew.core.geology

import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.project.PointNumbers
import org.geocrew.core.project.Templates

/** The number a new row of samples, of a section's legs or beds, or of a borehole's beds is given by itself, after the last one given on this phone. */
object RowNumbers {
    private fun sample(names: List<String>): String? = Templates.SAMPLE.column(Templates.NAME, names)

    /** Whether a layer with the fields [names] holds rows this numbers. */
    fun knows(names: List<String>): Boolean = sample(names) != null || Sections.next(names, emptyList()) != null || Intervals.next(names, emptyList()) != null

    /**
     * The first values of a new row of a layer with the fields [names] and
     * the rows [features]; null for a layer this knows nothing of. [last] is
     * the number given last on this phone and the section or hole it is of.
     * In a layer [shared] with a team the first sample is left for the user to
     * number: going on from a teammate's last one, whom no signal reaches,
     * both would write the same number on two bags.
     */
    fun first(names: List<String>, features: List<JsonObject>, last: Pair<String, String?>?, shared: Boolean, now: () -> Instant = Instant::now): Map<String, JsonPrimitive>? {
        (Sections.next(names, features, last?.second) ?: Intervals.next(names, features, last?.second))?.let { row ->
            val depth = Templates.BORE_BED.column(Templates.FROM, names)
            return row.mapValues { (name, v) -> v.toDoubleOrNull()?.takeIf { name == depth }?.let(::JsonPrimitive) ?: JsonPrimitive(v) }
        }
        val number = sample(names) ?: return null
        return buildMap {
            if (!shared || last != null) {
                val there = features.map { Values.text((it["properties"] as? JsonObject)?.get(number)) }
                put(number, JsonPrimitive(PointNumbers.following(there + listOfNotNull(last?.first), if (number == Templates.SAMPLE.fields.first().name("zh")) "YP" else "S")))
            }
            Templates.SAMPLE.column(Templates.SAMPLED, names)?.let { put(it, JsonPrimitive(now().truncatedTo(ChronoUnit.SECONDS).toString())) }
        }
    }

    /** The number in [values], a row of a layer with the fields [names] as it is saved, and the section or hole it is of, to go on from; null for one of another kind, or without a number. */
    fun given(names: List<String>, values: JsonObject): Pair<String, String?>? {
        val t = listOf(Templates.SECTION_LEG to Templates.SLOPE_LENGTH, Templates.SECTION_BED to Templates.END_LEG, Templates.BORE_BED to Templates.TO).firstOrNull { (t, key) -> t.column(key, names) != null }?.first
        val number = Values.text(values[(if (t == null) sample(names) else t.column(Templates.NAME, names)) ?: return null]) ?: return null
        return number to t?.let { it.column(if (it === Templates.BORE_BED) Templates.HOLE else Templates.SECTION, names) }?.let { Values.text(values[it]) }
    }
}
