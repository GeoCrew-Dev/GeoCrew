package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import org.geocrew.core.geology.AngleFields
import org.geocrew.core.geology.Bearings
import org.geocrew.core.geology.Distribution
import org.geocrew.core.geology.Highs
import org.geocrew.core.geology.NetData
import org.geocrew.core.geology.Readings
import org.geocrew.core.geology.Rose
import org.geocrew.core.geology.Samples
import org.geocrew.core.geology.Summary
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.Planes

/**
 * What the figures of a layer (stereonet, rose diagram, statistics; ADR
 * 0027) come to, in numbers and with nothing drawn or changed: by the same
 * sums, of the same features as the figures' pages, those the layer's filter
 * shows and with edits not saved.
 */
class FigureActions(workspace: Workspace) {
    private val features = workspace.actions.single { it.spec.id == Workspace.FEATURES }

    val actions: List<Action> = SPECS.map { FigureAction(it) }

    private inner class FigureAction(override val spec: ActionSpec) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val layer = params.getValue("layer").jsonPrimitive.content
            // In longitude and latitude, for the bearings of lines.
            val read = features.run(caller, buildJsonObject { put("layer", layer); put("filtered", true); put("srs", Crs.LONGITUDE_LATITUDE) })
            if (read !is ActionResult.Done) return read
            val collection = read.output.jsonObject
            val fields = (collection["fields"] as? JsonArray).orEmpty().map { it.jsonObject }
            val names = fields.mapNotNull { Values.text(it["name"]) }
            for (p in FIELD_PARAMS) params.text(p)?.let { if (it !in names) return ActionResult.Failed(AnalysisActions.NO_FIELD, "$layer has no field $it") }
            val only = (params["fids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }?.toSet()
            val given = Values.features(collection, only)
            val attitude = Attitudes.of(fields.map { (Values.text(it["name"]) ?: "") to Values.text(it["type"]) })
            return when (spec.id) {
                ORIENTATIONS -> orientations(given, params, attitude)
                DIRECTIONS -> directions(given, params, attitude)
                else -> numbers(given, params)
            }
        }
    }

    private fun orientations(features: List<JsonObject>, p: JsonObject, attitude: Pair<String, String>?): ActionResult {
        val trend = p.text("trend")
        val plunge = p.text("plunge")
        if ((trend == null) != (plunge == null)) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "trend and plunge go together")
        val lines = if (trend != null && plunge != null) AngleFields(trend, plunge) else null
        // The layer's own fields count unless only lines are asked for.
        val direction = p.text("direction") ?: attitude?.first?.takeIf { lines == null || p.text("dip") != null }
        val dip = p.text("dip") ?: attitude?.second?.takeIf { direction != null }
        val planes = if (direction != null && dip != null) AngleFields(direction, dip, p.strike(direction)) else null
        if (planes == null && lines == null) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "direction and dip, or trend and plunge, name the fields the directions are in")
        val by = p.text("by")
        val data = NetData(Readings.of(features, planes, lines, by), by != null)
        if (data.readings.items.isEmpty()) return ActionResult.Failed(AnalysisActions.NO_VALUES, "no feature has a direction in these fields")
        return ActionResult.Done(
            buildJsonObject {
                put("empty", data.readings.blank)
                put("no_direction", data.readings.wrong)
                putJsonArray("groups") {
                    for (g in data.groups) addJsonObject {
                        if (by != null) put("value", g.name)
                        put("planes", g.planes.size)
                        put("lines", g.lines.size)
                        g.meanPlane?.let { m -> putJsonObject("mean_plane") { put("dip_direction", m.plane.dipDirection?.let(::rounded) ?: JsonNull); put("dip", rounded(m.plane.dip)); spread(m) } }
                        val line = g.line
                        val meanLine = g.meanLine
                        if (line != null && meanLine != null) putJsonObject("mean_line") { put("trend", rounded(line.trend)); put("plunge", rounded(line.plunge)); spread(meanLine) }
                        val (axis, why) = g.axis
                        if (axis != null) putJsonObject("fold_axis") { put("trend", rounded(axis.trend)); put("plunge", rounded(axis.plunge)) }
                        if (g.planes.isNotEmpty() && why != null) put("no_fold_axis", if (why == Planes.NoAxis.TOO_FEW) "fewer than two planes" else "the planes dip about alike: one limb")
                    }
                }
            },
        )
    }

    private fun directions(features: List<JsonObject>, p: JsonObject, attitude: Pair<String, String>?): ActionResult {
        val of = p.text("of") ?: "strike"
        val classes = (p["classes"] as? JsonPrimitive)?.intOrNull ?: 10
        if (classes !in CLASSES) return ActionResult.Failed(AnalysisActions.OUT_OF_RANGE, "classes is one of $CLASSES")
        val field = p.text("field") ?: attitude?.first?.takeIf { of == "strike" || of == "dip" }
        if (of != "lines" && field == null) return ActionResult.Failed(AnalysisActions.NOT_PICKED, "field names the field of directions")
        val dip = attitude?.takeIf { it.first == field }?.second
        val read = when (of) {
            "lines" -> Bearings.ofLines(features)
            "strike" -> Bearings.ofField(features, field!!, turned = if (p.strike(field)) 0.0 else 90.0, dip = dip)
            "dip" -> Bearings.ofField(features, field!!, turned = if (p.strike(field)) 90.0 else 0.0, dip = dip)
            else -> Bearings.ofField(features, field!!)
        }
        if (read.items.isEmpty()) return ActionResult.Failed(if (of == "lines") AnalysisActions.NOT_LINES else AnalysisActions.NO_VALUES, "there is no direction to count")
        val axial = when (of) { "strike" -> true; "dip" -> false; else -> (p["both_ends"] as? JsonPrimitive)?.booleanOrNull ?: true }
        val rose = Rose(read.items, classes, axial, byLength = of == "lines" && (p["by_length"] as? JsonPrimitive)?.booleanOrNull != false)
        return ActionResult.Done(
            buildJsonObject {
                put("count", rose.count)
                put("empty", read.blank)
                put("no_direction", read.wrong)
                put("level", read.level)
                put("both_ends", axial)
                put("mean", rose.mean?.let(::rounded) ?: JsonNull)
                put("strength", figure(rose.strength))
                put("chance", rose.chance?.let(::figure) ?: JsonNull)
                putJsonArray("shares") {
                    rose.amounts.indices.filter { rose.amounts[it] > 0 }.forEach { k ->
                        addJsonObject { put("from", k * classes); put("to", (k + 1) * classes); put("percent", figure(rose.share(k))); put("features", rose.ids[k].size) }
                    }
                }
            },
        )
    }

    private fun numbers(features: List<JsonObject>, p: JsonObject): ActionResult {
        val x = p.getValue("field").jsonPrimitive.content
        val y = p.text("other")
        val log = p.flag("log")
        val by = p.text("by")
        val s = Samples.of(features, x, y, by, log)
        if (s.items.isEmpty()) return ActionResult.Failed(AnalysisActions.NO_VALUES, "no feature has the numbers asked for")
        fun JsonObjectBuilder.sum(v: List<Double>): Double? {
            val sum = Summary(v)
            put("numbers", sum.count)
            put("mean", said(sum.mean, log))
            put("sd", sum.sd?.let(::figure) ?: JsonNull)
            put("min", said(sum.min, log))
            put("lower_quartile", said(sum.quantile(0.25), log))
            put("median", said(sum.quantile(0.5), log))
            put("upper_quartile", said(sum.quantile(0.75), log))
            put("max", said(sum.max, log))
            put("high_above", sum.high?.let { said(it, log) } ?: JsonNull)
            return sum.high
        }
        return ActionResult.Done(
            buildJsonObject {
                put("empty", s.blank)
                put("no_number", s.wrong)
                put("not_positive", s.notPositive)
                var highX: Double? = null
                var highY: Double? = null
                putJsonObject("field") { highX = sum(s.items.map { it.x }) }
                if (y != null) {
                    putJsonObject("other") { highY = sum(s.items.map { it.y }) }
                    put("correlation", Distribution.correlation(s.items)?.let(::figure) ?: JsonNull)
                }
                if (by != null) putJsonArray("groups") {
                    for ((value, items) in s.items.groupBy { it.group }.entries.sortedByDescending { it.value.size }.take(MOST_GROUPS)) addJsonObject { put("value", value); sum(items.map { it.x }) }
                }
                val high = Highs(highX, highY).let { h -> s.items.filter(h::has) }
                put("high", high.size)
                putJsonArray("high_fids") { high.take(MOST_FIDS).forEach { add(it.id) } }
            },
        )
    }

    companion object {
        const val ORIENTATIONS = "figure.orientations"
        const val DIRECTIONS = "figure.directions"
        const val NUMBERS = "figure.numbers"

        private val CLASSES = listOf(5, 10, 15)
        private const val MOST_GROUPS = 50
        private const val MOST_FIDS = 200

        // The parameters that name fields of the layer.
        private val FIELD_PARAMS = listOf("direction", "dip", "trend", "plunge", "by", "field", "other")

        private fun spec(id: String, name: String, description: String, params: String, example: String) =
            ActionSpec(id, name, description, Json.parseToJsonElement(params).jsonObject, Risk.VIEW, Stability.PREVIEW, inputs = listOf("vector"), examples = listOf(Json.parseToJsonElement(example).jsonObject))

        private const val WHICH = "of the features of [layer] that its filter shows, with edits not saved, or only [fids] of them. "

        val SPECS: List<ActionSpec> = listOf(
            spec(
                ORIENTATIONS, "Means of planes and lines",
                "Changes nothing: what the planes and lines $WHICH" +
                    "come to, as under a stereonet: for each value of field [by] (one group without it) how many, the mean plane and mean line with Fisher's k and " +
                    "the 95% cone alpha95, and the axis the planes fold about or why there is none. Planes are in fields [direction] (the dip direction, or with strike true the " +
                    "strike, the dip to its right; by default as the field's name says) and [dip], by default the layer's own; lines in [trend] and [plunge]. Degrees from true north. Features with nothing filled in " +
                    "(empty) and with something that is no direction (no_direction) are counted",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string"}, "direction": {"type": "string"}, "strike": {"type": "boolean"}, "dip": {"type": "string"},
                    "trend": {"type": "string"}, "plunge": {"type": "string"}, "by": {"type": "string"}, "fids": {"type": "array", "items": {"type": "integer"}}}}""",
                """{"layer": "野外点", "by": "地层"}""",
            ),
            spec(
                DIRECTIONS, "Directions counted round the compass",
                "Changes nothing: how the directions $WHICH" +
                    "spread, as in a rose diagram, in classes of [classes] degrees (5, 10 or 15): with [of] strike (the default) the strikes and with dip the dip directions of the planes whose dip " +
                    "direction is in [field] (the layer's own by default; strike says that it holds strikes, by default as its name says), with field the numbers of [field], with lines the bearing of every straight piece of the lines, by length unless by_length is false. " +
                    "both_ends (true) takes a direction and its opposite as one, for strikes and joints; false for flow. Gives the share of each class, the mean direction, its strength from 0 (every way alike) to 1, " +
                    "and chance, how likely directions at random would gather as much (Rayleigh; above 0.05 nothing stands out)",
                """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {
                    "layer": {"type": "string"}, "of": {"type": "string", "enum": ["strike", "dip", "field", "lines"], "default": "strike"}, "field": {"type": "string"}, "strike": {"type": "boolean"},
                    "both_ends": {"type": "boolean", "default": true}, "by_length": {"type": "boolean", "default": true}, "classes": {"type": "integer", "default": 10},
                    "fids": {"type": "array", "items": {"type": "integer"}}}}""",
                """{"layer": "断层", "of": "lines", "classes": 10}""",
            ),
            spec(
                NUMBERS, "What numbers come to, and which stand out",
                "Changes nothing: what the numbers in field [field] $WHICH" +
                    "come to: mean, sample standard deviation, quartiles, and high_above, the mean and two standard deviations, with how many lie above it (high) and their fids (the first $MOST_FIDS). With [other] a second " +
                    "field too, with Pearson's correlation, and a feature high in either counts; with [by] also for each of the $MOST_GROUPS commonest values of that field. log takes logarithms first, as for geochemistry: the mean is then the " +
                    "geometric mean, and sd is in powers of ten. Text that is no plain number, such as <0.05, is counted (no_number) and left out",
                """{"type": "object", "additionalProperties": false, "required": ["layer", "field"], "properties": {
                    "layer": {"type": "string"}, "field": {"type": "string"}, "other": {"type": "string"}, "by": {"type": "string"}, "log": {"type": "boolean", "default": false},
                    "fids": {"type": "array", "items": {"type": "integer"}}}}""",
                """{"layer": "土样", "field": "As", "log": true}""",
            ),
        )

        // A tenth of a degree is finer than any compass.
        private fun rounded(v: Double) = JsonPrimitive(Math.round(v * 10) / 10.0)

        private fun figure(v: Double) = JsonPrimitive(Numbers.significant(v, 4).toDouble())

        private fun said(v: Double, log: Boolean) = JsonPrimitive(Distribution.said(v, log).toDouble())

        private fun JsonObjectBuilder.spread(m: Planes.Mean) {
            m.k?.let { put("k", figure(it)) }
            m.alpha95?.let { put("alpha95", rounded(it)) }
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotEmpty() }

        // Whether field [name] holds strikes: as asked for, else as its name says.
        private fun JsonObject.strike(name: String): Boolean = (this["strike"] as? JsonPrimitive)?.booleanOrNull ?: Attitudes.isStrike(name)

        private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    }
}
