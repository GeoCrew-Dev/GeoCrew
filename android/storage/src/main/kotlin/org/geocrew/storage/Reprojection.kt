package org.geocrew.storage

import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Beijing54
import org.geocrew.core.project.Datums
import org.geocrew.core.project.OwnShifts
import org.geocrew.core.project.Places

/** A failure: the layer is in that CRS already. */
class SameCrs(message: String) : Exception(message)

/** A failure: GDAL does not know the CRS asked for. */
class UnknownCrs(message: String) : Exception(message)

/** What [reprojectLayer] made, whether its positions are only an estimate ([Datums.estimate]), and whether they are [torn] at the edge of a place Beijing 1954 is known in. */
data class Reprojected(val made: Made, val estimate: Boolean, val torn: Boolean = false)

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * their positions in CRS [srs], their heights and values as they were.
 * Features with no position go along as they are; those with a position
 * PROJ cannot take to [srs] are left out and counted. [Reprojected.estimate]
 * says when the source or the target is on Beijing 1954, New Beijing or
 * Xian 1980 and the other is not on the same one, where PROJ mostly only
 * estimates. With [really] the layer's positions are taken to be in that CRS,
 * whatever the layer says: for a file that says a wrong one, or an old
 * datum's with a place's seven parameters. Refused ([UnknownCrs]) for a CRS
 * GDAL does not read and ([SameCrs]) for the CRS the layer is in already.
 */
fun reprojectLayer(project: Project, layer: String, srs: String, name: String, really: String? = null): Reprojected {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val given = really?.trim()?.ifEmpty { null }
    val from = given ?: own.srs ?: throw NoCrs("$layer does not say its CRS")
    val to = srs.trim()
    // Told that its positions are in another CRS than it says, it may go into that very one: they stay, and the layer says so.
    if (Crs.same(from, to) && (given == null || Crs.same(from, own.srs))) throw SameCrs("$layer is in $to already")
    val toName = Crs.nameOf(to) ?: throw UnknownCrs("no CRS $to")
    val fromName = Crs.nameOf(from) ?: if (given != null) throw UnknownCrs("no CRS $given") else null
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
    val estimate = Datums.estimate(fromName, toName) && !OwnShifts.has(from) && !OwnShifts.has(to)
    // On Beijing 1954 at one end, it is known in a few places: in those it is no estimate, and across their edge there is a step.
    val old = if (Beijing54.on(fromName)) from else to
    val lie = if (estimate && Beijing54.on(fromName) != Beijing54.on(toName)) Crs.lieOnBeijing54(old, Crs.transform(kept.map { moved[it] }, to, Crs.LONGITUDE_LATITUDE)) else null
    return Reprojected(Made(added, leftOut, if (leftOut > 0) ToolResult.NOT_TRANSFORMED else null), estimate && (lie?.metres == null || Datums.rough(fromName) != null && Datums.rough(toName) != null), lie?.torn == true)
}
