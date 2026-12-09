package org.geocrew.storage

import kotlin.math.round
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The name, in [language], of the field that holds a hub line's length in metres (长度_米 or length_m), numbered when [taken] has it. */
fun hubLengthField(language: String, taken: Collection<String>): String =
    freeField(if (language == "zh") "长度_米" else "length_m", taken)

/**
 * Adds to [project] a new layer [name] of lines: from each saved point of
 * [layer] (a multipoint by its first point) to the first saved point of
 * [other] (in its order) whose [otherField] matches its [field] ([JoinIndex]),
 * such as from each sample to the station it was taken at. Each line has the
 * point's values and those of the point it goes to, each field of [other] but
 * [otherField] named with [other]'s name and _ in front (numbered when taken,
 * as [fieldJoinLayer] does), and its length in metres along the WGS84
 * ellipsoid to the centimetre, in a field named by [hubLengthField]. A point
 * with no match, or whose match has no place, gets no line. In the layer's
 * CRS, [other]'s points taken into it. Like an imported layer it is saved at
 * once and not undone. Gives the layer and how many points got no line.
 * Throws [NotPoints] when either layer holds no points, [MissingField] when
 * either lacks its field and [NothingToBuffer] when no line can be drawn.
 */
fun hubLineLayer(project: Project, layer: String, field: String, other: String, otherField: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val them = project.layers.firstOrNull { it.name == other } ?: throw IllegalArgumentException("there is no layer $other")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val otherSrs = them.srs ?: throw NoCrs("$other does not say its CRS")
    for (l in listOf(own, them)) if ("POINT" !in l.geometry?.uppercase().orEmpty()) throw NotPoints("${l.name} holds no points")
    val store = project.target(layer).store
    val otherStore = project.target(other).store
    if (store.fields.none { it.name == field }) throw MissingField("$layer has no field $field")
    if (otherStore.fields.none { it.name == otherField }) throw MissingField("$other has no field $otherField")

    val features = store.features()
    val others = otherStore.features()
    val index = JoinIndex(others.map { it.properties[otherField] })
    // The other layer's points in this layer's CRS.
    val theirs = DoubleArray(others.size * 2) { Double.NaN }
    others.forEachIndexed { i, f -> firstPosition(f.geometry)?.let { (x, y) -> theirs[2 * i] = x; theirs[2 * i + 1] = y } }
    val there = Crs.transform(otherSrs, srs, theirs)

    // Each line's two ends, here and in longitude and latitude for its length.
    val ends = DoubleArray(features.size * 4) { Double.NaN }
    features.forEachIndexed { i, f ->
        val (x, y) = firstPosition(f.geometry) ?: return@forEachIndexed
        val j = index.first(f.properties[field]) ?: return@forEachIndexed
        val (x1, y1) = there[2 * j] to there[2 * j + 1]
        if (!x.isFinite() || !y.isFinite() || !x1.isFinite() || !y1.isFinite()) return@forEachIndexed
        doubleArrayOf(x, y, x1, y1).copyInto(ends, 4 * i)
    }
    val degrees = Crs.transform(srs, Crs.LONGITUDE_LATITUDE, ends)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val joined = otherStore.fields.filter { it.type != FieldType.OTHER && it.name != otherField }
    val used = kept.toMutableSet()
    val named = joined.map { j -> freeField("${other}_${j.name}", used).also { used += it } }
    val length = hubLengthField(language, used)
    val rows = features.indices.mapNotNull { i ->
        val line = (0 until 4).map { ends[4 * i + it] }
        if (line.any { !it.isFinite() }) return@mapNotNull null
        val metres = (0 until 4).map { degrees[4 * i + it] }
            .takeIf { d -> d.all { it.isFinite() } }
            ?.let { d -> round(geodesicLength(listOf(doubleArrayOf(d[0], d[1]), doubleArrayOf(d[2], d[3]))) * 100) / 100 }
        val match = others[index.first(features[i].properties[field])!!].properties
        val geometry = buildJsonObject {
            put("type", "LineString")
            put("coordinates", JsonArray(listOf(JsonArray(listOf(JsonPrimitive(line[0]), JsonPrimitive(line[1]))), JsonArray(listOf(JsonPrimitive(line[2]), JsonPrimitive(line[3]))))))
        }
        val added: Map<String, JsonElement> = joined.indices.associate { k -> named[k] to (match[joined[k].name] ?: JsonNull) } +
            (length to (metres?.let { JsonPrimitive(it) } ?: JsonNull))
        (geometry as JsonObject?) to (features[i].properties.filterKeys { it in kept } + added)
    }
    if (rows.isEmpty()) throw NothingToBuffer("no point of $layer matches a point of $other")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        joined.forEachIndexed { i, j -> add(buildJsonObject { put("name", named[i]); put("type", j.type.name.lowercase()) }) }
        add(buildJsonObject { put("name", length); put("type", "real") })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name) to features.size - rows.size
}
