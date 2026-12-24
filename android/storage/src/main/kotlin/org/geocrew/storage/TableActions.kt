package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Fitting
import org.geocrew.core.project.Functions
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.TableLook
import org.geocrew.core.project.TableReplace
import org.geocrew.core.project.Templates
import org.geocrew.core.sync.Workspace as Rules
import org.geocrew.nativelib.VectorDataset

/** How each layer's attribute table is laid out, in the project's own file, on this phone alone. */
internal object TableLooks {
    fun of(ds: VectorDataset, layerId: String): TableLook {
        if (!made(ds)) return TableLook()
        val text = rows(ds, "SELECT look FROM ${ProjectFormat.TABLES_TABLE} WHERE layer_id = ${quote(layerId)}").firstOrNull()?.get("look") ?: return TableLook()
        return TableLook.of(runCatching { Json.parseToJsonElement(text) }.getOrNull())
    }

    fun set(ds: VectorDataset, layerId: String, look: TableLook) {
        if (look == TableLook()) return forget(ds, layerId)
        ds.sql(ProjectFormat.TABLES_SCHEMA)
        ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.TABLES_TABLE} (layer_id, look) VALUES (${quote(layerId)}, ${quote(look.json().toString())})")
    }

    /** Field [from] is called [to] from now on: its column stays as it was. */
    fun renamed(ds: VectorDataset, layerId: String, from: String, to: String) {
        val look = of(ds, layerId)
        val now = look.renamed(from, to)
        if (now != look) set(ds, layerId, now)
    }

    fun forget(ds: VectorDataset, layerId: String) {
        if (made(ds)) ds.sql("DELETE FROM ${ProjectFormat.TABLES_TABLE} WHERE layer_id = ${quote(layerId)}")
    }

    private fun made(ds: VectorDataset) = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.TABLES_TABLE}'").isNotEmpty()
}

/**
 * The attribute table beyond its rows: how it is laid out ([LOOK]), and a
 * text in a field's values replaced by another, looked at first ([PREVIEW])
 * and then done ([REPLACE]), an edit undone in one step.
 */
class TableActions(private val workspace: Workspace) {
    private val calculate = CalculateActions(workspace)

    val actions: List<Action> = listOf(
        Look(),
        Replacing(
            ActionSpec(
                PREVIEW, "Look at a replacement",
                "What finding a text in the values of a field of a layer of the open project and putting another in its place would do, before it is done: how many features have it (asked), " +
                    "how many get a new value (set), how many do not and why (left, as $CALCULATE_PREVIEW says it), and the first few with their fid, name, value and what is there now (old). Changes nothing",
                PARAMS, Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "field": "岩性", "find": "灰岩", "with": "石灰岩", "whole": true}""")),
            ),
            change = false,
        ),
        Replacing(
            ActionSpec(
                REPLACE, "Find and replace",
                "Finds a text in the values of a field of a layer being edited and puts another in its place, as one step of the undo history; look first with $PREVIEW. " +
                    "find is taken as it stands, not as a pattern; whole takes only values that are it from end to end, ignore_case any case; with empty takes the text out, and a value of which nothing is left becomes empty. " +
                    "of says which features: all (unless given), filtered those the layer's filter shows, or fids. It is an edit: it reaches the file when the layer is saved",
                PARAMS, Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "field": "岩性", "find": "灰岩", "with": "石灰岩", "whole": true, "of": "filtered"}""")),
            ),
            change = true,
        ),
    )

    private inner class Look : Action {
        override val spec = ActionSpec(
            LOOK, "Table layout",
            "How the attribute table of a layer of the open project is laid out on this phone: the fields whose columns stay at the left (pinned) or are not shown (hidden), widths in dp, whether sums and means stand under it (totals), " +
                "the field its rows are grouped by (group) and what they are sorted by (sorts, each a column and whether it goes up). With look it is set so, at once and not undone; without, it is only told. It changes no data and is not synced",
            LOOK_PARAMS, Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "look": {"pinned": ["点名"], "hidden": ["fid"], "totals": true, "group": "岩性", "sorts": [{"column": "深度", "ascending": false}]}}""")),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(CalculateActions.NO_PROJECT, "no project is open")
            val name = params.getValue("layer").jsonPrimitive.content
            val id = project.layers.firstOrNull { it.name == name }?.id ?: return ActionResult.Failed(CalculateActions.NO_LAYER, "there is no layer $name")
            params["look"]?.let { look -> project.data { ds -> TableLooks.set(ds, id, TableLook.of(look)) } }
            return ActionResult.Done(buildJsonObject { put("look", project.data { ds -> TableLooks.of(ds, id) }.json()) })
        }
    }

    private inner class Replacing(override val spec: ActionSpec, private val change: Boolean) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(CalculateActions.NO_PROJECT, "no project is open")
            fun text(key: String) = (params[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val layer = text("layer")
            val id = project.layers.firstOrNull { it.name == layer }?.id ?: return ActionResult.Failed(CalculateActions.NO_LAYER, "there is no layer $layer")
            val name = text("field")
            val field = project.target(layer).store.fields.firstOrNull { it.name == name } ?: return ActionResult.Failed(AnalysisActions.NO_FIELD, "$layer has no field $name")
            // Yes and no, and a time kept in UTC, are not the texts they are shown as.
            if (field.type !in REPLACED) return ActionResult.Failed(CalculateActions.NOT_EDITABLE, "$name holds what is not replaced as text")
            if (workspace.denies(project, id, Rules.EDIT_ROWS)) return ActionResult.Failed(CalculateActions.READ_ONLY, "the team lets this member edit nothing of $layer")
            if (change && layer !in workspace.editing.layersBeingEdited) return ActionResult.Failed("not-editing", "layer $layer is not being edited")
            val replace = TableReplace(text("find"), text("with"), whole = params["whole"] == TRUE, sameCase = params["ignore_case"] != TRUE)
            val fids = (params["fids"] as? JsonArray)?.mapTo(LinkedHashSet()) { it.jsonPrimitive.content.toDouble().toLong() }
            val values = try {
                calculate.calculated(project, layer, identifier(name), name, fids, filtered = fids == null && text("of") == CalculateActions.FILTERED)
            } catch (e: BadFilter) {
                return ActionResult.Failed(Workspace.BAD_FILTER, e.message ?: "bad filter")
            }
            val others = workspace.notMine(project, id)
            // What has it, what stands there then (null for nothing left), and why that is not written.
            val found = values.mapNotNull { v ->
                val now = v.value?.takeUnless { it is JsonNull }?.let { written(it) } ?: return@mapNotNull null
                val to = replace.of(now) ?: return@mapNotNull null
                val fitting = when {
                    v.fid in others -> Fitting(null, Fitting.NOT_YOURS)
                    to == now -> Fitting(JsonPrimitive(to), Fitting.SAME)
                    to.isBlank() -> Fitting(null)
                    else -> Fitting.of(field, to)
                }
                Found(v.fid, now, to, fitting)
            }
            val undo = if (!change) null else {
                val set = found.filter { it.fitting.why == null }.associate { it.fid to JsonObject(mapOf(name to (it.fitting.value ?: JsonNull))) }
                if (set.isEmpty()) null else workspace.editing.setValues(layer, set)
            }
            return ActionResult.Done(
                buildJsonObject {
                    put("asked", found.size)
                    put("set", found.count { it.fitting.why == null })
                    putJsonObject("left") { for (why in Fitting.REASONS) found.count { it.fitting.why == why }.takeIf { it > 0 }?.let { put(why, it) } }
                    if (!change) putJsonArray("first") {
                        // Those that will not go through first: they are what is to be put right.
                        for (f in found.sortedBy { it.fitting.why == null || it.fitting.why == Fitting.SAME }.take(CalculateActions.SHOWN)) addJsonObject {
                            val has = calculate.properties(project, layer, f.fid)
                            put("fid", f.fid)
                            Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, has.keys) }?.let { has[it] }?.takeIf { it !is JsonNull }?.let { put("name", it) }
                            put("value", f.to)
                            f.fitting.why?.let { put("why", it) }
                            put("old", f.now)
                        }
                    }
                },
                undo,
            )
        }
    }

    private class Found(val fid: Long, val now: String, val to: String, val fitting: Fitting)

    // A value as the table shows it: a number as people write it.
    private fun written(v: Any): String = when (v) {
        is JsonPrimitive -> if (v.isString) v.content else v.content.toDoubleOrNull()?.takeIf { '.' in v.content || 'e' in v.content || 'E' in v.content }?.let(Functions::written) ?: v.content
        is Double -> Functions.written(v)
        is JsonElement -> v.toString()
        else -> v.toString()
    }

    companion object {
        const val LOOK = "layer.table"
        const val PREVIEW = "layer.field.replace.preview"
        const val REPLACE = "layer.field.replace"

        /** The kinds of values that are found and replaced as the texts they are shown as. */
        private val REPLACED = setOf(FieldType.STRING, FieldType.INTEGER, FieldType.INTEGER64, FieldType.REAL, FieldType.DATE)
        private const val CALCULATE_PREVIEW = CalculateActions.PREVIEW
        private val TRUE = JsonPrimitive(true)

        private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

        private val PARAMS = json(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "find", "with"], "properties": {
                "layer": {"type": "string"}, "field": {"type": "string"}, "find": {"type": "string", "minLength": 1, "maxLength": 2000}, "with": {"type": "string", "maxLength": 2000},
                "whole": {"type": "boolean", "default": false}, "ignore_case": {"type": "boolean", "default": false},
                "of": {"type": "string", "enum": ["all", "filtered"], "default": "all"}, "fids": {"type": "array", "items": {"type": "integer"}, "minItems": 1}}}""",
        )
        private val LOOK_PARAMS = json(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "look": {"type": "object", "additionalProperties": false, "properties": {
                "pinned": {"type": "array", "items": {"type": "string"}}, "hidden": {"type": "array", "items": {"type": "string"}}, "widths": {"type": "object"}, "totals": {"type": "boolean"}, "group": {"type": "string"},
                "sorts": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["column"], "properties": {"column": {"type": "string"}, "ascending": {"type": "boolean"}}}}}}}}""",
        )
    }
}
