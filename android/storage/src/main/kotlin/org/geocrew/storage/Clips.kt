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

/** A failure: every feature of the layer lies within the areas, so erasing them leaves nothing. */
class NothingOutside(message: String) : Exception(message)

/** GDAL's pipeline that writes the areas of layer [area] of [source] in CRS [srs] into layer [out] of [made]. */
fun areasInArgs(source: File, area: String, srs: String, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--oo", "LIST_ALL_TABLES=NO", "--input-layer", area, source.path,
    "!", "reproject", "--dst-crs", srs,
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/**
 * GDAL's layer algebra that erases from [layer] of [source] what lies within
 * the areas of layer [area] of [areas] (in the layer's CRS), into layer [out]
 * of [made]: the layer's fields only, under their own names.
 */
fun eraseArgs(source: File, layer: String, areas: File, area: String, made: File, out: String): Array<String> = arrayOf(
    "vector", "layer-algebra",
    "--operation", "erase",
    "--input", source.path, "--input-layer", layer,
    "--method", areas.path, "--method-layer", area,
    "--output", made.path, "--output-format", "GPKG", "--output-layer", out,
    "--all-input-field", "--no-method-field",
)

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * what lies within the saved areas of layer [area] taken away (points within
 * them go, lines and areas are cut at their edges), with their values, in
 * the layer's own CRS: the opposite of [clipLayer]. Like an imported layer it
 * is saved at once and not undone; when nothing is left, nothing is added.
 */
fun eraseLayer(project: Project, layer: String, area: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == area } ?: throw IllegalArgumentException("there is no layer $area")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$area does not say its CRS")
    if ("POLYGON" !in by.geometry?.uppercase().orEmpty()) throw NotAreas("$area holds no areas")
    if (project.target(area).store.features().none { it.geometry != null }) throw NoArea("$area has no area with a position")
    val made = File.createTempFile("geocrew-erase", ".gpkg").also { it.delete() }
    // The algebra does not reproject: areas in another CRS are first written out in the layer's.
    val moved = if (srs != areaSrs) File.createTempFile("geocrew-areas", ".gpkg").also { it.delete() } else null
    try {
        if (moved != null) GeoCrewNative.run(areasInArgs(project.file, area, srs, moved, "areas"))
        GeoCrewNative.run(eraseArgs(project.file, layer, moved ?: project.file, if (moved != null) "areas" else area, made, "made"))
        if (!made.exists()) throw NothingOutside("every feature of $layer lies within $area")
        return VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            val left = runCatching { Json.parseToJsonElement(ds.features("made")).jsonArray.size }.getOrDefault(0)
            if (left == 0) throw NothingOutside("every feature of $layer lies within $area")
            project.importLayer(ds, "made", project.freeLayerName(name))
        }
    } finally {
        made.delete()
        moved?.delete()
    }
}

/**
 * GDAL's layer algebra that intersects [layer] of [source] with the areas of
 * layer [area] of [areas] (in the layer's CRS), into layer [out] of [made]:
 * the layer's fields under their own names, then the areas' fields with
 * [prefix] before their names.
 */
fun intersectArgs(source: File, layer: String, areas: File, area: String, prefix: String, made: File, out: String): Array<String> = arrayOf(
    "vector", "layer-algebra",
    "--operation", "intersection",
    "--input", source.path, "--input-layer", layer,
    "--method", areas.path, "--method-layer", area,
    "--output", made.path, "--output-format", "GPKG", "--output-layer", out,
    // An empty prefix said outright keeps the layer's own field names (unsaid, they become input_…).
    "--all-input-field", "--input-prefix=",
    "--all-method-field", "--method-prefix=$prefix",
)

/**
 * Adds to [project] a new layer [name]: each saved feature of [layer] cut by
 * each saved area of layer [area] it meets, with its own values and the
 * values of that area (its fields named after the area layer, as 地块_名称),
 * in the layer's own CRS. A feature across two areas becomes two. Like an
 * imported layer it is saved at once and not undone; when nothing lies
 * within, nothing is added.
 */
fun intersectLayer(project: Project, layer: String, area: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == area } ?: throw IllegalArgumentException("there is no layer $area")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$area does not say its CRS")
    if ("POLYGON" !in by.geometry?.uppercase().orEmpty()) throw NotAreas("$area holds no areas")
    if (project.target(area).store.features().none { it.geometry != null }) throw NoArea("$area has no area with a position")
    val made = File.createTempFile("geocrew-intersect", ".gpkg").also { it.delete() }
    // The algebra does not reproject: areas in another CRS are first written out in the layer's.
    val moved = if (srs != areaSrs) File.createTempFile("geocrew-areas", ".gpkg").also { it.delete() } else null
    try {
        if (moved != null) GeoCrewNative.run(areasInArgs(project.file, area, srs, moved, "areas"))
        GeoCrewNative.run(intersectArgs(project.file, layer, moved ?: project.file, if (moved != null) "areas" else area, "${area}_", made, "made"))
        if (!made.exists()) throw NothingInside("no feature of $layer lies within $area")
        return VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            val inside = runCatching { Json.parseToJsonElement(ds.features("made")).jsonArray.size }.getOrDefault(0)
            if (inside == 0) throw NothingInside("no feature of $layer lies within $area")
            project.importLayer(ds, "made", project.freeLayerName(name))
        }
    } finally {
        made.delete()
        moved?.delete()
    }
}
