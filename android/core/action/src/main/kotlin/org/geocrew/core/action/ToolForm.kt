package org.geocrew.core.action

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/**
 * A layer of the open project as a tool's form offers it: its [name], what
 * its features are ([shape]) and its [fields]; with a filter on, how many
 * features it lets through ([filtered]), or that it cannot be used
 * ([badFilter]): a tool works only on those it lets through.
 */
data class FormLayer(
    val name: String,
    val shape: Shape,
    val fields: List<FormField> = emptyList(),
    val filtered: Int? = null,
    val badFilter: Boolean = false,
) {
    /** What a layer holds: points, lines, areas, any of them (a GEOMETRY table), no geometry, a raster of heights (one band of numbers), or any other raster, a picture. */
    enum class Shape { POINT, LINE, AREA, MIXED, TABLE, DEM, IMAGE }

    companion object {
        /** The shape of a vector layer by its OGR geometry type (Point, MultiLineString, Geometry and so on). */
        fun shapeOf(geometry: String?): Shape {
            val g = geometry?.uppercase()?.removePrefix("MULTI").orEmpty()
            return when {
                g.startsWith("POINT") -> Shape.POINT
                g.startsWith("LINESTRING") -> Shape.LINE
                g.startsWith("POLYGON") -> Shape.AREA
                g.isEmpty() || g == "NONE" -> Shape.TABLE
                else -> Shape.MIXED
            }
        }

        /**
         * A vector layer as project.current lists it ([layer]: name,
         * geometry) with its fields as layer.info gives them ([info]: fields,
         * each with a name and a type; filtered, with a filter on, or
         * filter_broken); fields of integer, integer64 or real hold numbers. Null when [layer] has no name.
         */
        fun of(layer: JsonObject, info: JsonObject?): FormLayer? {
            val name = (layer["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() } ?: return null
            val fields = (info?.get("fields") as? JsonArray).orEmpty().mapNotNull { f ->
                val o = f as? JsonObject ?: return@mapNotNull null
                val field = (o["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                FormField(field, (o["type"] as? JsonPrimitive)?.contentOrNull?.lowercase() in NUMBER_TYPES)
            }
            return FormLayer(
                name, shapeOf((layer["geometry"] as? JsonPrimitive)?.contentOrNull), fields,
                filtered = (info?.get("filtered") as? JsonPrimitive)?.intOrNull,
                badFilter = (info?.get("filter_broken") as? JsonPrimitive)?.booleanOrNull == true,
            )
        }

        private val NUMBER_TYPES = setOf("integer", "integer64", "real")
    }
}

/**
 * What a tool came to, as its dialog tells it: the new [layer]'s name, and how
 * many features were left out of it ([leftOut]) and why ([why], one of the
 * codes here or another a tool gives); [more] further layers made besides
 * it; [estimate] when its positions are only estimated (a conversion PROJ
 * can only estimate). Tools give it as {"layer", "left_out", "why"} besides
 * the project as project.current describes it, whose words these must not
 * take ("layers" is the project's list), a tool that makes several layers
 * names them all in "new_layers", and "estimate": true says the last;
 * [savedOnly] ("saved_only") when the layer has unsaved edits, which did not go along;
 * [teammates] ("teammates_left_out") how many more features were left out
 * for being teammates' ([TEAMMATE]), beside the [leftOut] of another reason;
 * [torn] ("torn") when the layer lies across the edge of a place its datum is
 * known in, and is in two pieces there.
 */
data class ToolResult(
    val layer: String?,
    val leftOut: Int,
    val why: String?,
    val more: Int = 0,
    val estimate: Boolean = false,
    val figures: List<Pair<String, String>> = emptyList(),
    val common: List<Pair<String, Int>> = emptyList(),
    val savedOnly: Boolean = false,
    val teammates: Int = 0,
    val torn: Boolean = false,
) {
    companion object {
        /** Figures a tool that makes no layer gives, by name in the order given, each as text (field statistics, say). */
        const val FIGURES = "figures"

        /** The most common values a tool found, each with its count. */
        const val COMMON = "common"

        const val LAYER = "layer"
        const val LAYERS = "new_layers"
        const val ESTIMATE = "estimate"
        const val TORN = "torn"
        const val SAVED_ONLY = "saved_only"
        const val LEFT_OUT = "left_out"
        const val WHY = "why"
        const val TEAMMATES = "teammates_left_out"

        /** Left out for having no geometry, or an empty one. */
        const val EMPTY = "empty"

        /** Left out for having no number in the field the tool works by. */
        const val NO_VALUE = "no_value"

        /** Left out as a point or a line where the tool takes only areas. */
        const val NOT_AREA = "not_area"

        /** Left out as lying in no area of the layer it was looked up in. */
        const val OUTSIDE = "outside"

        /** Left out as matching no feature of the layer it was joined to. */
        const val NO_MATCH = "no_match"

        /** Left out as a line or an area where the tool takes only points. */
        const val NOT_POINT = "not_point"

        /** Left out as a point at the same spot as one before it. */
        const val SAME_SPOT = "same_spot"

        /** Left out as points all on one line or one spot, which no area goes round. */
        const val FLAT = "flat"

        /** Left out as a point or an area where the tool takes only lines. */
        const val NOT_LINE = "not_line"

        /** Left out as the only point of its group, which makes no line. */
        const val ALONE = "alone"

        /** Left out as a line that does not end where it starts, so it closes round no area. */
        const val NOT_CLOSED = "not_closed"

        /** Left out for having nothing in the field the tool works by (text or number). */
        const val BLANK = "blank"

        /** Left out for a position PROJ cannot take to the CRS asked for. */
        const val NOT_TRANSFORMED = "not_transformed"

        /** Not copied: every area of the feature was under the size asked for. */
        const val SMALL = "small"

        /** Not copied: the same as a feature before it. */
        const val DUPLICATE = "duplicate"

        /** Left out for a line shorter than the distance asked for. */
        const val SHORT = "short"

        /** Left out of the values for lying off the raster: kept with the value empty. */
        const val OFF_RASTER = "off_raster"

        /** Left out of the values for lying on a pixel with no data: kept with the value empty. */
        const val NO_DATA = "no_data"

        /** Left out of a fold's hinge for being one limb: planes that all dip about alike hold no one line. */
        const val ONE_LIMB = "one_limb"

        /** Not copied: a teammate's, of whose features the team lets this member keep none. */
        const val TEAMMATE = "teammate"

        /** Not repaired: a line of one spot or an area with no width. */
        const val NO_SIZE = "no_size"

        /**
         * The result of a tool run with [params] that gave [output]: the
         * layer it names, or else the name it was asked to make, unless it
         * gave figures and so made none; no count below one, and no reason
         * with none left out.
         */
        fun of(output: JsonElement?, params: JsonObject): ToolResult {
            val o = output as? JsonObject
            fun text(from: JsonObject?, key: String) = (from?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
            fun counted(key: String): Int {
                val count = (o?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                return if (count != null && count >= 1 && count <= Int.MAX_VALUE) count.toInt() else 0
            }
            val leftOut = counted(LEFT_OUT)
            val made = (o?.get(LAYERS) as? JsonArray).orEmpty().count { (it as? JsonPrimitive)?.isString == true }
            fun said(key: String) = (o?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
            val figures = (o?.get(FIGURES) as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { k to it.content } }
            val common = (o?.get(COMMON) as? JsonArray).orEmpty().mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                val value = text(c, "value") ?: return@mapNotNull null
                val n = (c["count"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it > 0 } ?: return@mapNotNull null
                value to n
            }
            return ToolResult(
                text(o, LAYER) ?: text(params, "name").takeIf { figures.isEmpty() }, leftOut, if (leftOut > 0) text(o, WHY) else null, (made - 1).coerceAtLeast(0), said(ESTIMATE),
                figures, common, said(SAVED_ONLY), counted(TEAMMATES), said(TORN),
            )
        }
    }
}

/** A field of a [FormLayer]: its name and whether it holds numbers. */
data class FormField(val name: String, val number: Boolean)

/**
 * The form of a tool, made from its action's parameters (ADR 0017): one
 * [Slot] for each property of [ActionSpec.params], in their order, with what
 * it may take of [layers]. Besides JSON Schema's type, enum, default,
 * minimum, maximum, exclusiveMinimum and exclusiveMaximum, a property may say
 * (keys [Schema.check] leaves alone):
 * - "x-layer": a layer of the project, one of point, line, area, vector (any
 *   of the three), line_or_area, dem or raster (any, a picture too);
 * - "x-layers": several layers of one of those kinds, an array of their names
 *   ("minItems" at least);
 * - "x-field-of": a field of the layer that the named parameter is, with
 *   "x-field-type" number or text to take only those, and "x-field-names" the
 *   names (in lower case) it usually has: a required one opens on a field of
 *   such a name, and is left for the user when the layer has none, where any
 *   other field would give a wrong answer that looks right;
 * - "x-unit": the unit of a number, m, m2 (square metres) or deg;
 * - "x-crs": true for a CRS, as GDAL reads one (EPSG:4547, WKT, a PROJ string);
 * - "x-filter-of": a condition on the features of the layer that the named
 *   parameter is, an SQLite expression as a layer's filter is; the form always
 *   wants one, where the action may be told in another way;
 * - "x-hidden": true for what no form asks (features picked by hand, say);
 * - "x-when": {"other parameter": ["value", ...], ...}: the parameter counts
 *   only while each parameter named has one of its values (or, left empty, a
 *   default among them). Then it shows and the tool cannot do without it,
 *   unless "x-optional" is true; at other times it is not there at all,
 *   whatever is typed in it ([shown]). [told] says this to a model.
 *
 * A form opened for something already chosen, a layer say, is [given] it by
 * name: it asks for none of those, and passes them on; one given as null is
 * neither asked for nor passed on.
 *
 * What the form holds is text for each slot, as typed or picked; [params]
 * gives the action's parameters once every slot is right.
 */
class ToolForm(val spec: ActionSpec, private val layers: List<FormLayer>, private val given: Map<String, JsonElement?> = emptyMap()) {
    /** One parameter of the action: [name] as the schema has it; [required] when the action cannot do without it. */
    sealed interface Slot {
        val name: String
        val required: Boolean
    }

    /** A layer of one of [kind]'s shapes (x-layer). */
    data class LayerSlot(override val name: String, override val required: Boolean, val kind: String) : Slot

    /** Several layers of one of [kind]'s shapes, [least] of them or more (x-layers): its text is their names, a line each, in the order picked. */
    data class LayersSlot(override val name: String, override val required: Boolean, val kind: String, val least: Int) : Slot

    /** A field of the layer that slot [of] holds; only number or text fields with [type]; usually one of [names]. Without those, one [guessed] opens on the first. */
    data class FieldSlot(
        override val name: String,
        override val required: Boolean,
        val of: String,
        val type: String?,
        val names: List<String> = emptyList(),
        val guessed: Boolean = true,
    ) : Slot

    /** One of [options] (enum), each as the action takes it. */
    data class ChoiceSlot(override val name: String, override val required: Boolean, val options: List<JsonPrimitive>) : Slot

    /** A number, a whole one when [whole], in [unit], within the limits the schema gives. */
    data class NumberSlot(
        override val name: String,
        override val required: Boolean,
        val whole: Boolean,
        val unit: String?,
        val minimum: Double? = null,
        val maximum: Double? = null,
        val above: Double? = null,
        val below: Double? = null,
    ) : Slot

    /** On or off. */
    data class SwitchSlot(override val name: String, override val required: Boolean) : Slot

    /** A CRS, picked from PROJ's (x-crs); its text is as GDAL reads it. */
    data class CrsSlot(override val name: String, override val required: Boolean) : Slot

    /** A condition on the features of the layer that slot [of] holds, an expression on its fields (x-filter-of). */
    data class FilterSlot(override val name: String, val of: String) : Slot {
        override val required: Boolean get() = true
    }

    /** Any text, such as the new layer's name. */
    data class TextSlot(override val name: String, override val required: Boolean) : Slot

    /** What is wrong with a slot's text. */
    enum class Problem { MISSING, NOT_A_NUMBER, NOT_WHOLE, TOO_SMALL, TOO_LARGE, NOT_OFFERED }

    private val properties: Map<String, JsonObject> = (spec.params["properties"] as? JsonObject).orEmpty()
        .mapNotNull { (k, v) -> (v as? JsonObject)?.let { k to it } }.toMap()
    private val needed: Set<String> = (spec.params["required"] as? JsonArray).orEmpty().mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.contentOrNull }

    /** Every parameter's slot, those that do not count just now among them ([shown]). */
    val slots: List<Slot> = properties.filter { (name, s) -> name !in given && !s.flag("x-hidden") }
        .map { (name, s) -> slotOf(name, s, name in needed || "x-when" in s && !s.flag("x-optional")) }

    private fun slotOf(name: String, s: JsonObject, required: Boolean): Slot {
        val type = s.text("type")
        s.text("x-layer")?.let { return LayerSlot(name, required, it) }
        s.text("x-layers")?.let { return LayersSlot(name, required, it, s.number("minItems")?.toInt() ?: 1) }
        s.text("x-filter-of")?.let { return FilterSlot(name, it) }
        s.text("x-field-of")?.let {
            val names = (s["x-field-names"] as? JsonArray).orEmpty().mapNotNull { n -> (n as? JsonPrimitive)?.contentOrNull }
            return FieldSlot(name, required, it, s.text("x-field-type"), names, guessed = "x-when" !in s)
        }
        if (s.flag("x-crs")) return CrsSlot(name, required)
        // A choice that has a default always has a value: it is never cleared.
        (s["enum"] as? JsonArray)?.let { values -> return ChoiceSlot(name, required || "default" in s, values.mapNotNull { it as? JsonPrimitive }) }
        return when (type) {
            "number", "integer" -> NumberSlot(
                name, required, whole = type == "integer", unit = s.text("x-unit"),
                minimum = s.number("minimum"), maximum = s.number("maximum"),
                above = s.number("exclusiveMinimum"), below = s.number("exclusiveMaximum"),
            )
            "boolean" -> SwitchSlot(name, required)
            else -> TextSlot(name, required)
        }
    }

    /** The slots that count with what [values] has (x-when), in their order: those to show, and to take parameters from. */
    fun shown(values: Map<String, String>): List<Slot> = slots.filter { shown(it.name, values, HashSet()) }

    // One that hangs on a slot not shown is not shown either; [asked] keeps two that hang on each other from asking for ever.
    private fun shown(name: String, values: Map<String, String>, asked: MutableSet<String>): Boolean =
        !asked.add(name) || whenOf(properties[name]).all { (other, wanted) ->
            val now = (given[other] as? JsonPrimitive)?.contentOrNull ?: values[other]?.trim()?.ifEmpty { null } ?: (properties[other]?.get("default") as? JsonPrimitive)?.contentOrNull
            now in wanted && shown(other, values, asked)
        }

    /** The layers [slot] may take: those of its kind, in the project's order. */
    fun layersFor(slot: LayerSlot): List<String> = layers.filter { fits(slot.kind, it.shape) }.map { it.name }

    /** The layers [slot] may take: those of its kind, in the project's order. */
    fun layersFor(slot: LayersSlot): List<String> = layers.filter { fits(slot.kind, it.shape) }.map { it.name }

    /** The layer picked in [slot], as [values] has it; null while none that it takes is. */
    fun picked(slot: LayerSlot, values: Map<String, String>): FormLayer? = layers.firstOrNull { it.name == values[slot.name] && fits(slot.kind, it.shape) }

    /** The fields [slot] may take, of the layer [values] has for its layer slot; none while no layer is picked. */
    fun fieldsFor(slot: FieldSlot, values: Map<String, String>): List<String> {
        val layer = values[slot.of]?.let { picked -> layers.firstOrNull { it.name == picked } } ?: return emptyList()
        return layer.fields.filter {
            when (slot.type) {
                NUMBER -> it.number
                TEXT -> !it.number
                else -> true
            }
        }.map { it.name }
    }

    /**
     * The form as it opens: each slot's default, a required layer the first
     * that fits and no slot before it has (none when there is no other), a required field the first of its layer's (or of its usual
     * names), a required choice its first option, a switch off.
     */
    fun start(): Map<String, String> {
        val values = LinkedHashMap<String, String>()
        val taken = given.values.mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.contentOrNull }
        for (slot in slots) {
            val default = properties[slot.name]?.get("default") as? JsonPrimitive
            val v = when (slot) {
                is LayerSlot -> default?.contentOrNull?.takeIf { it in layersFor(slot) }
                    ?: if (slot.required) layersFor(slot).firstOrNull { it !in taken || slot.kind == DEM || slot.kind == RASTER } else null
                is FieldSlot -> null // once its layer is in
                is FilterSlot, is LayersSlot -> null // for the user to say
                is ChoiceSlot -> default?.takeIf { it in slot.options }?.content ?: if (slot.required) slot.options.firstOrNull()?.content else null
                is NumberSlot -> default?.takeIf { !it.isString }?.content
                is SwitchSlot -> (default?.booleanOrNull ?: false).toString()
                is CrsSlot, is TextSlot -> default?.contentOrNull
            }
            if (v != null) values[slot.name] = v
            if (v != null && slot is LayerSlot && slot.kind != DEM && slot.kind != RASTER) taken += v
        }
        return change(values)
    }

    /** The fields a condition in [slot] may name, of the layer [values] has for its layer slot; none while no layer is picked. */
    fun fieldsOf(slot: FilterSlot, values: Map<String, String>): List<FormField> =
        values[slot.of]?.let { picked -> layers.firstOrNull { it.name == picked } }?.fields.orEmpty()

    /** [values] once [text] is typed or picked in slot [name]: another layer takes the conditions on the one before with it. */
    fun put(values: Map<String, String>, name: String, text: String): Map<String, String> {
        val gone = if (values[name] == text) emptyList() else slots.filterIsInstance<FilterSlot>().filter { it.of == name }.map { it.name }
        return change(values + (name to text) - gone.toSet())
    }

    /**
     * What was filled in on this form before the project's layers changed
     * under it (a team's sync brought something in), as far as it still goes:
     * a layer no longer there is left to be picked again, never swapped for another, and what
     * was said of it goes with it.
     */
    fun keep(values: Map<String, String>): Map<String, String> {
        val gone = slots.filterIsInstance<LayerSlot>().filter { slot -> values[slot.name]?.let { it !in layersFor(slot) } == true }.map { it.name }
        val said = slots.filter { (it is FieldSlot && it.of in gone) || (it is FilterSlot && it.of in gone) }.map { it.name }
        val several = slots.filterIsInstance<LayersSlot>().mapNotNull { slot -> values[slot.name]?.let { slot.name to names(it).filter { n -> n in layersFor(slot) }.joinToString("\n") } }
        return change(values - gone.toSet() - said.toSet() + several)
    }

    /**
     * [values] once its layers are as they are: a field no longer of its
     * layer's goes, and a required one takes the layer's first, or the first of
     * its usual names and nothing without one. One that counts only at times
     * (x-when) and has no usual names is left for the user to pick.
     */
    fun change(values: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap(values)
        for (slot in slots.filterIsInstance<FieldSlot>()) {
            val offered = fieldsFor(slot, out)
            val now = out[slot.name]
            if (now == null || now !in offered) {
                val first = when {
                    !slot.required -> null
                    slot.names.isEmpty() -> if (slot.guessed) offered.firstOrNull() else null
                    else -> offered.firstOrNull { it.trim().lowercase() in slot.names }
                }
                if (first == null) out.remove(slot.name) else out[slot.name] = first
            }
        }
        return out
    }

    /** What is wrong with [slot] as [values] has it, or null when it is right. */
    fun problem(slot: Slot, values: Map<String, String>): Problem? {
        val text = values[slot.name]?.trim().orEmpty()
        if (text.isEmpty()) return if (slot.required && slot !is SwitchSlot) Problem.MISSING else null
        return when (slot) {
            is LayerSlot -> if (text in layersFor(slot)) null else Problem.NOT_OFFERED
            is FieldSlot -> if (text in fieldsFor(slot, values)) null else Problem.NOT_OFFERED
            is LayersSlot -> names(text).let { picked -> if (picked.size < slot.least) Problem.MISSING else if (layersFor(slot).containsAll(picked)) null else Problem.NOT_OFFERED }
            is ChoiceSlot -> if (slot.options.any { it.content == text }) null else Problem.NOT_OFFERED
            is NumberSlot -> {
                val n = numberOf(text) ?: return Problem.NOT_A_NUMBER
                when {
                    slot.whole && n % 1.0 != 0.0 -> Problem.NOT_WHOLE
                    slot.minimum != null && n < slot.minimum -> Problem.TOO_SMALL
                    slot.above != null && n <= slot.above -> Problem.TOO_SMALL
                    slot.maximum != null && n > slot.maximum -> Problem.TOO_LARGE
                    slot.below != null && n >= slot.below -> Problem.TOO_LARGE
                    else -> null
                }
            }
            is SwitchSlot -> if (text == "true" || text == "false") null else Problem.NOT_OFFERED
            is CrsSlot, is FilterSlot, is TextSlot -> null
        }
    }

    /** The action's parameters from [values], or null while any slot shown is wrong. A slot left empty, or not [shown], is left out. */
    fun params(values: Map<String, String>): JsonObject? {
        val shown = shown(values)
        if (shown.any { problem(it, values) != null }) return null
        val out = LinkedHashMap<String, JsonElement>()
        for ((name, value) in given) if (value != null) out[name] = value
        for (slot in shown) {
            val text = values[slot.name]?.trim().orEmpty()
            if (text.isEmpty()) continue
            out[slot.name] = when (slot) {
                is NumberSlot -> numberOf(text)!!.let { if (slot.whole) JsonPrimitive(it.toLong()) else JsonPrimitive(it) }
                is SwitchSlot -> JsonPrimitive(text == "true")
                is ChoiceSlot -> slot.options.first { it.content == text }
                is LayersSlot -> JsonArray(names(text).map(::JsonPrimitive))
                else -> JsonPrimitive(text)
            }
        }
        return JsonObject(out)
    }

    companion object {
        const val POINT = "point"
        const val LINE = "line"
        const val AREA = "area"
        const val VECTOR = "vector"
        const val LINE_OR_AREA = "line_or_area"
        const val DEM = "dem"
        const val RASTER = "raster"
        const val NUMBER = "number"
        const val TEXT = "text"

        // A number as people write one: digits with a point and an exponent, nothing after (Kotlin's toDouble also takes 12D, 1f, NaN).
        private val NUMBER_TEXT = Regex("""[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?""")

        /** [text] as a number, only when it is written as one; null for 12D, 0x1F, NaN, Infinity and the like. */
        fun numberOf(text: String): Double? = text.trim().takeIf { NUMBER_TEXT.matches(it) }?.toDouble()?.takeIf { it.isFinite() }

        /** The layers a [LayersSlot]'s [text] names. */
        fun names(text: String): List<String> = text.split("\n").filter { it.isNotEmpty() }

        /** Whether a layer of [shape] is one an x-layer of [kind] takes. */
        fun fits(kind: String, shape: FormLayer.Shape): Boolean = when (kind) {
            POINT -> shape == FormLayer.Shape.POINT || shape == FormLayer.Shape.MIXED
            LINE -> shape == FormLayer.Shape.LINE || shape == FormLayer.Shape.MIXED
            AREA -> shape == FormLayer.Shape.AREA || shape == FormLayer.Shape.MIXED
            LINE_OR_AREA -> shape == FormLayer.Shape.LINE || shape == FormLayer.Shape.AREA || shape == FormLayer.Shape.MIXED
            VECTOR -> shape in setOf(FormLayer.Shape.POINT, FormLayer.Shape.LINE, FormLayer.Shape.AREA, FormLayer.Shape.MIXED)
            DEM -> shape == FormLayer.Shape.DEM
            RASTER -> shape == FormLayer.Shape.DEM || shape == FormLayer.Shape.IMAGE
            else -> false
        }

        // The parameters another hangs on (x-when), each with the values it wants of it.
        private fun whenOf(property: JsonObject?): Map<String, List<String>> = (property?.get("x-when") as? JsonObject).orEmpty()
            .mapValues { (_, v) -> (v as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }

        /**
         * [params], an action's schema, as a model is given it: each parameter
         * that counts only at times (x-when) says when in its description, in
         * words, before any it has.
         */
        fun told(params: JsonObject): JsonObject {
            val properties = params["properties"] as? JsonObject ?: return params
            if (properties.values.none { (it as? JsonObject)?.contains("x-when") == true }) return params
            return JsonObject(params + ("properties" to JsonObject(properties.mapValues { (_, v) -> (v as? JsonObject)?.let(::toldOne) ?: v })))
        }

        private fun toldOne(property: JsonObject): JsonObject {
            val conditions = whenOf(property).ifEmpty { return property }
            val says = "Only when " + conditions.entries.joinToString(" and ") { (other, wanted) -> "$other is ${wanted.joinToString(" or ")}" } +
                (if (property.flag("x-optional")) "; may be left out then." else "; needed then.")
            return JsonObject(property + ("description" to JsonPrimitive(listOfNotNull(says, property.text("description")).joinToString(" "))))
        }

        private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    }
}
