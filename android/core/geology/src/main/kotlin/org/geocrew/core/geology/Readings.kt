package org.geocrew.core.geology

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.Planes

/** Features' values as figures read them. */
object Values {
    /** [v] as a number: a number field's, or text that is a plain number, also with the sign of degrees after it (120°); null for anything else. */
    fun number(v: JsonElement?): Double? {
        val p = v as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return if (p.isString) Numbers.double(p.content.trim().removeSuffix("°").removeSuffix("º").removeSuffix("度")) else p.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** [v] as text; null for none and for blank. */
    fun text(v: JsonElement?): String? = (v as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /** The features of [collection], a layer as layer.features gives it, each by its fid with its values; only those of [only] when given. */
    fun features(collection: JsonObject?, only: Set<Long>? = null): List<JsonObject> =
        (collection?.get("features") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { only == null || id(it) in only }

    fun id(feature: JsonObject): Long? = (feature["id"] as? JsonPrimitive)?.longOrNull
}

/**
 * One measured direction: a plane or a line, the feature it is of ([id]) and
 * the [group] it goes in (null for none).
 */
class Reading(val id: Long, val plane: Planes.Plane?, val line: Planes.Line?, val group: String?) {
    /** The direction it stands at on a net: a plane's pole, a line itself. */
    val direction: DoubleArray = if (plane != null) Planes.pole(plane) else Stereonet.line(line!!.trend, line.plunge)
}

/** The fields planes are read from: [direction] the way they dip or, with [strike], their strike with the dip to its right, and [angle] their dip. Lines: their trend and plunge. */
class AngleFields(val direction: String, val angle: String, val strike: Boolean = false)

/** The [items] read, and how many features gave none: [blank] with nothing filled in, [wrong] with something that is no direction. */
class Readings(val items: List<Reading>, val blank: Int, val wrong: Int) {
    companion object {
        /**
         * The planes and lines of [features], by the fields [planes] and
         * [lines] (either may be missing), in the groups of field [by]. A
         * dip or plunge is 0 to 90 and a direction 0 to 360; a level plane
         * and an upright line need none. A feature with neither counts once.
         */
        fun of(features: List<JsonObject>, planes: AngleFields?, lines: AngleFields?, by: String? = null): Readings {
            val items = ArrayList<Reading>(features.size)
            var blank = 0
            var wrong = 0
            for (f in features) {
                val id = Values.id(f) ?: continue
                val values = f["properties"] as? JsonObject ?: JsonObject(emptyMap())
                val group = by?.let { Values.text(values[it]) }
                var found = false
                var filled = false
                if (planes != null) {
                    val angle = Values.number(values[planes.angle])
                    val direction = Values.number(values[planes.direction])?.let { if (planes.strike && it in 0.0..360.0) (it + 90) % 360 else it }
                    Planes.of(direction, angle)?.let { items += Reading(id, it, null, group); found = true }
                    filled = Values.text(values[planes.angle]) != null || Values.text(values[planes.direction]) != null
                }
                if (lines != null) {
                    lineOf(Values.number(values[lines.direction]), Values.number(values[lines.angle]))?.let { items += Reading(id, null, it, group); found = true }
                    filled = filled || Values.text(values[lines.angle]) != null || Values.text(values[lines.direction]) != null
                }
                if (!found) if (filled) wrong++ else blank++
            }
            return Readings(items, blank, wrong)
        }

        /** The line plunging [plunge] toward [trend]; an upright one needs no trend. Null when they make none. */
        fun lineOf(trend: Double?, plunge: Double?): Planes.Line? {
            if (plunge == null || !(plunge >= 0 && plunge <= 90)) return null
            if (trend == null) return if (plunge == 90.0) Planes.Line(0.0, 90.0) else null
            return if (trend >= 0 && trend <= 360) Planes.Line(trend % 360, plunge) else null
        }
    }
}

/** The groups a figure tells apart, by the values of a field. */
object Groups {
    /** How many a figure gives a colour of their own. */
    const val MOST = 8

    /**
     * [keys] (one an item, null for no value) in the order figures show them:
     * every value while there are no more than [MOST], by name (numbers by
     * size), else the commonest [MOST] of them, the rest together as others.
     */
    fun of(keys: List<String?>): List<String> {
        val counts = LinkedHashMap<String, Int>()
        for (k in keys) if (k != null) counts[k] = (counts[k] ?: 0) + 1
        val kept = if (counts.size <= MOST) counts.keys.toList() else counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(MOST).map { it.key }
        val numbers = kept.associateWith { Numbers.double(it) }
        return if (numbers.values.all { it != null }) kept.sortedBy { numbers[it] } else kept.sorted()
    }
}
