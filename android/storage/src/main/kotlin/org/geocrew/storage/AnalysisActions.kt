package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.action.ToolResult

/**
 * The analysis tools (ADR 0017): each makes a new layer of the open project
 * from saved features (or a raster), saved at once and not undone, as an
 * imported layer is. Each is only an algorithm and its [ActionSpec]; its form
 * is drawn from the spec's parameters (with the x- keys [ToolForm] reads)
 * and its menu group is in [GROUPS]. Each gives the project as
 * project.current describes it, with the new layer's name, how many features
 * were left out of it and why ([ToolResult]).
 */
class AnalysisActions(private val workspace: Workspace) {
    val actions: List<Action> = SPECS.map { spec -> Tool(spec) { p -> run(spec.id, p) } }

    private fun run(id: String, p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
        for (key in LAYER_KEYS) {
            val layer = (p[key] as? JsonPrimitive)?.contentOrNull ?: continue
            if (project.layers.none { it.name == layer }) return ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            if (workspace.editing.isModified(layer)) return ActionResult.Failed(UNSAVED, "save or discard the edits of $layer first")
        }
        val made = try {
            when (id) {
                BUFFER -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    val metres = p.getValue("metres").jsonPrimitive.double
                    if (!(metres >= MIN_METRES && metres <= MAX_BUFFER_METRES)) {
                        return ActionResult.Failed(OUT_OF_RANGE, "metres is at least $MIN_METRES and at most ${MAX_BUFFER_METRES.toInt()}")
                    }
                    bufferLayer(project, layer, metres, p.text("name") ?: "${layer}_buffer")
                }
                CLIP -> {
                    val layer = p.getValue("layer").jsonPrimitive.content
                    clipLayer(project, layer, p.getValue("area").jsonPrimitive.content, p.text("name") ?: "${layer}_clip")
                }
                else -> return ActionResult.Failed(NO_TOOL, "there is no tool $id")
            }
        } catch (e: TooWide) {
            return ActionResult.Failed(TOO_WIDE, e.message ?: "too wide")
        } catch (e: NothingToMeasure) {
            return ActionResult.Failed(NOTHING, e.message ?: "nothing to work on")
        } catch (e: NotAreas) {
            return ActionResult.Failed(NOT_AREAS, e.message ?: "no areas")
        } catch (e: NothingInside) {
            return ActionResult.Failed(NOTHING_INSIDE, e.message ?: "nothing inside")
        } catch (e: NoCrs) {
            return ActionResult.Failed(NO_CRS, e.message ?: "no CRS")
        }
        return ActionResult.Done(JsonObject(workspace.about() + result(made)))
    }

    private class Tool(override val spec: ActionSpec, private val body: (JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        const val BUFFER = "analysis.buffer"
        const val CLIP = "analysis.clip"

        /** The shortest distance a tool takes, in metres: GDAL is given distances to the millimetre. */
        const val MIN_METRES = 0.001

        /** The menu's groups of tools: lay layers over each other, change shapes, check them, count and sum, heights, geology. */
        const val OVERLAY = "overlay"
        const val GEOMETRY = "geometry"
        const val CHECK = "check"
        const val STATISTICS = "statistics"
        const val ELEVATION = "elevation"
        const val GEOLOGY = "geology"
        val GROUP_ORDER = listOf(OVERLAY, GEOMETRY, CHECK, STATISTICS, ELEVATION, GEOLOGY)

        /**
         * Failure codes: no project, no such layer or tool, unsaved edits, a
         * number out of range, nothing to work on, too wide to measure, no
         * CRS, a layer to clip by with no areas, nothing within the areas.
         */
        const val NO_PROJECT = "no_project"
        const val NO_LAYER = "no_layer"
        const val NO_TOOL = "no_tool"
        const val UNSAVED = "unsaved"
        const val OUT_OF_RANGE = "out_of_range"
        const val NOTHING = "nothing"
        const val TOO_WIDE = "too_wide"
        const val NO_CRS = "no_crs"
        const val NOT_AREAS = "not_areas"
        const val NOTHING_INSIDE = "nothing_inside"

        // The parameters that name a layer, checked before any tool runs.
        private val LAYER_KEYS = listOf("layer", "area")

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        private fun spec(id: String, name: String, description: String, params: String, example: String) =
            ActionSpec(id, name, description, schema(params), Risk.EDIT, Stability.PREVIEW, examples = listOf(schema(example)))

        /** Every tool's spec, in the menu's order, with no project needed to read them (for the form's names, say). */
        val SPECS: List<ActionSpec> = listOf(
            spec(
                BUFFER, "Buffer",
                "Adds a layer of areas: the saved features of [layer], each grown by [metres] all round (a point a circle, a line a band, " +
                    "an area wider), keeping their values, named [name] (numbered when taken; the layer's name and _buffer unless given). " +
                    "Measured in metres around the middle of the layer's features; refused (too_wide) when the layer reaches more than " +
                    "500 km from there. Features with no shape are left out. The layer may have no unsaved edits",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "metres": {"type": "number", "x-unit": "m", "minimum": $MIN_METRES, "maximum": ${MAX_BUFFER_METRES.toInt()}, "default": 100},
                    "name": {"type": "string"}}}""",
                """{"layer": "野外点", "metres": 100, "name": "野外点_缓冲100米"}""",
            ),
            spec(
                CLIP, "Clip",
                "Adds a layer: the saved features of [layer] that lie within the saved areas of [area], cut at their edges, keeping " +
                    "their values, named [name] (numbered when taken; the layer's name and _clip unless given). Only the areas of [area] " +
                    "clip; refused (not_areas) when it has none, and (nothing_inside) when nothing lies within. Features with no shape " +
                    "are left out. Neither layer may have unsaved edits",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "area"], "properties": {
                    "layer": {"type": "string", "x-layer": "vector"},
                    "area": {"type": "string", "x-layer": "area"},
                    "name": {"type": "string"}}}""",
                """{"layer": "断层", "area": "工作区", "name": "工作区内的断层"}""",
            ),
        )

        /** Each tool's menu group. */
        val GROUPS: Map<String, String> = mapOf(BUFFER to GEOMETRY, CLIP to OVERLAY)

        private fun result(made: Made): Map<String, JsonPrimitive> = buildMap {
            put(ToolResult.LAYER, JsonPrimitive(made.layer.name))
            put(ToolResult.LEFT_OUT, JsonPrimitive(made.leftOut))
            made.why?.let { put(ToolResult.WHY, JsonPrimitive(it)) }
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}
