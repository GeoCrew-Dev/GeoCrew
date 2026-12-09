package org.geocrew.storage

import java.io.File
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** GDAL's pipeline that makes the geometries of [layer] of [source] valid into layer [out] of [made]. */
fun makeValidArgs(source: File, layer: String, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--oo", "LIST_ALL_TABLES=NO", "--input-layer", layer, source.path,
    "!", "make-valid",
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/**
 * Adds to [project] a new layer [name]: the saved lines and areas of [layer]
 * made valid (GDAL's make-valid: an area crossing itself becomes the areas it
 * bounds, repeated vertices go), with their values, in the layer's CRS. Like
 * an imported layer it is saved at once and not undone. Refused for a layer
 * of points, which are always valid.
 */
fun makeValidLayer(project: Project, layer: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    if (project.target(layer).store.features().none { it.geometry != null }) throw NothingToBuffer("$layer has no feature with a position")
    val made = File.createTempFile("geocrew-valid", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(makeValidArgs(project.file, layer, made, "made"))
        return VectorDataset.open(made.path, update = false, wal = false).use { project.importLayer(it, "made", project.freeLayerName(name)) }
    } finally {
        made.delete()
    }
}

/** GDAL's pipeline that splits the multi-part geometries of [layer] of [source] into one feature a part, in layer [out] of [made]. */
fun explodeArgs(source: File, layer: String, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--oo", "LIST_ALL_TABLES=NO", "--input-layer", layer, source.path,
    "!", "explode-collections",
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/** A layer whose features are of one part each already: there is nothing to split. */
class NotMultipart(message: String) : IllegalArgumentException(message)

/** Whether a layer of [geometry] (as the layer's info names it) can hold features of more than one part. */
fun holdsParts(geometry: String?): Boolean = geometry.orEmpty().uppercase().let { it.startsWith("MULTI") || it == "GEOMETRY" || it == "GEOMETRYCOLLECTION" }

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * each part of a multi-part one (multipoint, multiline, multipolygon) a
 * feature of its own, keeping its values, in the layer's CRS (GDAL's
 * explode-collections). Like an imported layer it is saved at once and not
 * undone. Refused for a layer whose features are of one part each.
 */
fun explodeLayer(project: Project, layer: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    if (!holdsParts(own.geometry)) throw NotMultipart("$layer holds features of one part each")
    if (project.target(layer).store.features().none { it.geometry != null }) throw NothingToBuffer("$layer has no feature with a position")
    val made = File.createTempFile("geocrew-parts", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(explodeArgs(project.file, layer, made, "made"))
        return VectorDataset.open(made.path, update = false, wal = false).use { project.importLayer(it, "made", project.freeLayerName(name)) }
    } finally {
        made.delete()
    }
}

/** GDAL's pipeline that swaps the X and Y of every vertex of [layer] of [source], into layer [out] of [made]. */
fun swapArgs(source: File, layer: String, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--oo", "LIST_ALL_TABLES=NO", "--input-layer", layer, source.path,
    "!", "swap-xy",
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * the X and Y of every vertex swapped (GDAL's swap-xy), for data written
 * with latitude and longitude the wrong way round, keeping their values and
 * the layer's CRS. Like an imported layer it is saved at once and not undone.
 */
fun swapLayer(project: Project, layer: String, name: String): Project.Layer {
    require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
    if (project.target(layer).store.features().none { it.geometry != null }) throw NothingToBuffer("$layer has no feature with a position")
    val made = File.createTempFile("geocrew-swapped", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(swapArgs(project.file, layer, made, "made"))
        return VectorDataset.open(made.path, update = false, wal = false).use { project.importLayer(it, "made", project.freeLayerName(name)) }
    } finally {
        made.delete()
    }
}
