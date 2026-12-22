package org.geocrew.storage

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Datums
import org.geocrew.core.project.Places

/** A failure: the layer is in that CRS already. */
class SameCrs(message: String) : Exception(message)

/** A failure: GDAL does not know the CRS asked for. */
class UnknownCrs(message: String) : Exception(message)

/** What [reprojectLayer] made, and whether its positions are only an estimate ([Datums.estimate]). */
data class Reprojected(val made: Made, val estimate: Boolean)

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * their positions in CRS [srs], their heights and values as they were.
 * Features with no position go along as they are; those with a position
 * PROJ cannot take to [srs] are left out and counted. [Reprojected.estimate]
 * says when the source or the target is on Beijing 1954, New Beijing or
 * Xian 1980 and the other is not on the same one, where PROJ mostly only
 * estimates. Refused ([UnknownCrs]) for a CRS GDAL does not read and
 * ([SameCrs]) for the CRS the layer is in already.
 */
fun reprojectLayer(project: Project, layer: String, srs: String, name: String): Reprojected {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val from = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val to = srs.trim()
    if (Crs.same(from, to)) throw SameCrs("$layer is in $to already")
    fun nameOf(s: String): String? = (Crs.describe(s)["name"] as? JsonPrimitive)?.contentOrNull
    val toName = try {
        nameOf(to)
    } catch (e: Exception) {
        throw UnknownCrs("no CRS $to")
    }
    val fromName = runCatching { nameOf(from) }.getOrNull()
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val moved = Crs.transform(features.map { it.geometry }, from, to)
    val kept = features.indices.filter { moved[it] != null || Places.positions(features[it].geometry).isEmpty() }
    if (kept.isEmpty()) throw NothingToMeasure("no feature of $layer can be taken to $to", AnalysisActions.NOT_CONVERTED)
    val rows = kept.map { i -> moved[i] to features[i].properties.filterKeys { it in names } }
    val added = importRows(project, own.geometry?.uppercase() ?: "GEOMETRY", to, fields, rows, name)
    val leftOut = features.size - kept.size
    return Reprojected(Made(added, leftOut, if (leftOut > 0) ToolResult.NOT_TRANSFORMED else null), Datums.estimate(fromName, toName))
}
