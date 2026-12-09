package org.geocrew.storage

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The Fisher mean of planes: the plane whose pole is the mean of their poles,
 * as its [dipDirection] and [dip] in degrees, with Fisher's precision [k] (null
 * when all the planes are the same) and the half-angle [alpha95] in degrees of
 * the cone the true mean lies in at 95% (null for one plane, or planes too
 * scattered for one).
 */
data class FisherMean(val dipDirection: Double, val dip: Double, val k: Double?, val alpha95: Double?)

/**
 * The [FisherMean] of [planes] ((dip direction, dip) in degrees, each dip 0 to
 * 90 and dip direction 0 to 360), each counted by its pole in the lower
 * hemisphere. Null for none, or poles that cancel out.
 */
fun fisherMean(planes: List<Pair<Double, Double>>): FisherMean? {
    if (planes.isEmpty()) return null
    var north = 0.0
    var east = 0.0
    var down = 0.0
    for ((direction, dip) in planes) {
        val trend = Math.toRadians(direction + 180)
        val plunge = Math.toRadians(90 - dip)
        north += cos(plunge) * cos(trend)
        east += cos(plunge) * sin(trend)
        down += sin(plunge)
    }
    val r = sqrt(north * north + east * east + down * down)
    if (r < 1e-9) return null
    val n = planes.size.toDouble()
    val plunge = Math.toDegrees(asin((down / r).coerceIn(-1.0, 1.0)))
    val trend = (Math.toDegrees(atan2(east, north)) + 360) % 360
    val same = n - r < 1e-9
    val k = if (same || n < 2) null else (n - 1) / (n - r)
    val alpha = when {
        n < 2 -> null
        same -> 0.0
        else -> (1 - (n - r) / r * (20.0.pow(1 / (n - 1)) - 1)).takeIf { it >= -1 }?.let { Math.toDegrees(acos(it.coerceAtMost(1.0))) }
    }
    val direction = ((trend + 180) % 360).let { if (it > 360 - 1e-9) 0.0 else it }
    return FisherMean(direction, 90 - plunge, k, alpha)
}

/** The names, in [language], of the fields of an attitude mean; numbered against [by] and each other. */
fun attitudeMeanFields(language: String, by: String?): List<String> =
    freeFields(if (language == "zh") listOf("产状数", "平均倾向", "平均倾角", "集中度_k", "α95") else listOf("attitudes", "mean_dip_direction", "mean_dip", "fisher_k", "alpha95"), by)

/** [names] numbered against [by] and each other. */
internal fun freeFields(names: List<String>, by: String?): List<String> {
    val used = listOfNotNull(by).toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/** [v] to a tenth, or null. */
internal fun tenthOf(v: Double?): JsonElement = v?.let { JsonPrimitive(round(it * 10) / 10) } ?: JsonNull

/**
 * Adds to [project] a new layer [name] of points: the [fisherMean] of the
 * planes of fields [dipDirection] and [dip] (numbers, or text that reads as
 * one) of the saved features of [layer], of all of them, or of those of each
 * value of field [by] (those with no value one more), placed at the mean of
 * their centres ([centreOf]) in metres in a projection centred on the layer,
 * with the value of [by], the number of planes, the mean dip direction and dip,
 * k and alpha95 (to a tenth) in fields named in [language], in the layer's
 * CRS. Features with no position, no value, a dip outside 0 to 90 or a dip
 * direction outside 0 to 360 are left out. Like an imported layer it is saved
 * at once and not undone. Gives the layer and how many features were left
 * out. Throws [MissingField] when the layer lacks a field, and
 * [NothingToBuffer] when no feature is left.
 */
fun attitudeMeanLayer(project: Project, layer: String, dipDirection: String, dip: String, by: String?, name: String, language: String): Pair<Project.Layer, Int> {
    val named = attitudeMeanFields(language, by)
    return attitudeGroupLayer(project, layer, dipDirection, dip, by, name, named.first(), named.drop(1)) { planes ->
        val mean = fisherMean(planes)
        listOf(tenthOf(mean?.dipDirection), tenthOf(mean?.dip), tenthOf(mean?.k), tenthOf(mean?.alpha95))
    }
}

/**
 * Adds to [project] a new layer [name] of points, one for all the planes of
 * fields [dipDirection] and [dip] of the saved features of [layer] or for
 * those of each value of field [by] (those with no value one more), at the
 * mean of their centres in metres in a projection centred on the layer, with
 * the value of [by], the number of planes in field [count] and what
 * [summarise] makes of the planes ((dip direction, dip)) in the real fields
 * [fields], in the layer's CRS. Features with no position, no value, a dip
 * outside 0 to 90 or a dip direction outside 0 to 360 are left out. Saved at
 * once and not undone. Gives the layer and how many features were left out.
 * Throws [MissingField] when the layer lacks a field, and [NothingToBuffer]
 * when no feature is left.
 */
internal fun attitudeGroupLayer(
    project: Project,
    layer: String,
    dipDirection: String,
    dip: String,
    by: String?,
    name: String,
    count: String,
    fields: List<String>,
    summarise: (List<Pair<Double, Double>>) -> List<JsonElement>,
): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    for (f in listOfNotNull(dipDirection, dip, by)) if (store.fields.none { it.name == f }) throw MissingField("$layer has no field $f")
    val group = by?.let { b -> store.fields.single { it.name == b } }
    require(group?.type != FieldType.OTHER) { "$by is not a field GeoCrew can edit" }
    val all = store.features()
    val usable = all.mapNotNull { f ->
        val d = numberOf(f.properties[dipDirection]) ?: return@mapNotNull null
        val a = numberOf(f.properties[dip]) ?: return@mapNotNull null
        if (d !in 0.0..360.0 || a !in 0.0..90.0 || centreOf(f.geometry) == null) null else Triple(f, d, a)
    }
    if (usable.isEmpty()) throw NothingToBuffer("no feature of $layer has a position and a usable attitude")
    val (longitude, latitude) = middleOf(Crs.transform(usable.map { it.first.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("no feature of $layer has a position")
    val metric = localMetres(longitude, latitude)
    val centres = Crs.transform(usable.map { it.first.geometry }, srs, metric).map { centreOf(it) }
    val placed = usable.indices.filter { centres[it] != null }
    if (placed.isEmpty()) throw NothingToBuffer("no feature of $layer has a position")
    val groups = placed.groupBy { i -> by?.let { splitKey(usable[i].first.properties[it]) } }.values.toList()
    val points: List<JsonObject?> = groups.map { members ->
        val m = meanCentre(members.map { centres[it]!! })!!
        buildJsonObject {
            put("type", "Point")
            put("coordinates", buildJsonArray { add(JsonPrimitive(m[0])); add(JsonPrimitive(m[1])) })
        }
    }
    val back = Crs.transform(points, metric, srs)
    val rows = groups.indices.filter { back[it] != null }.map { g ->
        val members = groups[g]
        val made = summarise(members.map { usable[it].second to usable[it].third })
        back[g] to buildMap<String, JsonElement> {
            if (by != null) put(by, usable[members.first()].first.properties[by] ?: JsonNull)
            put(count, JsonPrimitive(members.size))
            fields.forEachIndexed { k, f -> put(f, made[k]) }
        }
    }
    val described = buildJsonArray {
        if (group != null) add(buildJsonObject { put("name", group.name); put("type", group.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
        for (n in fields) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name) to (all.size - placed.size)
}
