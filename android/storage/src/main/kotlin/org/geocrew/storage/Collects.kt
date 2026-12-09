package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The kinds of geometry a feature's parts can be gathered into. */
enum class PartKind(val single: String, val multi: String, val ogc: String) {
    POINT("Point", "MultiPoint", "MULTIPOINT"),
    LINE("LineString", "MultiLineString", "MULTILINESTRING"),
    AREA("Polygon", "MultiPolygon", "MULTIPOLYGON"),
}

/**
 * The parts of [geometry] (GeoJSON), each as the coordinates of one point,
 * line or area, with their kind; a collection's members' in turn. None for no
 * geometry.
 */
fun partsWithKind(geometry: JsonObject?): List<Pair<PartKind, JsonElement>> {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
    if (type == "GeometryCollection") {
        return (geometry["geometries"] as? JsonArray).orEmpty().flatMap { partsWithKind(it as? JsonObject) }
    }
    val coordinates = geometry["coordinates"] ?: return emptyList()
    for (kind in PartKind.entries) {
        if (type == kind.single) return listOf(kind to coordinates)
        if (type == kind.multi) return (coordinates as? JsonArray).orEmpty().map { kind to it }
    }
    return emptyList()
}

/**
 * Adds to [project] a new layer [name] of multipart features: the parts of
 * the saved features of [layer], of all of them in one, or of those of each
 * value of field [by] (those with no value one more), in the order they were
 * added, with the value of [by] and the number of features in a field named
 * in [language] (要素数 for zh, features for en; numbered when [by] has that
 * name), in the layer's CRS. The parts are put together as they are, not
 * joined: areas that overlap stay overlapping. Features with no geometry are
 * left out. Like an imported layer it is saved at once and not undone.
 * Throws [NothingToBuffer] when no feature has a geometry and [NotSameKind]
 * when the parts are not all points, all lines or all areas.
 */
fun collectLayer(project: Project, layer: String, by: String?, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val group = by?.let { b -> store.fields.singleOrNull { it.name == b } ?: throw IllegalArgumentException("$layer has no field $b") }
    require(group?.type != FieldType.OTHER) { "$by is not a field GeoCrew can edit" }
    val count = freeField(if (language == "zh") "要素数" else "features", listOfNotNull(by))
    val located = store.features().map { it to partsWithKind(it.geometry) }.filter { it.second.isNotEmpty() }
    if (located.isEmpty()) throw NothingToBuffer("$layer has no saved feature with a position")
    val kinds = located.flatMap { (_, parts) -> parts.map { it.first } }.toSet()
    val kind = kinds.singleOrNull() ?: throw NotSameKind("the parts of $layer are of more than one kind")
    val rows = located.groupBy { (f, _) -> by?.let { splitKey(f.properties[it]) } }.values.map { members ->
        val geometry = buildJsonObject {
            put("type", kind.multi)
            put("coordinates", JsonArray(members.flatMap { (_, parts) -> parts.map { it.second } }))
        }
        val values = buildMap<String, JsonElement> {
            if (by != null) put(by, members.first().first.properties[by] ?: JsonNull)
            put(count, JsonPrimitive(members.size))
        }
        geometry to values
    }
    val described = buildJsonArray {
        if (group != null) add(buildJsonObject { put("name", group.name); put("type", group.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
    }.toString()
    return importRows(project, kind.ogc, srs, described, rows, name)
}
