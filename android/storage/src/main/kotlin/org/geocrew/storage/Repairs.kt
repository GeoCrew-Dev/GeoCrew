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
