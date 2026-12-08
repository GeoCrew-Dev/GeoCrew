package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** A layer whose saved lines and areas are all valid: there is no problem to mark. */
class AllValid(message: String) : Exception(message)

/**
 * GDAL's pipeline that finds where the geometries of [layer] of [source] are
 * not valid (GDAL's check-geometry), with [fields] of the layer kept, into
 * layer [out] of [made]: a point at each problem and its reason in field "error".
 */
fun checkArgs(source: File, layer: String, fields: List<String>, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--oo", "LIST_ALL_TABLES=NO", "--input-layer", layer, source.path,
    "!", "check-geometry", *fields.flatMap { listOf("--include-field", it) }.toTypedArray(),
    "!", "set-geom-type", "--layer-only", "--geometry-type", "POINT",
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/**
 * The reason GEOS gives for a geometry that is not valid, in [language] ("zh"
 * or "en"): GEOS's own words in English, or their Chinese for "zh". A reason
 * GeoCrew does not know stays as GEOS gave it.
 */
fun checkReason(reason: String, language: String): String {
    if (language != "zh") return reason
    val r = reason.trim()
    REASONS_ZH[r.lowercase()]?.let { return it }
    // A geometry GEOS could not even read, with GEOS's own message.
    return when {
        r.startsWith("Points of LinearRing do not form a closed linestring") -> "环未闭合"
        r.startsWith("Invalid number of points in LinearRing") -> "环的点数不够"
        r.startsWith("point array must contain 0 or >1 elements") -> "线的点数不够"
        else -> reason
    }
}

private val REASONS_ZH = mapOf(
    "self-intersection" to "自相交",
    "ring self-intersection" to "环自相交",
    "hole lies outside shell" to "洞在外环之外",
    "holes are nested" to "洞相互嵌套",
    "interior is disconnected" to "内部不连通",
    "nested shells" to "外环相互嵌套",
    "duplicate rings" to "环重复",
    "too few distinct points in geometry component" to "部件的不同点太少",
    "invalid coordinate" to "坐标无效",
    "ring is not closed" to "环未闭合",
    "repeated point" to "点重复",
    "topology validation error" to "拓扑错误",
)

/** The name, in [language], of the field that holds each problem's reason: not one of [taken], in any case. */
fun reasonField(language: String, taken: Collection<String>): String {
    val base = if (language == "zh") "问题" else "problem"
    val lower = taken.map { it.lowercase() }.toSet()
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base$it" }.first { it.lowercase() !in lower }
}

/**
 * Adds to [project] a new layer [name] of points: one where each saved line
 * or area of [layer] is not valid (crossing itself, a ring not closed, ...),
 * with the feature's values and the reason in a field named in [language]
 * (问题 or problem), in the layer's CRS. Like an imported layer it is saved
 * at once and not undone. Refused for a layer of points, which are always
 * valid, and when every line or area is valid.
 */
fun checkLayer(project: Project, layer: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val target = project.target(layer)
    if (target.store.features().none { it.geometry != null }) throw NothingToBuffer("$layer has no feature with a position")
    // GDAL's own reason field is "error": a field of the layer by that name stays behind.
    val fields = target.store.fields.map { it.name }.filter { !it.equals("error", ignoreCase = true) }
    val reason = reasonField(language, fields)
    val made = File.createTempFile("geocrew-check", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(checkArgs(project.file, layer, fields, made, "made"))
        if (!made.exists()) throw AllValid("every line and area of $layer is valid")
        return VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            val count = runCatching { Json.parseToJsonElement(ds.features("made")).jsonArray.size }.getOrDefault(0)
            if (count == 0) throw AllValid("every line and area of $layer is valid")
            project.importLayer(ds, "made", project.freeLayerName(name), renamed = mapOf("error" to reason)) { field, value ->
                if (field == reason) (value as? JsonPrimitive)?.contentOrNull?.let { JsonPrimitive(checkReason(it, language)) } ?: value else value
            }
        }
    } finally {
        made.delete()
    }
}
