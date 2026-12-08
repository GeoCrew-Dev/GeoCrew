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

/** The widest gap between areas that checking a coverage looks for, in metres. */
const val MAX_GAP_METRES = 1_000.0

/**
 * The step that checks a layer of areas as a coverage (GDAL's check-coverage):
 * the edges where areas overlap or do not meet exactly, and of gaps narrower
 * than [gap] metres, as lines.
 */
fun coverageStep(gap: Double): Array<String> = arrayOf("check-coverage", "--maximum-gap-width", metresArg(gap))

/**
 * Adds to [project] a new layer [name] of lines: where the saved areas of
 * [layer], taken as areas meant to fit together without gaps or overlaps (a
 * geological map, plots), overlap, have edges that nearly but not exactly
 * meet, or leave a gap narrower than [gap] metres (0: gaps are not looked
 * for). Measured in a projection in metres centred on the layer, in the
 * layer's CRS. Like an imported layer it is saved at once and not undone.
 * Refused for a layer that holds no areas, and when nothing is wrong.
 */
fun checkCoverage(project: Project, layer: String, gap: Double, name: String): Project.Layer {
    require(gap >= 0 && gap <= MAX_GAP_METRES) { "the gap is from 0 to ${MAX_GAP_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    val geometries = project.target(layer).store.features().map { it.geometry }
    val (longitude, latitude) = middleOf(Crs.transform(geometries, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no feature with a position")
    val made = File.createTempFile("geocrew-coverage", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(inMetresArgs(project.file, layer, localMetres(longitude, latitude), coverageStep(gap), srs, made, "made"))
        if (!made.exists()) throw AllValid("the areas of $layer fit together")
        return VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            val count = runCatching { Json.parseToJsonElement(ds.features("made")).jsonArray.size }.getOrDefault(0)
            if (count == 0) throw AllValid("the areas of $layer fit together")
            project.importLayer(ds, "made", project.freeLayerName(name))
        }
    } finally {
        made.delete()
    }
}

/**
 * The step that cleans a layer of areas as a coverage (GDAL's clean-coverage):
 * each overlap given to the area it shares the longest border with, and gaps
 * narrower than [gap] metres to a neighbouring area, the edges noded so that
 * neighbours share them exactly.
 */
fun cleanStep(gap: Double): Array<String> = arrayOf("clean-coverage", "--maximum-gap-width", metresArg(gap))

/**
 * Adds to [project] a new layer [name]: the saved areas of [layer] made to fit
 * together (as [checkCoverage] finds them wrong): an overlap goes to the area
 * it shares the longest border with, a gap enclosed by the areas and narrower
 * than [gap] metres (0: none) to a neighbour, and edges that nearly meet are
 * made to. With their values, in the layer's CRS, measured in a projection in
 * metres centred on the layer. Like an imported layer it is saved at once and
 * not undone. Refused for a layer that holds no areas.
 */
fun cleanCoverage(project: Project, layer: String, gap: Double, name: String): Project.Layer {
    require(gap >= 0 && gap <= MAX_GAP_METRES) { "the gap is from 0 to ${MAX_GAP_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    return inMetres(project, layer, name, cleanStep(gap))
}
