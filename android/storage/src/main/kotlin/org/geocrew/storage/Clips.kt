package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** A failure: the layer to clip by holds no areas. */
class NotAreas(message: String) : Exception(message)

/** A failure: the layer to clip by has no area with a position. */
class NoArea(message: String) : Exception(message)

/** A failure: no feature of the layer lies within the areas. */
class NothingInside(message: String) : Exception(message)

/**
 * GDAL's pipeline that clips [layer] of [source] by the areas of layer [area]
 * of the same file into layer [out] of [made]. When the two layers' CRSs
 * differ ([srs] and [areaSrs]), the features are clipped in the areas' CRS
 * and taken back. Points stay single points, as clipping makes them multi.
 */
fun clipArgs(source: File, layer: String, srs: String, area: String, areaSrs: String, points: Boolean, made: File, out: String): Array<String> {
    val moved = srs != areaSrs
    return arrayOf("vector", "pipeline", "read", "--oo", "LIST_ALL_TABLES=NO", "--input-layer", layer, source.path) +
        (if (moved) arrayOf("!", "reproject", "--dst-crs", areaSrs) else emptyArray()) +
        arrayOf("!", "clip", "--like", source.path, "--like-layer", area) +
        (if (moved) arrayOf("!", "reproject", "--dst-crs", srs) else emptyArray()) +
        (if (points) arrayOf("!", "set-geom-type", "--single") else emptyArray()) +
        arrayOf("!", "write", "--output-format", "GPKG", "--output-layer", out, made.path)
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] that
 * lie within the saved areas of layer [area], cut at their edges, with their
 * values, in the layer's own CRS. Like an imported layer it is saved at once
 * and not undone; when nothing lies within, nothing is added.
 */
fun clipLayer(project: Project, layer: String, area: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == area } ?: throw IllegalArgumentException("there is no layer $area")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$area does not say its CRS")
    if ("POLYGON" !in by.geometry?.uppercase().orEmpty()) throw NotAreas("$area holds no areas")
    if (project.target(area).store.features().none { it.geometry != null }) throw NoArea("$area has no area with a position")
    val points = "POINT" in own.geometry?.uppercase().orEmpty()
    val made = File.createTempFile("geocrew-clip", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(clipArgs(project.file, layer, srs, area, areaSrs, points, made, "made"))
        if (!made.exists()) throw NothingInside("no feature of $layer lies within $area")
        return VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            val inside = runCatching { Json.parseToJsonElement(ds.features("made")).jsonArray.size }.getOrDefault(0)
            if (inside == 0) throw NothingInside("no feature of $layer lies within $area")
            project.importLayer(ds, "made", project.freeLayerName(name))
        }
    } finally {
        made.delete()
    }
}
