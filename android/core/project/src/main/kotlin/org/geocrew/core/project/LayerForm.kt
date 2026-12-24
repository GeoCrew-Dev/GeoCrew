package org.geocrew.core.project

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What a layer's form does with one field besides its type, range and options
 * (ADR 0004): what a new feature gets there ([default]), and what is said when
 * the value is not as wanted. None of it keeps a value from being saved.
 */
data class FieldRule(
    val default: Default? = null,
    /** To be filled in. */
    val required: Boolean = false,
    /** No two features with the same value. */
    val unique: Boolean = false,
    /** An SQL expression as a filter is one, true for a value as wanted; nothing (NULL) counts as true. */
    val check: String? = null,
    /** What to say when [check] is not met. */
    val message: String? = null,
) {
    /** What a new feature gets: of [kind], and the [text] of a fixed value or of an expression. */
    data class Default(val kind: Kind, val text: String = "")

    /** The time now, this member's nickname, what the feature added before has, a fixed value, an expression. */
    enum class Kind(val key: String) {
        NOW("now"), ME("me"), LAST("last"), VALUE("value"), EXPR("expr");

        /** Whether it needs a text of its own. */
        val worded: Boolean get() = this == VALUE || this == EXPR
    }

    val empty: Boolean get() = default == null && !required && !unique && check == null

    /** The expressions in it. */
    val expressions: List<String> get() = listOfNotNull(check, default?.takeIf { it.kind == Kind.EXPR }?.text)

    internal fun into(had: JsonObject?): JsonObject {
        val now = LinkedHashMap<String, JsonElement>()
        // What a newer version keeps there stays.
        had?.filterKeys { it !in KEYS }?.let(now::putAll)
        default?.let { d ->
            now["default"] = JsonObject(mapOf("kind" to JsonPrimitive(d.kind.key)) + if (d.kind.worded) mapOf(d.kind.key to JsonPrimitive(d.text)) else emptyMap())
        }
        if (required) now["required"] = JsonPrimitive(true)
        if (unique) now["unique"] = JsonPrimitive(true)
        check?.let { now["check"] = JsonPrimitive(it) }
        message?.let { now["message"] = JsonPrimitive(it) }
        return JsonObject(now)
    }

    fun json(): JsonObject = into(null)

    companion object {
        private val KEYS = setOf("default", "required", "unique", "check", "message")

        /** The rule [json] says; null for none, or none this version knows. What it does not know in it is passed over. */
        fun of(json: JsonElement?): FieldRule? {
            val o = json as? JsonObject ?: return null
            fun text(from: JsonObject, key: String) = (from[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
            val default = (o["default"] as? JsonObject)?.let { d ->
                val kind = Kind.entries.firstOrNull { it.key == text(d, "kind") } ?: return@let null
                if (kind.worded) text(d, kind.key)?.let { Default(kind, it) } else Default(kind)
            }
            val check = text(o, "check")
            return FieldRule(default, o["required"] == JsonPrimitive(true), o["unique"] == JsonPrimitive(true), check, text(o, "message").takeIf { check != null }).takeUnless { it.empty }
        }
    }
}

/**
 * A layer's form as the project keeps it and the team shares it (protocol v1
 * 7.1): {"fields": {field id: rule}}, by the fields' stable ids, so that a
 * renamed field keeps its rule. Keys this version does not know stay.
 */
object LayerForm {
    /** The rules in [form], by field id. */
    fun rules(form: JsonObject?): Map<String, FieldRule> =
        (form?.get("fields") as? JsonObject).orEmpty().mapNotNull { (id, rule) -> FieldRule.of(rule)?.let { id to it } }.toMap()

    /** [form] with [rule] for field [id], or with null none. */
    fun with(form: JsonObject?, id: String, rule: FieldRule?): JsonObject {
        val fields = LinkedHashMap((form?.get("fields") as? JsonObject).orEmpty())
        val now = (rule ?: FieldRule()).into(fields[id] as? JsonObject)
        if (now.isEmpty()) fields.remove(id) else fields[id] = now
        return JsonObject(form.orEmpty().filterKeys { it != "fields" } + if (fields.isEmpty()) emptyMap() else mapOf("fields" to JsonObject(fields)))
    }

    /** [form] with the field its expressions call [from] called [to] in them. */
    fun renamed(form: JsonObject, from: String, to: String): JsonObject = rules(form).entries.fold(form) { now, (id, rule) ->
        val default = rule.default?.let { if (it.kind == FieldRule.Kind.EXPR) it.copy(text = Filters.renamed(it.text, from, to)) else it }
        val changed = rule.copy(default = default, check = rule.check?.let { Filters.renamed(it, from, to) })
        if (changed == rule) now else with(now, id, changed)
    }

    /** [form] for another layer, whose fields are called by the ids [to] gives for this one's; without those of fields it has not. */
    fun moved(form: JsonObject, to: Map<String, String>): JsonObject {
        val fields = (form["fields"] as? JsonObject).orEmpty().mapNotNull { (id, rule) -> to[id]?.let { it to rule } }.toMap()
        return JsonObject(form.filterKeys { it != "fields" } + if (fields.isEmpty()) emptyMap() else mapOf("fields" to JsonObject(fields)))
    }

    /** Whose rows those of the layer with [form] are ([ChildOf]); null for a layer of its own. */
    fun childOf(form: JsonObject?): ChildOf? {
        val o = form?.get(CHILD_OF) as? JsonObject ?: return null
        fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }
        return ChildOf(text("layer") ?: return null, text("field") ?: return null, text("key") ?: return null)
    }

    fun withParent(form: JsonObject?, parent: ChildOf): JsonObject =
        JsonObject(form.orEmpty() + (CHILD_OF to JsonObject(mapOf("layer" to parent.layer, "field" to parent.field, "key" to parent.key).mapValues { JsonPrimitive(it.value) })))

    /** [form], that of layer [own], with field [from] of layer [of] going by the id [to]: two members made one field, and it has the team's id now. */
    fun readdressed(form: JsonObject, own: String, of: String, from: String, to: String): JsonObject {
        var now = form
        if (own == of) (form["fields"] as? JsonObject)?.get(from)?.let { rule ->
            now = JsonObject(now + ("fields" to JsonObject((form["fields"] as JsonObject) - from + (to to rule))))
        }
        val parent = childOf(form) ?: return now
        val moved = parent.copy(field = if (own == of && parent.field == from) to else parent.field, key = if (parent.layer == of && parent.key == from) to else parent.key)
        return if (moved == parent) now else withParent(now, moved)
    }

    private const val CHILD_OF = "child_of"
}

/**
 * That a layer's rows are records of the features of another (ADR 0026): of
 * layer [layer], each of the one whose field [key] has what its own field
 * [field] has. All three are ids.
 */
data class ChildOf(val layer: String, val field: String, val key: String)
