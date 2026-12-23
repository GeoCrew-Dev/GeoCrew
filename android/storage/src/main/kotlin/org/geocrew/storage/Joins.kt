package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Ground
import org.geocrew.core.project.JoinIndex
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.VectorDataset

/** A failure: the two layers hold different kinds of features (points and lines, say). */
class NotSameKind(message: String) : Exception(message)

/** A failure: the layer holds no points. */
class NotPoints(message: String) : Exception(message)

/** A failure: no feature found a match, and only those that did were to be kept. */
class NoMatch(message: String) : Exception(message)

/**
 * Adds to [project] a new layer [name] (numbered when taken) of [geometry] in
 * [srs], with [fields] and features [rows] (geometry, values), by way of a
 * file of its own, as an import ([Project.importLayer]): saved at once and
 * not undone.
 */
internal fun importRows(
    project: Project,
    geometry: String,
    srs: String,
    fields: List<Field>,
    rows: List<Pair<JsonObject?, Map<String, JsonElement>>>,
    name: String,
): Project.Layer {
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    val made = File.createTempFile("geocrew-rows", ".gpkg").also { it.delete() }
    try {
        VectorDataset.create(made.path, "GPKG").use { ds ->
            ds.createLayer("made", geometry, srs, described)
            ds.begin()
            for ((g, properties) in rows) {
                LongWork.check()
                ds.add("made", buildJsonObject { put("geometry", g ?: JsonNull); put("properties", JsonObject(properties)) }.toString())
            }
            ds.commit()
        }
        return VectorDataset.open(made.path, update = false, wal = false).use { ds -> takeMade(project, ds, "made", name) }
    } finally {
        made.delete()
    }
}

private fun Project.layerNamed(name: String): Project.Layer =
    layers.firstOrNull { it.name == name } ?: throw IllegalArgumentException("there is no layer $name")

private fun Project.editableFields(layer: String): List<Field> = target(layer).store.fields.filter { it.type != FieldType.OTHER }

internal val GDAL_KINDS = mapOf(Shapes.POINT to "POINT", Shapes.LINE to "LINESTRING", Shapes.AREA to "POLYGON")

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] and
 * then those of [other], which hold the same kind of shape (points, lines or
 * areas, [NotSameKind] otherwise), with the fields of both: one of [other]'s
 * of the same name and type as one of [layer]'s is the same field; one of the
 * same name and another type comes as a field of its own, numbered (名称2).
 * In [layer]'s CRS; when either is of multi-part shapes, every shape becomes
 * multi-part. A feature of [other] that PROJ cannot take into that CRS is
 * left out and counted; one with no shape comes with its values. Like an
 * imported layer it is saved at once and not undone.
 */
fun mergeLayers(project: Project, layer: String, other: String, name: String): Made {
    require(layer != other) { "a layer cannot be merged with itself" }
    val first = project.layerNamed(layer)
    val second = project.layerNamed(other)
    val srs = first.srs ?: throw NoCrs("$layer does not say its CRS")
    val otherSrs = second.srs ?: throw NoCrs("$other does not say its CRS")
    val ones = savedFeatures(project, layer)
    val twos = savedFeatures(project, other)
    val moved = Crs.transform(twos.map { it.geometry }, otherSrs, srs)
    // A shape PROJ could not move comes back as nothing: that feature is left out, not kept without its shape.
    val lost = twos.indices.filter { twos[it].geometry != null && Places.positions(twos[it].geometry).isNotEmpty() && Places.positions(moved[it]).isEmpty() }.toSet()
    val shapes = ones.map { it.geometry } + moved.filterIndexed { i, _ -> i !in lost }
    val kinds = shapes.filter { Places.positions(it).isNotEmpty() }.map { Shapes.kind(it) }.toSet()
    if (kinds.isEmpty()) throw NothingToMeasure("$layer and $other have no feature with a position")
    val kind = kinds.singleOrNull() ?: throw NotSameKind("$layer and $other hold different kinds of features")
    if (kind == null) throw NotSameKind("$layer or $other holds collections of shapes")
    val multi = listOf(first.geometry, second.geometry).any { it?.uppercase()?.startsWith("MULTI") == true } ||
        shapes.any { (it?.get("type") as? JsonPrimitive)?.content?.startsWith("Multi") == true }
    val geometry = (if (multi) "MULTI" else "") + GDAL_KINDS.getValue(kind)

    val fields = project.editableFields(layer).toMutableList()
    // Where each field of [other] goes: the field of the same name and type, or one of its own.
    val into = HashMap<String, String>()
    val otherFields = project.editableFields(other)
    for (f in otherFields) {
        val same = fields.firstOrNull { it.name.equals(f.name, ignoreCase = true) }
        when {
            same != null && same.type == f.type -> into[f.name] = same.name
            else -> {
                val free = if (same == null) f.name else Shapes.freeName(f.name, fields.map { it.name } + otherFields.map { it.name })
                fields += Field(free, f.type)
                into[f.name] = free
            }
        }
    }
    val firstNames = project.editableFields(layer).map { it.name }.toSet()
    fun shape(g: JsonObject?) = if (multi) Shapes.multi(g) else g
    val rows = ones.map { f -> shape(f.geometry) to f.properties.filterKeys { it in firstNames } } +
        twos.indices.filter { it !in lost }.map { i ->
            shape(moved[i]) to twos[i].properties.mapNotNull { (k, v) -> into[k]?.let { it to v } }.toMap()
        }
    val added = importRows(project, geometry, srs, fields, rows, name)
    return Made(added, lost.size, if (lost.isNotEmpty()) ToolResult.EMPTY else null)
}

/**
 * Adds to [project] a new layer [name]: each saved feature of point layer
 * [layer] with its values and those of the first saved area of layer [areas]
 * (in its order) its first point lies within ([Shapes.inArea], each area's
 * box looked at first; a point right on an edge may fall either way), such
 * as the unit of the geological map each sample was taken in. [areas]'
 * fields are named as intersect names them (地块_名称, never over a field of
 * [layer]) and are empty for a point in no area. In [layer]'s CRS. With
 * [matchedOnly] the points in no area, and those with no position, are left
 * out and counted instead. Throws [NotPoints], [NotAreas], and [NoMatch]
 * when [matchedOnly] would leave nothing.
 */
fun locationJoinLayer(project: Project, layer: String, areas: String, name: String, matchedOnly: Boolean): Made {
    val own = project.layerNamed(layer)
    val by = project.layerNamed(areas)
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$areas does not say its CRS")
    val features = savedFeatures(project, layer)
    val at = Crs.transform(features.map { it.geometry }, srs, areaSrs).map { Shapes.points(it).firstOrNull() }
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) {
        val declared = own.geometry?.uppercase().orEmpty()
        throw if ("POINT" in declared || "GEOMETRY" in declared) NothingToMeasure("$layer has no point with a position") else NotPoints("$layer holds no points")
    }
    val areaFeatures = savedFeatures(project, areas).filter { isArea(it.geometry) && Places.positions(it.geometry).isNotEmpty() }
    if (areaFeatures.isEmpty()) {
        val declared = by.geometry?.uppercase().orEmpty()
        throw if ("POLYGON" in declared || "GEOMETRY" in declared) NothingToMeasure("$areas has no area with a position") else NotAreas("$areas holds no areas")
    }
    val boxes = areaFeatures.map { Shapes.box(it.geometry) }
    val grounds = areaFeatures.map { Ground(Shapes.areas(it.geometry)) }

    val fields = project.editableFields(layer)
    val kept = fields.map { it.name }.toSet()
    val joined = project.editableFields(areas)
    val prefix = Shapes.prefixFor(areas, joined.map { it.name }, kept)
    var noPosition = 0
    var outside = 0
    val rows = features.indices.mapNotNull { i ->
        LongWork.at(i, features.size)
        val p = at[i]
        val match = p?.let { point -> areaFeatures.indices.firstOrNull { k -> boxes[k]?.contains(point) != false && grounds[k].holds(point) } }
        if (Places.positions(features[i].geometry).isEmpty()) noPosition++ else if (match == null) outside++
        if (match == null && matchedOnly) return@mapNotNull null
        val values = match?.let { areaFeatures[it].properties }
        features[i].geometry to (features[i].properties.filterKeys { it in kept } + joined.associate { j -> prefix + j.name to (values?.get(j.name) ?: JsonNull) })
    }
    if (rows.isEmpty()) throw NoMatch("no point of $layer lies in an area of $areas")
    val added = importRows(project, own.geometry ?: "POINT", srs, fields + joined.map { Field(prefix + it.name, it.type) }, rows, name)
    val leftOut = features.size - rows.size
    val why = when {
        leftOut == 0 -> null
        noPosition > 0 && outside == 0 -> ToolResult.EMPTY
        else -> ToolResult.OUTSIDE
    }
    return Made(added, leftOut, why)
}

/** A failure: the layer has no field of that name. */
class MissingField(message: String) : Exception(message)

/**
 * Adds to [project] a new layer [name]: each saved feature of [layer] with
 * its values and those of the first saved feature of [other] (in its order)
 * whose [otherField] matches its [field] ([JoinIndex]: 1 matches "1" and
 * " 1.0 ", text "001" does not match text "1", 12D is no number), such as a
 * table of assay results joined to the sample points by sample number.
 * [other]'s fields but [otherField] are named as intersect names them
 * (样品表_品位, never over a field of [layer]) and are empty for a feature
 * with no match. [other]'s shapes are not used. In [layer]'s CRS. With [matchedOnly] a feature with no match is
 * left out and counted instead ([NoMatch] when none is left). Like an
 * imported layer it is saved at once and not undone.
 */
fun fieldJoinLayer(project: Project, layer: String, field: String, other: String, otherField: String, name: String, matchedOnly: Boolean): Made {
    val own = project.layerNamed(layer)
    project.layerNamed(other)
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val fields = project.editableFields(layer)
    if (fields.none { it.name == field }) throw MissingField("$layer has no field $field")
    val otherFields = project.editableFields(other)
    if (otherFields.none { it.name == otherField }) throw MissingField("$other has no field $otherField")
    val others = savedFeatures(project, other)
    val index = JoinIndex(others.map { it.properties[otherField] })
    val joined = otherFields.filter { it.name != otherField }
    val kept = fields.map { it.name }.toSet()
    val prefix = Shapes.prefixFor(other, joined.map { it.name }, kept)
    val features = savedFeatures(project, layer)
    val rows = features.mapNotNull { f ->
        LongWork.check()
        val match = index.first(f.properties[field])?.let { others[it].properties }
        if (match == null && matchedOnly) return@mapNotNull null
        f.geometry to (f.properties.filterKeys { it in kept } + joined.associate { j -> prefix + j.name to (match?.get(j.name) ?: JsonNull) })
    }
    if (rows.isEmpty()) throw NoMatch(if (features.isEmpty()) "$layer has no feature" else "no feature of $layer matches one of $other")
    val added = importRows(project, own.geometry ?: "GEOMETRY", srs, fields + joined.map { Field(prefix + it.name, it.type) }, rows, name)
    val leftOut = features.size - rows.size
    return Made(added, leftOut, if (leftOut > 0) ToolResult.NO_MATCH else null)
}
