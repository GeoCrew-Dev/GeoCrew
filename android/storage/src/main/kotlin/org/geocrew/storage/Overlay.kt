package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.Ground
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Parts
import org.geocrew.core.project.Places
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted
import org.geocrew.nativelib.VectorDataset

/** A failure: the layer to clip by holds no areas. */
class NotAreas(message: String) : Exception(message)

/** A failure: a layer to lay over another has shapes that are not valid: an area that crosses itself, say. */
class InvalidShapes(message: String) : Exception(message)

/** A failure: no feature of the layer lies within the areas. */
class NothingInside(message: String) : Exception(message)

/** Whether [geometry] is an area or several (what a layer of mixed shapes may hold among others). */
fun isArea(geometry: JsonObject?): Boolean =
    (geometry?.get("type") as? JsonPrimitive)?.contentOrNull in setOf("Polygon", "MultiPolygon")

/**
 * Runs GDAL with [args] on [layers] (each one's name, and its file), and when
 * it fails for a shape in one of them that is not valid, says that
 * ([InvalidShapes]), which GDAL does in words of its own. Looked for only
 * then: GDAL lays many a crooked shape over others as well as the rest.
 */
internal fun overlay(args: Array<String>, vararg layers: Pair<String, File>) {
    try {
        gdal(args)
    } catch (stopped: LongWork.Stopped) {
        throw stopped
    } catch (e: Exception) {
        val invalid = layers.filter { (_, file) -> hasInvalid(file) }.map { it.first }
        if (invalid.isEmpty()) throw e
        throw InvalidShapes("${invalid.distinct().joinToString(" and ")} has shapes that are not valid: ${e.message}")
    }
}

// Whether layer [WORK_LAYER] of [file] has a line or an area that is not valid.
private fun hasInvalid(file: File): Boolean {
    val problems = File.createTempFile("geocrew-check", ".gpkg").also { it.delete() }
    return try {
        gdal(checkArgs(file, emptyList(), problems, "made"))
        problems.exists() && VectorDataset.open(problems.path, update = false, wal = false).use { rowCount(it, "made") } > 0
    } catch (stopped: LongWork.Stopped) {
        throw stopped
    } catch (_: Exception) {
        false
    } finally {
        problems.delete()
    }
}

/**
 * Takes away from layer [made] of [ds], which GDAL cut out of [features], what
 * is of a lesser kind than they are: where an area only shares an edge or a
 * corner with one of those it is cut by, as areas of a map do with their
 * neighbours, GDAL makes a line or a point of it. Features of several kinds
 * do not tell what each was, and stay as they come.
 */
private fun dropTouches(ds: VectorDataset, made: String, features: List<Feature>) {
    val kind = features.mapNotNull { Shapes.kind(it.geometry) }.distinct().singleOrNull() ?: return
    val column = rows(ds, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${quote(made)}").firstNotNullOfOrNull { it["column_name"] } ?: return
    val types = rows(ds, "SELECT DISTINCT ST_GeometryType(${ProjectFormat.identifier(column)}) AS t FROM ${ProjectFormat.identifier(made)}").map { it["t"]?.uppercase()?.removePrefix("MULTI") }
    if (types.all { it == GDAL_KINDS[kind] }) return
    val all = packedFeatures(ds.features(made))
    ds.transaction {
        for (f in all) {
            LongWork.check()
            val g = Parts.only(kind, f.geometry)
            when {
                g == null -> ds.delete(made, f.fid)
                g !== f.geometry -> ds.update(made, f.fid, buildJsonObject { put("geometry", g); put("properties", JsonObject(emptyMap())) }.toString())
            }
        }
    }
}

private fun isPoint(f: Feature): Boolean = (f.geometry?.get("type") as? JsonPrimitive)?.contentOrNull == "Point"

/**
 * For each of [points] (single ones), which of [areas], in the same CRS, it
 * lies in or on the edge of. Points are not cut, so that is all there is to
 * clipping them, and it goes far quicker than GDAL, which measures each
 * against all the corners of the areas round it and cannot be stopped.
 */
private fun areasAt(points: List<JsonObject?>, areas: List<JsonObject?>): List<List<Int>> {
    val boxes = areas.map { Shapes.box(it) }
    val grounds = areas.map { Ground(Shapes.areas(it)) }
    return points.mapCounted { _, g ->
        val p = Shapes.points(g).firstOrNull() ?: return@mapCounted emptyList()
        areas.indices.filter { k -> boxes[k]?.contains(p) == true && (grounds[k].holds(p) || grounds[k].edgeAt(p)) }
    }
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] that
 * lie within the saved areas of layer [area], cut at their edges, with their
 * values, in the layer's own CRS. Only the areas of [area] clip (a layer of
 * mixed shapes may hold points too); features of [layer] with no shape are
 * left out and counted. Like an imported layer it is saved at once and not
 * undone; when nothing lies within, nothing is added ([NothingInside]).
 */
fun clipLayer(project: Project, layer: String, area: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == area } ?: throw IllegalArgumentException("there is no layer $area")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$area does not say its CRS")
    val areas = savedFeatures(project, area).filter { isArea(it.geometry) && Places.positions(it.geometry).isNotEmpty() }
    if (areas.isEmpty()) {
        val declared = by.geometry?.uppercase().orEmpty()
        if ("POLYGON" !in declared && "GEOMETRY" !in declared) throw NotAreas("$area holds no areas")
        throw NothingToMeasure("$area has no area with a position")
    }
    val features = savedFeatures(project, layer)
    val kept = features.filter { Places.positions(it.geometry).isNotEmpty() }
    if (kept.isEmpty()) throw NothingToMeasure("$layer has no feature with a position")
    val leftOut = features.size - kept.size
    if (kept.all(::isPoint)) {
        val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
        val names = fields.map { it.name }.toSet()
        val inside = areasAt(Crs.transform(kept.map { it.geometry }, srs, areaSrs), areas.map { it.geometry })
        val rows = kept.filterIndexed { i, _ -> inside[i].isNotEmpty() }.map { it.geometry to it.properties.filterKeys { k -> k in names } }
        if (rows.isEmpty()) throw NothingInside("no feature of $layer lies within $area")
        return Made(importRows(project, own.geometry ?: "POINT", srs, fields, rows, name), leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
    }
    val work = File.createTempFile("geocrew-work", ".gpkg").also { it.delete() }
    val by2 = File.createTempFile("geocrew-areas", ".gpkg").also { it.delete() }
    val made = File.createTempFile("geocrew-clip", ".gpkg").also { it.delete() }
    try {
        // Clipped in the areas' CRS, where their edges are straight, and taken back.
        val moved = srs != areaSrs
        val shapes = Crs.transform(kept.map { it.geometry }, srs, areaSrs)
        copyOut(project, own, kept.mapIndexed { i, f -> shapes[i] to f.properties }, work, srs = areaSrs)
        copyOut(project, by, areas.map { it.geometry to it.properties }, by2, geometry = "GEOMETRY")
        overlay(algebraArgs("clip", work, by2, null, made, "made"), layer to work, area to by2)
        if (!made.exists()) throw NothingInside("no feature of $layer lies within $area")
        val added = VectorDataset.open(made.path, update = true, wal = false).use { ds ->
            dropTouches(ds, "made", kept)
            if (rowCount(ds, "made") == 0L) throw NothingInside("no feature of $layer lies within $area")
            if (moved) takeBack(project, ds, "made", layer, areaSrs, srs, name) else takeMade(project, ds, "made", name)
        }
        return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
    } finally {
        work.delete()
        by2.delete()
        made.delete()
    }
}

/** A failure: every feature of the layer lies within the areas, so erasing them leaves nothing. */
class NothingOutside(message: String) : Exception(message)

/**
 * GDAL's layer algebra [operation] (clip, erase, intersection, union) of layer
 * [WORK_LAYER] of [input] with the areas in layer [WORK_LAYER] of [method]
 * (in the same CRS) into layer [out] of [made]: the input's fields under
 * their own names, then, unless [prefix] is null, the areas' fields with
 * [prefix] before their names.
 */
fun algebraArgs(operation: String, input: File, method: File, prefix: String?, made: File, out: String): Array<String> = arrayOf(
    "vector", "layer-algebra",
    "--operation", operation,
    "--input", input.path, "--input-layer", WORK_LAYER,
    "--method", method.path, "--method-layer", WORK_LAYER,
    "--output", made.path, "--output-format", "GPKG", "--output-layer", out,
    // An empty prefix said outright keeps the layer's own field names (unsaid, they become input_…).
    "--all-input-field", "--input-prefix=",
) + (if (prefix == null) arrayOf("--no-method-field") else arrayOf("--all-method-field", "--method-prefix=$prefix"))

/**
 * Adds to [project] a new layer [name] made by GDAL's layer algebra
 * [operation] of the saved features of [layer] with the saved areas of layer
 * [area], taken into [layer]'s CRS first; [joined] says whether the areas'
 * fields come too, named after [area] ([Shapes.prefixFor], never over a
 * field of [layer]). With [areasOnly] only the areas of [layer] take part
 * ([NotAreas] when it has none). Features with no shape, or that PROJ cannot
 * take into [layer]'s CRS, are left out and counted. When the algebra makes
 * nothing, [empty] is thrown and nothing is added. Like an imported layer the
 * new one is saved at once and not undone.
 */
internal fun byAreas(
    project: Project,
    layer: String,
    area: String,
    name: String,
    operation: String,
    joined: Boolean,
    areasOnly: Boolean,
    empty: () -> Exception,
): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == area } ?: throw IllegalArgumentException("there is no layer $area")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$area does not say its CRS")
    fun noAreas(l: Project.Layer, what: String): Exception {
        val declared = l.geometry?.uppercase().orEmpty()
        return if ("POLYGON" !in declared && "GEOMETRY" !in declared) NotAreas("$what holds no areas") else NothingToMeasure("$what has no area with a position")
    }
    val areaFeatures = savedFeatures(project, area).filter { isArea(it.geometry) }
    val moved = Crs.transform(areaFeatures.map { it.geometry }, areaSrs, srs)
    val areas = areaFeatures.zip(moved).filter { (_, g) -> Places.positions(g).isNotEmpty() }.map { (f, g) -> g to f.properties }
    if (areas.isEmpty()) throw noAreas(by, area)
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val kept = features.filter { Places.positions(it.geometry).isNotEmpty() && (!areasOnly || isArea(it.geometry)) }
    if (kept.isEmpty()) throw if (areasOnly) noAreas(own, layer) else NothingToMeasure("$layer has no feature with a position")
    // Left out: features with no shape, and in a union a point or line among the areas of a layer of mixed shapes.
    val leftOut = features.size - kept.size
    val why = when {
        leftOut == 0 -> null
        kept.size + features.count { Places.positions(it.geometry).isEmpty() } == features.size -> ToolResult.EMPTY
        else -> ToolResult.NOT_AREA
    }
    val prefix = if (joined) {
        Shapes.prefixFor(area, project.target(area).store.fields.filter { it.type != FieldType.OTHER }.map { it.name }, store.fields.map { it.name })
    } else {
        null
    }
    if (!areasOnly && kept.all(::isPoint)) {
        val inside = areasAt(kept.map { it.geometry }, areas.map { it.first })
        val fields = store.fields.filter { it.type != FieldType.OTHER }
        val names = fields.map { it.name }.toSet()
        val more = if (prefix == null) emptyList() else project.target(area).store.fields.filter { it.type != FieldType.OTHER }
        val rows = kept.indices.flatMap { i ->
            val values = kept[i].properties.filterKeys { it in names }
            when {
                prefix != null -> inside[i].map { k -> kept[i].geometry to (values + more.associate { prefix + it.name to (areas[k].second[it.name] ?: JsonNull) }) }
                inside[i].isEmpty() -> listOf(kept[i].geometry to values)
                else -> emptyList()
            }
        }
        if (rows.isEmpty()) throw empty()
        return Made(importRows(project, own.geometry ?: "POINT", srs, fields + more.map { Field(prefix + it.name, it.type) }, rows, name), leftOut, why)
    }
    val work = File.createTempFile("geocrew-work", ".gpkg").also { it.delete() }
    val method = File.createTempFile("geocrew-areas", ".gpkg").also { it.delete() }
    val made = File.createTempFile("geocrew-$operation", ".gpkg").also { it.delete() }
    try {
        copyOut(project, own, kept.map { it.geometry to it.properties }, work)
        copyOut(project, by, areas, method, geometry = "GEOMETRY", srs = srs)
        overlay(algebraArgs(operation, work, method, prefix, made, "made"), layer to work, area to method)
        if (!made.exists()) throw empty()
        val added = VectorDataset.open(made.path, update = true, wal = false).use { ds ->
            dropTouches(ds, "made", kept)
            if (rowCount(ds, "made") == 0L) throw empty()
            takeMade(project, ds, "made", name)
        }
        return Made(added, leftOut, why)
    } finally {
        work.delete()
        method.delete()
        made.delete()
    }
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * what lies within the saved areas of layer [area] taken away (points within
 * them go, lines and areas are cut at their edges), with their own values:
 * the opposite of [clipLayer]. Nothing left: [NothingOutside].
 */
fun eraseLayer(project: Project, layer: String, area: String, name: String): Made =
    byAreas(project, layer, area, name, "erase", joined = false, areasOnly = false) { NothingOutside("every feature of $layer lies within $area") }

/**
 * Adds to [project] a new layer [name]: each saved feature of [layer] cut by
 * each saved area of layer [area] it meets, with its own values and those of
 * that area (named after the area layer, as 地块_名称, never over a field of
 * [layer]). A feature across two areas becomes two. Nothing within:
 * [NothingInside].
 */
fun intersectLayer(project: Project, layer: String, area: String, name: String): Made =
    byAreas(project, layer, area, name, "intersection", joined = true, areasOnly = false) { NothingInside("no feature of $layer lies within $area") }

/**
 * Adds to [project] a new layer [name]: the saved areas of [layer] and of
 * layer [area] laid over each other and cut where they meet, so each piece
 * lies in one, the other or both and keeps the values of each it lies in
 * (the second layer's named as [intersectLayer] names them). Both hold areas.
 */
fun unionLayer(project: Project, layer: String, area: String, name: String): Made =
    byAreas(project, layer, area, name, "union", joined = true, areasOnly = true) { NothingToMeasure("$layer and $area have no area with a position") }
