package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import org.geocrew.core.action.ToolResult
import org.geocrew.core.project.Places
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** A failure: the layer to clip by holds no areas. */
class NotAreas(message: String) : Exception(message)

/** A failure: no feature of the layer lies within the areas. */
class NothingInside(message: String) : Exception(message)

/** Whether [geometry] is an area or several (what a layer of mixed shapes may hold among others). */
fun isArea(geometry: JsonObject?): Boolean =
    (geometry?.get("type") as? JsonPrimitive)?.contentOrNull in setOf("Polygon", "MultiPolygon")

/**
 * GDAL's pipeline that clips layer [WORK_LAYER] of [source] (in [srs]) by
 * the areas in layer [WORK_LAYER] of [areas] (in [areaSrs]) into layer [out]
 * of [made]. When the two CRSs differ the features are clipped in the areas'
 * CRS and taken back. Points stay single points, as clipping makes them multi.
 */
fun clipArgs(source: File, srs: String, areas: File, areaSrs: String, points: Boolean, made: File, out: String): Array<String> {
    val moved = srs != areaSrs
    return arrayOf("vector", "pipeline", "read", "--input-layer", WORK_LAYER, source.path) +
        (if (moved) arrayOf("!", "reproject", "--dst-crs", areaSrs) else emptyArray()) +
        arrayOf("!", "clip", "--like", areas.path, "--like-layer", WORK_LAYER) +
        (if (moved) arrayOf("!", "reproject", "--dst-crs", srs) else emptyArray()) +
        (if (points) arrayOf("!", "set-geom-type", "--single") else emptyArray()) +
        arrayOf("!", "write", "--output-format", "GPKG", "--output-layer", out, made.path)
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
    val areas = project.target(area).store.features().filter { isArea(it.geometry) && Places.positions(it.geometry).isNotEmpty() }
    if (areas.isEmpty()) {
        val declared = by.geometry?.uppercase().orEmpty()
        if ("POLYGON" !in declared && "GEOMETRY" !in declared) throw NotAreas("$area holds no areas")
        throw NothingToMeasure("$area has no area with a position")
    }
    val features = project.target(layer).store.features()
    val kept = features.filter { Places.positions(it.geometry).isNotEmpty() }
    if (kept.isEmpty()) throw NothingToMeasure("$layer has no feature with a position")
    val leftOut = features.size - kept.size
    val points = "POINT" in own.geometry?.uppercase().orEmpty()
    val work = File.createTempFile("geocrew-work", ".gpkg").also { it.delete() }
    val by2 = File.createTempFile("geocrew-areas", ".gpkg").also { it.delete() }
    val made = File.createTempFile("geocrew-clip", ".gpkg").also { it.delete() }
    try {
        copyOut(project, own, kept.map { it.geometry to it.properties }, work)
        copyOut(project, by, areas.map { it.geometry to it.properties }, by2, geometry = "GEOMETRY")
        GeoCrewNative.run(clipArgs(work, srs, by2, areaSrs, points, made, "made"))
        if (!made.exists()) throw NothingInside("no feature of $layer lies within $area")
        val added = VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            if (Json.parseToJsonElement(ds.features("made")).jsonArray.isEmpty()) throw NothingInside("no feature of $layer lies within $area")
            project.importLayer(ds, "made", project.freeLayerName(name))
        }
        return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
    } finally {
        work.delete()
        by2.delete()
        made.delete()
    }
}
