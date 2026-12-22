package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.LayerStore
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes

/** A failure: every group's planes dip about alike, one limb, so no hinge can be found. */
class OneLimb(message: String) : Exception(message)

/**
 * Adds to [project] a new layer [name] of points: the hinge of the fold
 * ([Planes.foldAxis]) the planes of fields [dipDirection] and [dip] of the
 * saved points of [layer] are limbs of, of all of them or of each value of
 * field [by], at the middle of them, with the value of [by], the number of
 * planes and the hinge's trend and plunge in fields count, trend and plunge
 * or 个数, 枢纽倾伏向 and 枢纽倾伏角 by the phone's language. A group of one
 * limb (its planes dipping about alike) or of one plane gets no point: its
 * planes are counted (one_limb), as are points with no plane (no_value),
 * lines and areas (not_point) and features with no place (empty). Throws
 * [OneLimb] when no group gets a hinge, [MissingField] for a field the layer
 * lacks, [NotPoints] for a layer with no points and [NothingToMeasure] when
 * no point has a plane.
 */
fun foldAxisLayer(project: Project, layer: String, dipDirection: String, dip: String, by: String?, name: String): Made {
    val g = grouped(project, layer, dipDirection, dip, by)
    val zh = chinese()
    val taken = listOfNotNull(by).toMutableSet()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val names = listOf(field("count", "个数"), field("trend", "枢纽倾伏向"), field("plunge", "枢纽倾伏角"))
    var oneLimb = 0
    val rows = g.groups.mapNotNull { (key, members) ->
        LongWork.check()
        val axis = Planes.foldAxis(members.map { it.second }).first
        if (axis == null) { oneLimb += members.size; return@mapNotNull null }
        val values: List<JsonElement> = listOf(JsonPrimitive(members.size), JsonPrimitive(axis.trend), JsonPrimitive(axis.plunge))
        val own: Map<String, JsonElement> = if (by != null) mapOf(by to (key?.let { JsonPrimitive(it) } ?: JsonNull)) else emptyMap()
        middleOf(members.map { it.first }, g.srs) to (own + names.zip(values).toMap())
    }
    if (rows.isEmpty()) throw OneLimb("the planes of $layer dip about alike: one limb, no hinge")
    val fields = listOfNotNull(g.by) + Field(names[0], FieldType.INTEGER) + names.drop(1).map { Field(it, FieldType.REAL) }
    val counts = mapOf(ToolResult.ONE_LIMB to oneLimb, ToolResult.NO_VALUE to g.noValue, ToolResult.NOT_POINT to g.notPoint, ToolResult.EMPTY to g.empty)
    return Made(importRows(project, "POINT", g.srs, fields, rows, name), counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}
