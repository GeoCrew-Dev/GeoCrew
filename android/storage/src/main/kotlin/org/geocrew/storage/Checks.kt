package org.geocrew.storage

import java.io.File
import java.util.Locale
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.VectorDataset

/** A failure: every checked line and area of a layer is valid, so there is no problem to mark. */
class AllValid(message: String) : Exception(message)

/** GDAL's own field for a problem's reason: a field of the layer by that name is not copied to the problems. */
private const val GDAL_ERROR = "error"

/**
 * GDAL's pipeline that finds where the geometries of layer [WORK_LAYER] of
 * [source] are not valid (GDAL's check-geometry), with [fields] kept, into
 * layer [out] of [made]: a point at each problem and its reason in field "error".
 */
fun checkArgs(source: File, fields: List<String>, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--input-layer", WORK_LAYER, source.path,
    "!", "check-geometry", *fields.flatMap { listOf("--include-field", it) }.toTypedArray(),
    "!", "set-geom-type", "--layer-only", "--geometry-type", "POINT",
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/** GDAL's pipeline that makes the geometries of layer [WORK_LAYER] of [source] valid (GDAL's make-valid) into layer [out] of [made]. */
fun makeValidArgs(source: File, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--input-layer", WORK_LAYER, source.path,
    "!", "make-valid",
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/**
 * The reason GEOS gives for a geometry that is not valid, in Chinese when
 * [chinese], in GEOS's own English otherwise. A reason GeoCrew does not know
 * stays as GEOS gave it.
 */
fun checkReason(reason: String, chinese: Boolean): String {
    if (!chinese) return reason
    val r = reason.trim()
    REASONS_ZH[r.lowercase()]?.let { return it }
    // A geometry GEOS could not even read, with GEOS's own message after these words.
    return when {
        r.startsWith("Points of LinearRing do not form a closed linestring", ignoreCase = true) -> "环没有闭合"
        r.startsWith("Invalid number of points in LinearRing", ignoreCase = true) -> "环的点不够"
        r.startsWith("point array must contain 0 or >1 elements", ignoreCase = true) -> "线的点不够"
        else -> reason
    }
}

private val REASONS_ZH = mapOf(
    "self-intersection" to "自己和自己相交",
    "ring self-intersection" to "边界自己相交",
    "hole lies outside shell" to "洞在面的外面",
    "holes are nested" to "洞套着洞",
    "interior is disconnected" to "面被洞隔成了几块",
    "nested shells" to "面套着面",
    "duplicate rings" to "边界重复",
    "too few distinct points in geometry component" to "不同的点太少",
    "invalid coordinate" to "坐标不对",
    "ring is not closed" to "环没有闭合",
    "repeated point" to "点重复",
    "topology validation error" to "形状有问题",
)

/** Whether the phone's language is Chinese: a check writes its reasons in it. */
internal fun chinese(): Boolean = Locale.getDefault().language == "zh"

/**
 * The saved features of [layer] that have a geometry, refused ([NotLines])
 * for a layer of points, which are always valid. A geometry that is there but
 * empty or short of points is kept: that is what a check is for.
 */
private fun linesAndAreas(project: Project, layer: String): Triple<Project.Layer, List<Feature>, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds points")
    own.srs ?: throw NoCrs("$layer does not say its CRS")
    val features = savedFeatures(project, layer)
    val kept = features.filter { it.geometry != null }
    if (kept.isEmpty()) throw NothingToMeasure("$layer has no feature with a geometry")
    return Triple(own, kept, features.size - kept.size)
}

/**
 * Adds to [project] a new layer [name] of points: one where each saved line
 * or area of [layer] is not valid (crossing itself, a ring not closed, a
 * hole outside its area ...), with the feature's values and the reason, in
 * the phone's language, in a field 问题 or problem (numbered when the layer
 * has one), in the layer's CRS. Features with no geometry are not checked
 * and are counted. Refused ([NotLines]) for a layer of points and
 * ([AllValid]) when every checked line and area is valid.
 */
fun checkGeometryLayer(project: Project, layer: String, name: String): Made {
    val (own, kept, leftOut) = linesAndAreas(project, layer)
    val store = project.target(layer).store
    val fields = store.fields.filter { it.type != FieldType.OTHER && !it.name.equals(GDAL_ERROR, ignoreCase = true) }
    val zh = chinese()
    val reason = Shapes.freeName(if (zh) "问题" else "problem", fields.map { it.name })
    val work = File.createTempFile("geocrew-work", ".gpkg").also { it.delete() }
    val made = File.createTempFile("geocrew-check", ".gpkg").also { it.delete() }
    try {
        copyOut(project, own, kept.map { it.geometry to it.properties }, work)
        gdal(checkArgs(work, fields.map { it.name }, made, "made"))
        val problems = if (!made.exists()) emptyList() else VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            Json.decodeFromString(ListSerializer(Feature.serializer()), ds.features("made"))
        }
        if (problems.isEmpty()) throw AllValid("every line and area of $layer is valid")
        val names = fields.map { it.name }.toSet()
        val rows = problems.map { p ->
            val why = (p.properties[GDAL_ERROR] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val values: Map<String, JsonElement> = p.properties.filterKeys { it in names } + (reason to JsonPrimitive(checkReason(why, zh)))
            p.geometry to values
        }
        val added = importRows(project, "POINT", own.srs!!, fields + Field(reason, FieldType.STRING), rows, name)
        return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
    } finally {
        work.delete()
        made.delete()
    }
}

/**
 * Adds to [project] a new layer [name]: the saved lines and areas of [layer]
 * made valid (GDAL's make-valid: an area crossing itself becomes the areas
 * it bounds, a repeated vertex goes), valid ones as they are, with their
 * values, in the layer's CRS. Features with no geometry are left out and
 * counted, and so is an area with no width or a line of one spot, which has
 * nothing to be made of (why: no_size). Refused ([NotLines]) for a layer of
 * points, and when all of it is of no size.
 */
fun repairGeometryLayer(project: Project, layer: String, name: String): Made {
    val (own, kept, leftOut) = linesAndAreas(project, layer)
    val work = File.createTempFile("geocrew-work", ".gpkg").also { it.delete() }
    val made = File.createTempFile("geocrew-valid", ".gpkg").also { it.delete() }
    try {
        copyOut(project, own, kept.map { it.geometry to it.properties }, work)
        gdal(makeValidArgs(work, made, "made"))
        VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            val shrunk = shrunk(ds, "made", own.geometry)
            if (shrunk == 0L) return Made(takeMade(project, ds, "made", name), leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
            val area = "POLYGON" in own.geometry!!.uppercase()
            val rows = packedFeatures(ds.features("made")).filter { f -> f.geometry == null || Shapes.kind(f.geometry) == if (area) Shapes.AREA else Shapes.LINE }
            if (rows.isEmpty()) throw NothingToMeasure("nothing of $layer has any size", AnalysisActions.NO_SIZE)
            val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
            val added = importRows(project, "MULTI" + own.geometry.uppercase().removePrefix("MULTI"), own.srs!!, fields, rows.map { Shapes.multi(it.geometry) to it.properties }, name)
            return Made(added, leftOut + shrunk.toInt(), if (leftOut == 0) ToolResult.NO_SIZE else null)
        }
    } finally {
        work.delete()
        made.delete()
    }
}

// How many geometries of layer [layer] of [ds] are no lines, or no areas, where [declared] says it is of those: an area with no
// width made valid is a line, and a line of one spot a point, and neither goes in a layer of what it was.
private fun shrunk(ds: VectorDataset, layer: String, declared: String?): Long {
    val kind = listOf("POLYGON", "LINESTRING").firstOrNull { it in declared?.uppercase().orEmpty() } ?: return 0
    val column = rows(ds, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${ProjectFormat.quote(layer)}").firstNotNullOfOrNull { it["column_name"] } ?: return 0
    val g = ProjectFormat.identifier(column)
    val sql = "SELECT COUNT(*) AS n FROM ${ProjectFormat.identifier(layer)} WHERE $g IS NOT NULL AND ST_GeometryType($g) NOT IN ('$kind', 'MULTI$kind')"
    return rows(ds, sql).firstNotNullOfOrNull { it["n"]?.toDoubleOrNull() }?.toLong() ?: 0
}
