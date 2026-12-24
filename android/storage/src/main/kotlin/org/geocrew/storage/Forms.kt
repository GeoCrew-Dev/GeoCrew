package org.geocrew.storage

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.Unsaved
import org.geocrew.core.project.FieldRule
import org.geocrew.core.project.Filters
import org.geocrew.core.project.Fitting
import org.geocrew.core.project.LayerForm
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.Templates

/**
 * What a layer's form fills in for a new feature and asks of every one
 * (ADR 0004, [LayerForm]), worked out for one feature being written. Nothing
 * here keeps a value from being saved: a field's type, range and options do that.
 */
internal object Forms {
    /** The rules of [layer]'s fields, by field name. */
    fun rules(project: Project, layer: String): Map<String, FieldRule> {
        val id = project.layers.firstOrNull { it.name == layer }?.id ?: return emptyMap()
        val rules = LayerForm.rules(project.forms[id]).ifEmpty { return emptyMap() }
        return project.fieldIds(layer).mapNotNull { (name, field) -> rules[field]?.let { name to it } }.toMap()
    }

    /**
     * What a new feature of [layer] gets, by field name: with [given] what it
     * has already, which stays, and [geometry] in the layer's CRS, for the
     * expressions to go by. The expressions last, each with all the others and
     * those before it. [me] is this member's nickname, [mine] who counts as this
     * member. What there is nothing for, or nothing the field takes, is left out.
     */
    fun defaults(project: Project, layer: String, given: JsonObject, geometry: JsonObject?, unsaved: Unsaved?, me: String?, mine: Set<String>, now: Instant = Instant.now()): Map<String, JsonPrimitive> {
        val rules = rules(project, layer).filterValues { it.default != null }
        if (rules.isEmpty()) return emptyMap()
        val fields = project.target(layer).store.fields
        val made = LinkedHashMap<String, JsonPrimitive>()
        val last by lazy { lastAdded(project, layer, unsaved, mine)?.properties }
        fun has(field: Field) = (given[field.name] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
        val (worked, plain) = fields.filter { it.name in rules && !has(it) }.partition { rules.getValue(it.name).default!!.kind == FieldRule.Kind.EXPR }
        for (f in plain) {
            val default = rules.getValue(f.name).default!!
            val value: JsonPrimitive? = when (default.kind) {
                FieldRule.Kind.NOW -> time(f, now)
                FieldRule.Kind.ME -> me?.let { Fitting.of(f, it).value }
                FieldRule.Kind.LAST -> (last?.get(f.name) as? JsonPrimitive)?.takeIf { it !is JsonNull && f.accepts(it) }
                else -> Fitting.of(f, default.text).value
            }
            value?.let { made[f.name] = it }
        }
        for (f in worked) {
            val feature = Feature(NEW, geometry, JsonObject(given + made))
            val value = runCatching { worth(project, layer, feature, rules.getValue(f.name).default!!.text) }.onFailure { if (it is LongWork.Stopped) throw it }.getOrNull()
            Fitting.of(f, value).value?.let { made[f.name] = it }
        }
        return made
    }

    // The time as field [f] keeps it: as the form's own pickers write it, and in a text field as people do.
    private fun time(f: Field, now: Instant): JsonPrimitive? {
        val here = LocalDateTime.ofInstant(now, java.time.ZoneId.systemDefault())
        return when (f.type) {
            FieldType.DATE -> JsonPrimitive(LocalDate.from(here).toString())
            FieldType.DATETIME -> JsonPrimitive(now.truncatedTo(ChronoUnit.SECONDS).toString())
            FieldType.STRING -> JsonPrimitive(here.format(TIME))
            else -> null
        }?.takeIf(f::accepts)
    }

    /** The feature added to [layer] last by one of [mine]: one not saved yet, or the saved one with the highest number, a teammate's left out. */
    private fun lastAdded(project: Project, layer: String, unsaved: Unsaved?, mine: Set<String>): Feature? {
        unsaved?.features.orEmpty().filter { it.fid < 0 }.minByOrNull { it.fid }?.let { return it }
        val id = project.layers.first { it.name == layer }.id
        val fid = project.data { ds ->
            val gone = unsaved?.touched.orEmpty() - unsaved?.features.orEmpty().map { it.fid }.toSet()
            val not = ArrayList<String>()
            if (gone.isNotEmpty()) not += "fid NOT IN (${gone.joinToString()})"
            if (Outbox.linked(ds) && rows(ds, "SELECT name FROM pragma_table_info(${quote(ProjectFormat.ROWS_TABLE)}) WHERE name = 'owner'").isNotEmpty()) {
                not += "fid NOT IN (SELECT fid FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = ${quote(id)} AND owner IS NOT NULL AND owner NOT IN (${(mine + "").joinToString { quote(it) }}))"
            }
            rows(ds, "SELECT MAX(fid + 0) AS f FROM ${identifier(layer)}" + if (not.isEmpty()) "" else not.joinToString(" AND ", " WHERE ")).firstOrNull()?.get("f")?.toDoubleOrNull()?.toLong()
        } ?: return null
        return unsaved?.features?.firstOrNull { it.fid == fid } ?: project.target(layer).store.feature(fid)
    }

    /** One thing about a feature that is not as its layer asks: in field [field], [what] of [FormActions.REQUIRED], [FormActions.UNIQUE] and [FormActions.NOT_MET]; the [message] to say, or for a repeated value which feature has it, [like]. */
    data class Broken(val field: String, val what: String, val message: String? = null, val like: String? = null)

    /** What of feature [f] is not as [layer] asks, in the fields' order. A condition the layer cannot use asks nothing. */
    fun broken(project: Project, layer: String, f: Feature, unsaved: Unsaved?): List<Broken> {
        val rules = rules(project, layer)
        if (rules.isEmpty()) return emptyList()
        val found = ArrayList<Broken>()
        for (field in project.target(layer).store.fields) {
            val rule = rules[field.name] ?: continue
            val value = (f.properties[field.name] as? JsonPrimitive)?.takeUnless { it is JsonNull || it.isString && it.content.isBlank() }
            if (rule.required && value == null) found += Broken(field.name, FormActions.REQUIRED)
            if (rule.unique && value != null) sameAs(project, layer, field, value, f.fid, unsaved)?.let { found += Broken(field.name, FormActions.UNIQUE, like = it) }
            val check = rule.check ?: continue
            if (LayerFilters.missing(project, layer, check) != null) continue
            val met = runCatching { worth(project, layer, f, check) }.onFailure { if (it is LongWork.Stopped) throw it }.getOrNull()
            // As SQLite takes a value for a condition: nought is no, and so is a word that is no number.
            val no = when (met) {
                null -> false
                is String -> (LEADING.find(met)?.value?.toDoubleOrNull() ?: 0.0) == 0.0
                else -> (met as Number).toDouble() == 0.0
            }
            if (no) found += Broken(field.name, FormActions.NOT_MET, rule.message)
        }
        return found
    }

    // What another feature of [layer] with [value] in [field] is called, blank when that is the value itself or it has no name yet; null when there is none.
    private fun sameAs(project: Project, layer: String, field: Field, value: JsonPrimitive, fid: Long, unsaved: Unsaved?): String? {
        val number = field.type == FieldType.INTEGER || field.type == FieldType.INTEGER64 || field.type == FieldType.REAL
        val text = value.content.trim().lowercase()
        val exact = if (number) (value.longOrNull ?: value.doubleOrNull ?: return null).toString() else ""
        fun same(other: JsonPrimitive?): Boolean = when {
            other == null || other is JsonNull -> false
            number -> value.longOrNull?.let { n -> other.longOrNull?.let { it == n } } ?: (other.doubleOrNull != null && other.doubleOrNull == value.doubleOrNull)
            else -> other.content.trim().lowercase() == text
        }
        val edited = unsaved?.features.orEmpty().firstOrNull { it.fid != fid && same(it.properties[field.name] as? JsonPrimitive) }
        val other = edited ?: run {
            val name = identifier(field.name)
            val skip = (unsaved?.touched.orEmpty() + fid).joinToString()
            // SQLite makes only a to z small: enough to find most, and what it finds is looked at again here.
            val wanted = if (number) "$name = $exact" else "lower(trim($name)) IN (${setOf(text, value.content.trim().map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")).joinToString { quote(it) }})"
            val at = project.data { ds -> rows(ds, "SELECT (fid + 0) AS f FROM ${identifier(layer)} WHERE $wanted AND fid NOT IN ($skip) LIMIT 1") }.firstOrNull()?.get("f")?.toDoubleOrNull()?.toLong()
            at?.let { project.target(layer).store.feature(it) }
        } ?: return null
        val named = Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, other.properties.keys) }
        if (named == field.name) return ""
        val name = named?.let { (other.properties[it] as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.contentOrNull }
        // The number one not saved yet goes by here is nothing anybody sees.
        return name?.takeIf { it.isNotBlank() } ?: if (other.fid >= 0) "#${other.fid}" else ""
    }

    /** What [expression] comes to for [f], a feature of [layer] as it stands in hand: null, a Long, a Double or a String. */
    private fun worth(project: Project, layer: String, f: Feature, expression: String): Any? {
        if (';' in expression) return null
        val batches = LayerFilters.batches(project.target(layer).store.fields, listOf(f))
        return project.expressions.on(layer, listOf(f), batches, listOf(expression)) { (ready) ->
            project.data { ds -> rows(ds, "SELECT quote($ready) AS v FROM (${batches.single()})") }.firstOrNull()?.get("v").let(Expressions::unquoted)
        }
    }

    /** The fid a feature not added yet goes by here; ones added and not saved have their own below nought. */
    const val NEW = -1_000_000_000_000L
    private val TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
    private val LEADING = Regex("""^\s*[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?""")
}

/**
 * The rules of a layer's form (ADR 0004): setting one ([Workspace.FIELD_RULE]), what a new
 * feature gets by them ([DEFAULTS]) and what of a feature is not as they ask
 * ([CHECK]), for the form to show and the AI to go by. [me] is what the team
 * calls this phone's member, and who they are there.
 */
class FormActions(private val workspace: Workspace, private val me: (project: String) -> Pair<String?, String>? = { null }) {
    val actions: List<Action> = listOf(
        FormAction(
            ActionSpec(
                Workspace.FIELD_RULE, "Set field rule",
                "Sets what the form does with a field of a layer of the open project, in place of what it did: default is what a new feature gets there, kind now (the time), me (this member's nickname in the team), " +
                    "last (as the feature added before), value (with the value) or expr (with an SQL expression, which may use the functions expression.functions lists); required asks for a value; unique for one no other feature has; " +
                    "check, an SQL condition on the fields, for one that meets it, message being what to say when it does not. These are said in the form and keep nothing from being saved. With only layer and field, no rule. " +
                    "A team's shared layer has it for everybody. Saved at once, not undone",
                RULE_PARAMS, Risk.EDIT, Stability.PREVIEW,
                examples = listOf(json("""{"layer": "野外点", "field": "倾角", "required": true, "check": "\"倾角\" <= 90", "message": "倾角不会超过 90"}"""), json("""{"layer": "野外点", "field": "日期", "default": {"kind": "now"}}""")),
            ),
        ) { project, p -> set(project, p) },
        FormAction(
            ActionSpec(
                DEFAULTS, "New feature's values",
                "What the form fills in for a new feature of a layer of the open project ($FIELD_RULE): values by field, for feature.add to be given with the rest. With the geometry it is to have (in the layer's CRS, or in srs) and the " +
                    "values known already, which stay and which expressions may go by. Changes nothing",
                DEFAULTS_PARAMS, Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "values": {"点名": "D001"}}""")),
            ),
        ) { project, p ->
            val layer = p.layer()
            val who = me(project.id)
            val mine = setOfNotNull(who?.second, Outbox.ME)
            val made = Forms.defaults(project, layer, p["values"] as? JsonObject ?: NONE, geometry(project, layer, p), workspace.editing.unsaved(layer), who?.first, mine)
            ActionResult.Done(buildJsonObject { putJsonObject("values") { for ((name, value) in made) put(name, value) } })
        },
        FormAction(
            ActionSpec(
                CHECK, "Check a feature",
                "What of a feature of a layer of the open project is not as the layer's fields ask ($FIELD_RULE), as broken: field, what (required, unique, check), message for a condition, like for a repeated value, naming the feature that has it. " +
                    "Of the feature with fid as edited, with values, and geometry (in the layer's CRS, or in srs), in place of its own; without fid of a new one. Changes nothing",
                CHECK_PARAMS, Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "fid": 12, "values": {"倾角": 95}}""")),
            ),
        ) { project, p ->
            val layer = p.layer()
            val fid = (p["fid"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong()
            val had = if (fid == null) null else workspace.editing.feature(layer, fid) ?: project.target(layer).store.feature(fid) ?: return@FormAction ActionResult.Failed("not_found", "$layer has no feature $fid")
            val feature = Feature(fid ?: Forms.NEW, if ("geometry" in p) geometry(project, layer, p) else had?.geometry, JsonObject(had?.properties.orEmpty() + (p["values"] as? JsonObject).orEmpty()))
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("broken") {
                        for (b in Forms.broken(project, layer, feature, workspace.editing.unsaved(layer))) addJsonObject {
                            put("field", b.field)
                            put("what", b.what)
                            b.message?.let { put("message", it) }
                            b.like?.let { put("like", it) }
                        }
                    }
                },
            )
        },
    )

    private fun set(project: Project, p: JsonObject): ActionResult {
        val layer = p.layer()
        val name = p.text("field")!!
        val field = project.target(layer).store.fields.firstOrNull { it.name == name } ?: return ActionResult.Failed(AnalysisActions.NO_FIELD, "$layer has no field $name")
        val own = project.layers.single { it.name == layer }
        val id = project.fieldIds(layer)[name]
        if (id == null || field.type == FieldType.OTHER) return ActionResult.Failed(CalculateActions.NOT_EDITABLE, "$name holds what cannot be edited here")
        val rule = FieldRule.of(JsonObject(p - "layer" - "field"))
        val default = rule?.default
        if ("default" in p && default == null) return ActionResult.Failed(BAD_DEFAULT, "a default of kind value or expr says which")
        if (default?.kind == FieldRule.Kind.VALUE) Fitting.of(field, default.text).why?.let { return ActionResult.Failed(it, "$name does not take ${default.text}") }
        if (default?.kind == FieldRule.Kind.NOW && field.type !in TIMES || default?.kind == FieldRule.Kind.ME && field.type != FieldType.STRING) return ActionResult.Failed(BAD_DEFAULT, "a ${field.type.name.lowercase()} field does not take that")
        for ((expression, where) in listOf(default?.takeIf { it.kind == FieldRule.Kind.EXPR }?.text to "default: ", rule?.check to IN_CHECK)) {
            try {
                LayerFilters.checkRule(project, layer, expression ?: continue)
            } catch (e: BadCondition) {
                return ActionResult.Failed(e.code, where + (e.message ?: "bad expression"))
            }
        }
        val had = project.forms[own.id]
        val now = LayerForm.with(had, id, rule)
        if (now != (had ?: NONE)) {
            project.setForm(own.id, now)
            project.records { Outbox.recordLayer(it, own.id, Outbox.FORM, if (now.isEmpty()) JsonNull else now) }
        }
        return ActionResult.Done(buildJsonObject { put("layer", layer); put("field", name); put("rule", rule?.json() ?: JsonNull) })
    }

    // The geometry in [p] in [layer]'s CRS; null for none, or one that is nowhere in it.
    private fun geometry(project: Project, layer: String, p: JsonObject): JsonObject? {
        val g = p["geometry"] as? JsonObject ?: return null
        val from = p.text("srs") ?: return g
        val to = project.layers.first { it.name == layer }.srs ?: return g
        return if (Crs.same(from, to)) g else Crs.transform(listOf(g), from, to).single()
    }

    private inner class FormAction(override val spec: ActionSpec, private val work: (Project, JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(CalculateActions.NO_PROJECT, "no project is open")
            val layer = params.layer()
            if (project.layers.none { it.name == layer }) return ActionResult.Failed(CalculateActions.NO_LAYER, "there is no layer $layer")
            return work(project, params)
        }
    }

    companion object {
        const val DEFAULTS = "form.defaults"
        const val CHECK = "form.check"

        /** What of a feature is not as asked: no value, one another feature has too, a condition not met. */
        const val REQUIRED = "required"
        const val UNIQUE = "unique"
        const val NOT_MET = "check"

        /** How the message of a rule refused for its condition, and not its default, begins. */
        const val IN_CHECK = "check: "

        /** A default the field cannot have: the time in a number field, say, or a value that was not given. */
        const val BAD_DEFAULT = "bad_default"

        private val FIELD_RULE = Workspace.FIELD_RULE
        private val NONE = JsonObject(emptyMap())
        private val TIMES = setOf(FieldType.DATE, FieldType.DATETIME, FieldType.STRING)

        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.layer() = text("layer")!!
        private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

        private const val LAYER = """"layer": {"type": "string"}"""
        private const val EXPRESSION = """{"type": "string", "minLength": 1, "maxLength": 2000}"""
        private const val GIVEN = """"values": {"type": "object"}, "geometry": {"description": "a GeoJSON geometry, or null"}, "srs": {"type": "string"}"""
        private val RULE_PARAMS = json(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"], "properties": {$LAYER, "field": {"type": "string"},
                "default": {"type": "object", "additionalProperties": false, "required": ["kind"], "properties": {"kind": {"enum": ["now", "me", "last", "value", "expr"]}, "value": {"type": "string", "maxLength": 2000}, "expr": $EXPRESSION}},
                "required": {"type": "boolean"}, "unique": {"type": "boolean"}, "check": $EXPRESSION, "message": {"type": "string", "maxLength": 200}}}""",
        )
        private val DEFAULTS_PARAMS = json("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$LAYER, $GIVEN}}""")
        private val CHECK_PARAMS = json("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$LAYER, "fid": {"type": "integer"}, $GIVEN}}""")
    }
}
