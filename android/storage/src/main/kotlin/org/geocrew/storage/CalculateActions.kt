package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.Templates
import org.geocrew.core.sync.Workspace as Rules

/**
 * The field calculator (ADR 0007): a field of a layer set to what an SQL
 * expression comes to for each feature, all of them, those the layer's filter
 * shows, or those picked. First a look at the first few and at how many it
 * cannot be worked out for and why ([PREVIEW]), then the change itself
 * ([CALCULATE]), an edit like any other: it waits for a save and is undone in
 * one step.
 */
class CalculateActions(private val workspace: Workspace) {
    val actions: List<Action> = listOf(
        Calculation(
            ActionSpec(
                PREVIEW, "Look at a calculation",
                "What an SQL expression comes to for the features of a layer of the open project, as edited, before a field is set to it: the first " +
                    "$SHOWN with their fid, name, value and, with field, what is there now (old); how many it is asked of (asked), how many get a new value (set), and of the rest " +
                    "how many for each reason (left): same when the field has that value already, empty when it comes to nothing, or, for that field, not_number, not_whole, out_of_range, not_option, " +
                    "not_date, not_yes_no; not_yours for a teammate's feature the team lets this member not edit, which is left as it is. of says which: all (unless given), filtered those the layer's filter shows, or fids. Changes nothing. " +
                    "expression.functions lists the functions it may use",
                PARAMS, Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"layer": "地层", "field": "面积", "expression": "round(area() / 1000000, 3)"}""")),
            ),
            change = false,
        ),
        Calculation(
            ActionSpec(
                CALCULATE, "Calculate field",
                "Sets field of a layer being edited to what an SQL expression comes to for each feature, as one step of the undo history; look first " +
                    "with $PREVIEW, which says the same of it. A feature it cannot be worked out for keeps the value it has, or with clear true loses it, and one that has the value already is not written; " +
                    "how many get a new value is set, and how many do not, by reason, left. It is an edit: it reaches the file when the layer is saved",
                CALCULATE_PARAMS, Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"layer": "地层", "field": "面积", "expression": "round(area() / 1000000, 3)", "of": "filtered"}""")),
            ),
            change = true,
        ),
    )

    private inner class Calculation(override val spec: ActionSpec, private val change: Boolean) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
            fun text(key: String) = (params[key] as? JsonPrimitive)?.contentOrNull
            val layer = text("layer")!!
            if (project.layers.none { it.name == layer }) return ActionResult.Failed(NO_LAYER, "there is no layer $layer")
            val name = text("field")
            val field = name?.let { n -> project.target(layer).store.fields.firstOrNull { it.name == n } ?: return ActionResult.Failed(AnalysisActions.NO_FIELD, "$layer has no field $n") }
            if (field?.type == FieldType.OTHER) return ActionResult.Failed(NOT_EDITABLE, "$name holds what cannot be edited here")
            val id = project.layers.single { it.name == layer }.id
            if (workspace.denies(project, id, Rules.EDIT_ROWS)) return ActionResult.Failed(READ_ONLY, "the team lets this member edit nothing of $layer")
            if (change && layer !in workspace.editing.layersBeingEdited) return ActionResult.Failed("not-editing", "layer $layer is not being edited")
            val fids = (params["fids"] as? JsonArray)?.mapTo(LinkedHashSet()) { it.jsonPrimitive.content.toDouble().toLong() }
            val values = try {
                calculated(project, layer, text("expression")!!, name, fids, filtered = fids == null && text("of") == FILTERED)
            } catch (e: BadCondition) {
                return ActionResult.Failed(e.code, e.message ?: "bad expression")
            } catch (e: BadFilter) {
                return ActionResult.Failed(Workspace.BAD_FILTER, e.message ?: "bad filter")
            }
            val others = workspace.notMine(project, id)
            val fitted = values.map { (fid, v, now) ->
                fid to when {
                    fid in others -> Fitting(null, Fitting.NOT_YOURS)
                    field != null -> Fitting.unless(now as? JsonPrimitive ?: Fitting.of(field, now).value, Fitting.of(field, v))
                    else -> Fitting(v?.let(::plain), if (v == null) Fitting.EMPTY else null)
                }
            }
            val clear = params["clear"] == JsonPrimitive(true)
            val undo = if (!change) null else {
                // Everything a feature loses or gets, in one step; what changes nothing is not written.
                val had = values.mapNotNullTo(HashSet()) { v -> v.fid.takeIf { v.now != null && v.now != JsonNull } }
                val now = fitted.filter { (fid, f) -> f.why == null || clear && fid in had && f.why != Fitting.NOT_YOURS && f.why != Fitting.SAME }
                    .associate { (fid, f) -> fid to JsonObject(mapOf(name!! to (f.value.takeIf { f.why == null } ?: JsonNull))) }
                if (now.isEmpty()) null else workspace.editing.setValues(layer, now)
            }
            val output = buildJsonObject {
                put("asked", fitted.size)
                put("set", fitted.count { it.second.value != null && it.second.why == null })
                putJsonObject("left") { for (why in Fitting.REASONS) fitted.count { it.second.why == why }.takeIf { it > 0 }?.let { put(why, it) } }
                if (!change) putJsonArray("first") {
                    for ((i, one) in fitted.take(SHOWN).withIndex()) addJsonObject {
                        val has = properties(project, layer, one.first)
                        put("fid", one.first)
                        Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, has.keys) }?.let { has[it] }?.takeIf { it !is JsonNull }?.let { put("name", it) }
                        // What it comes to is shown also when the field does not take it.
                        put("value", one.second.value ?: values[i].value?.let(::plain) ?: JsonNull)
                        one.second.why?.let { put("why", it) }
                        if (field != null) put("old", has[field.name] ?: JsonNull)
                    }
                }
            }
            return ActionResult.Done(output, undo)
        }
    }

    internal fun properties(project: Project, layer: String, fid: Long): JsonObject =
        (workspace.editing.feature(layer, fid) ?: project.target(layer).store.feature(fid))?.properties ?: JsonObject(emptyMap())

    private fun plain(v: Any): JsonPrimitive = if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString())

    /** What the expression comes to for a feature, and what it has in the field [now]: null for nothing, as SQLite has it or, where it is edited, as the edit does. */
    internal data class Worked(val fid: Long, val value: Any?, val now: Any?)

    /**
     * What [expression] comes to for each feature of [layer] as edited, with what it has in [field], by
     * fid, the new ones last: only [fids] of them when given, or with
     * [filtered] those the layer's filter lets through.
     */
    internal fun calculated(project: Project, layer: String, expression: String, field: String?, fids: Set<Long>?, filtered: Boolean): List<Worked> {
        LayerFilters.checkRule(project, layer, expression)
        if (filtered && LayerFilters.of(project, layer) != null && LayerFilters.usable(project, layer) == null) throw BadFilter(layer)
        val unsaved = workspace.editing.unsaved(layer)
        val ready = project.expressions.ready(layer, expression)
        val only = if (filtered) LayerFilters.usable(project, layer) else null
        val touched = unsaved?.touched.orEmpty()
        val found = ArrayList<Worked>()
        val was = field?.let(::identifier) ?: "NULL"
        fun read(from: String) {
            for (r in project.data { ds -> rows(ds, "SELECT (fid + 0) AS row_fid, quote($ready) AS v, quote($was) AS was FROM $from") }) r["row_fid"]?.toDoubleOrNull()?.toLong()?.let { fid -> if (fid !in touched && (fids == null || fid in fids)) found += Worked(fid, Expressions.unquoted(r["v"]), Expressions.unquoted(r["was"])) }
        }
        var last = Long.MIN_VALUE
        while (true) {
            LongWork.check()
            val page = "${identifier(layer)} WHERE fid > $last" + if (only == null) "" else " AND ($only)"
            val end = project.data { ds -> rows(ds, "SELECT MAX(f) AS f FROM (SELECT (fid + 0) AS f FROM $page ORDER BY fid LIMIT $PAGE)") }.firstOrNull()?.get("f")?.toDoubleOrNull()?.toLong() ?: break
            read("$page AND fid <= $end ORDER BY fid")
            last = end
        }
        if (unsaved == null || unsaved.features.isEmpty()) return found
        val shown = if (filtered) LayerFilters.shown(project, layer, unsaved).features.mapTo(HashSet()) { it.fid } else null
        val edited = unsaved.features.filter { (shown == null || it.fid in shown) && (fids == null || it.fid in fids) }
        val batches = LayerFilters.batches(project.target(layer).store.fields, edited)
        val more = ArrayList<Worked>()
        val has = edited.associate { it.fid to field?.let(it.properties::get) }
        project.expressions.on(layer, edited, batches, listOf(expression)) { (now) ->
            for (batch in batches) for (r in project.data { ds -> rows(ds, "SELECT (fid + 0) AS row_fid, quote($now) AS v FROM ($batch)") }) {
                r["row_fid"]?.toDoubleOrNull()?.toLong()?.let { more += Worked(it, Expressions.unquoted(r["v"]), has[it]) }
            }
        }
        val (new, changed) = more.partition { it.fid < 0 }
        return (found + changed).sortedBy { it.fid } + new.sortedByDescending { it.fid }
    }

    companion object {
        const val PREVIEW = "layer.field.calculate.preview"
        const val CALCULATE = "layer.field.calculate"

        const val NO_PROJECT = "no_project"
        const val NO_LAYER = "no_layer"
        const val NOT_EDITABLE = "not_editable"

        /** The team lets this member edit nothing of the layer; as an edit of one feature says it. */
        const val READ_ONLY = "read-only"

        /** Which features: those the layer's filter shows. */
        const val FILTERED = "filtered"

        /** How many features a look shows. */
        const val SHOWN = 5
        private const val PAGE = 5_000

        private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

        private const val WHAT = """"layer": {"type": "string"}, "field": {"type": "string"}, "expression": {"type": "string", "minLength": 1, "maxLength": 2000},
            "of": {"type": "string", "enum": ["all", "filtered"], "default": "all"}, "fids": {"type": "array", "items": {"type": "integer"}, "minItems": 1}"""
        private val PARAMS = json("""{"type": "object", "additionalProperties": false, "required": ["layer", "expression"], "properties": {$WHAT}}""")
        private val CALCULATE_PARAMS = json("""{"type": "object", "additionalProperties": false, "required": ["layer", "field", "expression"], "properties": {$WHAT, "clear": {"type": "boolean", "default": false}}}""")
    }
}
