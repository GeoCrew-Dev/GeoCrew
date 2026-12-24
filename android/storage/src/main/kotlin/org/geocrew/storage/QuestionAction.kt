package org.geocrew.storage

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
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
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.Templates
import org.geocrew.core.project.ask.Condition
import org.geocrew.core.project.ask.Figure
import org.geocrew.core.project.ask.Question
import org.geocrew.core.project.ask.Sum
import org.geocrew.core.project.ask.Tally

/**
 * Answers questions about the open project's features ([Tally]) and changes nothing: how many, of which kind, made today, the
 * nearest one. As the map shows them: unsaved edits count, what a layer's filter hides does not, and the answer says how many
 * that is. [here] gives where the phone is, null when it does not know; [now] its clock.
 */
class QuestionAction(private val workspace: Workspace, private val here: suspend () -> Pair<Double, Double>?, private val now: () -> ZonedDateTime = ZonedDateTime::now) : Action {
    override val spec = ActionSpec(
        ID, "Look up features",
        "Answers a question about the open project's features: how many (count), which, in groups, a sum or mean, the nearest. Leave out layer to ask all of them " +
            "(or all of one kind). where: conditions on fields, all to be met unless any is true. made: when they were added on this phone: today, yesterday, this_week, " +
            "this_month, a day (2026-12-24) or two (2026-12-01..2026-12-24). by: groups by a field, by day or by layer. what of a field, or of their length or area " +
            "(metres, square metres). near_me: the nearest to where the user stands first; near: to a longitude and latitude; order: by a field, down for the " +
            "greatest first. take: how many to name (5). The app shows the answer itself: do not repeat it",
        Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "properties": {
                "layer": {"type": "string"}, "kind": {"enum": ["point", "line", "area"]},
                "where": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["field", "is"], "properties": {
                    "field": {"type": "string"}, "is": {"enum": [${Condition.Op.entries.joinToString { "\"${it.sign}\"" }}]}, "value": {"type": "string"}}}},
                "any": {"type": "boolean"}, "made": {"type": "string"}, "by": {"type": "string"},
                "what": {"enum": ["sum", "mean", "min", "max"]}, "of": {"type": "string"},
                "near_me": {"type": "boolean"}, "near": {"type": "array", "items": {"type": "number"}},
                "order": {"type": "string"}, "down": {"type": "boolean"}, "take": {"type": "integer"}}}""",
        ).jsonObject,
        Risk.VIEW, Stability.PREVIEW,
        examples = listOf(
            """{"kind": "point", "made": "today"}""", """{"layer": "泉点", "near_me": true, "take": 1}""",
            """{"layer": "露头", "where": [{"field": "倾角", "is": ">", "value": "60"}]}""", """{"layer": "采样点", "by": "岩性", "what": "mean", "of": "品位"}""",
        ).map { Json.parseToJsonElement(it).jsonObject },
    )

    // Asked for something that is not there; the message says what is.
    private class Wrong(val code: String, message: String) : Exception(message)

    private class Asked(val layer: Project.Layer, val fields: List<Field>)

    override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        return try {
            ActionResult.Done(answer(project, params))
        } catch (e: Wrong) {
            ActionResult.Failed(e.code, e.message.orEmpty())
        }
    }

    private suspend fun answer(project: Project, p: JsonObject): JsonObject {
        fun flag(key: String) = (p[key] as? JsonPrimitive)?.booleanOrNull == true
        val where = (p["where"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { c ->
            val op = Condition.Op.of(c.text("is").orEmpty()) ?: throw Wrong(BAD, "there is no comparison ${c.text("is")}")
            Condition(c.text("field").orEmpty(), op, c.text("value").orEmpty()).also {
                if (it.value.isBlank() && op != Condition.Op.EMPTY && op != Condition.Op.FILLED) throw Wrong(BAD, "the condition on ${it.field} has no value: ask the user")
                if (!it.orders) throw Wrong(BAD, "\"${it.value}\" is neither a number nor a date (2026-12-24): nothing is greater or less than it")
            }
        }
        val any = flag("any")
        val figure = p.text("what")?.let { Figure(Figure.What.valueOf(it.uppercase()), p.text("of") ?: throw Wrong(BAD, "say of which field in \"of\", or length or area")) }
        if (figure?.turn != null && figure.what != Figure.What.MEAN) throw Wrong(BAD, "${figure.of} holds directions: they have a mean, but no sum, least or greatest")
        val by = p.text("by")
        val order = p.text("order")
        val near = if (flag("near_me")) here()?.let { Xy(it.first, it.second) } ?: throw Wrong(NO_POSITION, "the phone does not know where it is") else (p["near"] as? JsonArray)?.let { a ->
            val (x, y) = a.map { (it as? JsonPrimitive)?.doubleOrNull }.takeIf { it.size == 2 } ?: throw Wrong(BAD, "near is a longitude and a latitude")
            Xy(x ?: 999.0, y ?: 999.0).takeIf { it.x in -180.0..180.0 && it.y in -90.0..90.0 } ?: throw Wrong(BAD, "near is a longitude and a latitude, in degrees")
        }
        val needed = where.map { it.field } + listOfNotNull(figure?.of?.takeIf { it != Figure.LENGTH && it != Figure.AREA }, by?.takeIf { it != Question.DAY && it != Question.LAYER }, order)
        val asked = asked(project, p.text("layer"), p.text("kind"), needed, any && where.size > 1, where.map { it.field }.toSet())
        val question = Question(where, any, p.text("made")?.let(::days), by, figure, near, order, flag("down"), ((p["take"] as? JsonPrimitive)?.intOrNull ?: 5).coerceIn(0, MOST_ROWS))

        val zone = now().zone
        val tally = Tally(question, zone)
        var total = 0L
        var hidden = 0L
        val timed = question.days != null || by == Question.DAY
        // Only where a shape is asked of every feature are all of a page's taken to longitude and latitude, in one go.
        val shapes = near != null || order != null || figure?.of == Figure.LENGTH || figure?.of == Figure.AREA
        for (a in asked) {
            val layer = a.layer
            val numbers = a.fields.filter { it.type in NUMBERS }.map { it.name }.toSet()
            tally.layer(layer.name, { it in numbers }, naming(layer, a.fields))
            val made = if (timed) project.data { MadeTimes.of(it, layer.id) } + workspace.editing.addedAt(layer.name) else emptyMap()
            fun take(page: List<Feature>) {
                val srs = layer.srs
                fun placed(g: JsonObject?) = if (g == null || srs == null) null else runCatching { Crs.transform(listOf(g), srs, Crs.LONGITUDE_LATITUDE).single()?.takeIf(Crs::onEarth) }.getOrNull()
                val all = if (shapes && srs != null) runCatching { Crs.transform(page.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE) }.getOrNull() else null
                for ((i, f) in page.withIndex()) {
                    tally.take(f.fid, f.properties, made[f.fid]?.let(Instant::ofEpochMilli)) { if (all != null) all[i]?.takeIf(Crs::onEarth) else placed(f.geometry) }
                }
                total += page.size
            }
            val edited = if (workspace.editing.isModified(layer.name) && workspace.readable(project, layer.name)) workspace.editing.features(layer.name) else null
            if (edited != null) {
                val shown = LayerFilters.shown(project, layer.name, edited, saved = false)
                hidden += edited.size - shown.features.size
                take(shown.features)
            } else {
                // A filter that cannot be used lets everything through, as on the map.
                val kept = LayerFilters.of(project, layer.name)?.let { runCatching { LayerFilters.savedFids(project, layer.name) }.getOrNull() }
                project.data { ds ->
                    eachPage(ds, layer.name) { page ->
                        val shown = if (kept == null) page else page.filter { it.fid in kept }
                        hidden += page.size - shown.size
                        take(shown)
                    }
                }
            }
        }
        return told(question, tally, asked, total, hidden)
    }

    // The layers asked: the one named, or every one of its kind that has the fields the question needs.
    private fun asked(project: Project, name: String?, kind: String?, needed: List<String>, some: Boolean, conditions: Set<String>): List<Asked> {
        val layers = project.layers
        if (layers.isEmpty()) throw Wrong(NO_LAYER, "the project has no layers")
        fun fields(l: Project.Layer) = Asked(l, project.target(l.name).store.fields)
        fun lacks(a: Asked): List<String> = needed.filter { n -> a.fields.none { it.name == n } }.distinct()
        if (name != null) {
            val layer = layers.firstOrNull { it.name == name } ?: layers.singleOrNull { it.name.equals(name.trim(), ignoreCase = true) }
                ?: throw Wrong(NO_LAYER, "there is no layer \"$name\"; the layers are ${layers.joinToString { it.name }}")
            val a = fields(layer)
            lacks(a).firstOrNull()?.let { throw Wrong(NO_FIELD, "${layer.name} has no field \"$it\"; its fields are ${a.fields.joinToString { f -> f.name }}") }
            return listOf(a)
        }
        val word = mapOf("point" to "POINT", "line" to "LINE", "area" to "POLYGON")[kind]
        val open = layers.filter { word == null || word in it.geometry.orEmpty().uppercase() }
        if (open.isEmpty()) throw Wrong(NO_LAYER, "the project has no $kind layers")
        val all = open.map(::fields)
        val able = all.filter { a -> lacks(a).let { l -> l.isEmpty() || (some && l.all { it in conditions } && l.size < conditions.size) } }
        if (able.isEmpty()) throw Wrong(NO_FIELD, "no layer has ${needed.distinct().joinToString { "\"$it\"" }}; " + all.take(MOST_ROWS).joinToString("; ") { a -> "${a.layer.name} has ${a.fields.joinToString { f -> f.name }}" })
        return able
    }

    private fun naming(layer: Project.Layer, fields: List<Field>): String? {
        val names = fields.map { it.name }
        return Templates.byId(layer.template)?.column(Templates.NAME, names) ?: NAMES.firstNotNullOfOrNull { n -> names.firstOrNull { it.equals(n, ignoreCase = true) } } ?: fields.firstOrNull { it.type == FieldType.STRING }?.name
    }

    private fun days(said: String): ClosedRange<LocalDate> {
        val today = now().toLocalDate()
        fun day(s: String) = runCatching { LocalDate.parse(s.trim()) }.getOrNull() ?: throw Wrong(BAD, "\"$said\" is no day: today, yesterday, this_week, this_month, 2026-12-24 or 2026-12-01..2026-12-24")
        return when (said) {
            "today" -> today..today
            "yesterday" -> today.minusDays(1)..today.minusDays(1)
            "this_week" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))..today
            "this_month" -> today.withDayOfMonth(1)..today
            else -> if (".." in said) day(said.substringBefore(".."))..day(said.substringAfter("..")) else day(said).let { it..it }
        }.also { if (it.isEmpty()) throw Wrong(BAD, "the first day comes after the last") }
    }

    private fun told(q: Question, t: Tally, asked: List<Asked>, total: Long, hidden: Long): JsonObject = buildJsonObject {
        putJsonArray("layers") { asked.forEach { add(it.layer.name) } }
        put("count", t.all.count)
        put("total", total)
        if (hidden > 0) put("hidden", hidden)
        if (t.undated > 0) put("undated", t.undated)
        if (t.unread > 0) put("unread", t.unread)
        if (t.blank > 0) put("blank", t.blank)
        q.days?.let { put("from", it.start.toString()); put("to", it.endInclusive.toString()) }
        fun kotlinx.serialization.json.JsonObjectBuilder.figure(s: Sum) {
            val f = q.figure ?: return
            put("figure", s.of(f.what)?.let(::rounded) ?: JsonNull)
            put("numbers", s.numbers)
            s.agree?.let { put("agree", rounded(it)) }
        }
        figure(t.all)
        if (q.by != null) {
            val groups = if (q.by == Question.DAY) t.groups.entries.sortedBy { it.key ?: "9" } else t.groups.entries.sortedByDescending { it.value.count }
            putJsonArray("groups") {
                for ((value, s) in groups.take(MOST_GROUPS)) addJsonObject {
                    put("value", value)
                    put("count", s.count)
                    figure(s)
                }
            }
            if (groups.size > MOST_GROUPS) put("more_groups", groups.size - MOST_GROUPS)
        }
        putJsonArray("rows") {
            for (n in t.named()) addJsonObject {
                put("layer", n.layer)
                put("fid", n.fid)
                n.name?.let { put("name", it) }
                n.at?.let { put("longitude", BigDecimal(it.x).setScale(8, RoundingMode.HALF_UP)); put("latitude", BigDecimal(it.y).setScale(8, RoundingMode.HALF_UP)) }
                n.metres?.let { put("metres", rounded(it)) }
                n.azimuth?.let { put("azimuth", rounded(it)) }
                n.value?.let { put("value", it) }
            }
        }
        putJsonObject("fids") { for ((layer, fids) in t.fids) putJsonArray(layer) { fids.forEach { add(it) } } }
    }

    private fun rounded(v: Double): JsonElement = JsonPrimitive(BigDecimal(v).round(java.math.MathContext(12)).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it })

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    companion object {
        const val ID = "data.query"

        /** Failures: a layer or a field that is not there (the message names those that are), a question that makes no sense, and no position to measure from. */
        const val NO_LAYER = "no_such_layer"
        const val NO_FIELD = "no_such_field"
        const val BAD = "bad_question"
        const val NO_POSITION = "no_position_now"

        /** The most features an answer names, and groups it gives. */
        const val MOST_ROWS = 20
        const val MOST_GROUPS = 30

        private val NUMBERS = setOf(FieldType.INTEGER, FieldType.INTEGER64, FieldType.REAL)
        private val NAMES = listOf("点名", "名称", "名字", "编号", "点号", "Name", "No")
    }
}
