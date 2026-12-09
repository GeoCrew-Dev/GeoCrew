package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** A failure: the two layers hold different kinds of features (points and lines, say), or one holds several kinds. */
class NotSameKind(message: String) : Exception(message)

/**
 * The kind of feature a layer of [geometry] (as GDAL names it) holds, single
 * and multi-part alike: POINT, LINESTRING or POLYGON; null for a layer of
 * several kinds (GEOMETRY, a collection) or none said.
 */
fun mergeKind(geometry: String?): String? =
    geometry?.uppercase()?.removePrefix("MULTI")?.takeIf { it in setOf("POINT", "LINESTRING", "POLYGON") }

/**
 * GDAL's concat that puts the features of [layers] of [source] into one layer
 * [out] of [made] in CRS [srs], with the fields of all of them (a field the
 * features of a layer lack stays empty for them).
 */
fun mergeArgs(source: File, layers: List<String>, srs: String, made: File, out: String): Array<String> =
    arrayOf("vector", "concat", "--mode", "single", "--oo", "LIST_ALL_TABLES=NO") +
        layers.flatMap { listOf("--input-layer", it) } +
        arrayOf(
            "--dst-crs", srs, "--output-layer", out, "--output-format", "GPKG",
            "--input", source.path, "--output", made.path,
        )

/** GDAL's pipeline that copies layer [layer] of [source] into layer [out] of [made] with every feature made multi-part. */
fun multiArgs(source: File, layer: String, made: File, out: String): Array<String> = arrayOf(
    "vector", "pipeline",
    "read", "--input-layer", layer, source.path,
    "!", "set-geom-type", "--multi",
    "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
)

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] and of
 * [other], which hold the same kind of features, with their values (the
 * fields of both), in the CRS of [layer]. When one of them is of multi-part
 * features, every feature becomes multi-part. Like an imported layer it is
 * saved at once and not undone; when neither has a feature, nothing is added.
 */
fun mergeLayers(project: Project, layer: String, other: String, name: String): Project.Layer {
    val first = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val second = project.layers.firstOrNull { it.name == other } ?: throw IllegalArgumentException("there is no layer $other")
    require(layer != other) { "a layer cannot be merged with itself" }
    val srs = first.srs ?: throw NoCrs("$layer does not say its CRS")
    if (second.srs == null) throw NoCrs("$other does not say its CRS")
    val kind = mergeKind(first.geometry)
    if (kind == null || kind != mergeKind(second.geometry)) throw NotSameKind("$layer and $other hold different kinds of features")
    val made = File.createTempFile("geocrew-merge", ".gpkg").also { it.delete() }
    val multi = if (first.geometry?.uppercase() != second.geometry?.uppercase()) File.createTempFile("geocrew-multi", ".gpkg").also { it.delete() } else null
    try {
        GeoCrewNative.run(mergeArgs(project.file, listOf(layer, other), srs, made, "made"))
        // A layer of single parts and one of multi-parts would come out as a layer of any geometry: make them all multi.
        if (multi != null) GeoCrewNative.run(multiArgs(made, "made", multi, "made"))
        val result = multi ?: made
        if (!result.exists()) throw NothingToBuffer("$layer and $other have no feature")
        return VectorDataset.open(result.path, update = false, wal = false).use { ds ->
            val count = runCatching { Json.parseToJsonElement(ds.features("made")).jsonArray.size }.getOrDefault(0)
            if (count == 0) throw NothingToBuffer("$layer and $other have no feature")
            project.importLayer(ds, "made", project.freeLayerName(name))
        }
    } finally {
        made.delete()
        multi?.delete()
    }
}
