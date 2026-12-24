package org.geocrew.core.action

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * One of GDAL's algorithms by what it says of itself (`gdal … --json-usage`):
 * its [name] ("raster slope") and its arguments. A tool's parameter that is
 * one of them is described here once, by GDAL: its type, its choices, its
 * default and its limits, as JSON Schema and [ToolForm] have them
 * ([property]); the tool adds only what GDAL cannot know, such as a unit.
 */
class GdalArguments(usage: JsonObject) {
    val name: String = (usage["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private val args: Map<String, JsonObject> = (usage["args"] as? JsonArray).orEmpty().map { it.jsonObject }.associateBy { (it["name"] as JsonPrimitive).content }

    /** The names of its arguments, those for its input and output left out. */
    val names: Set<String> get() = args.keys

    /**
     * Argument [arg] as a property of a tool's parameters, with [more] laid
     * over it; only those of its choices that are in [choices], when given,
     * each of which it must have. Throws when the algorithm has no such
     * argument, or it is of a type no form asks for.
     */
    fun property(arg: String, more: JsonObject = JsonObject(emptyMap()), choices: List<String>? = null): JsonObject {
        val a = requireNotNull(args[arg]) { "gdal $name has no --$arg" }
        val out = LinkedHashMap<String, JsonElement>()
        out["type"] = JsonPrimitive(requireNotNull(TYPES[(a["type"] as? JsonPrimitive)?.contentOrNull]) { "gdal $name --$arg is ${a["type"]}" })
        val offered = (a["choices"] as? JsonArray)?.map { (it as JsonPrimitive).content }
        if (choices != null) require(offered != null && offered.containsAll(choices)) { "gdal $name --$arg has $offered, not all of $choices" }
        (choices ?: offered)?.let { out["enum"] = JsonArray(it.map(::JsonPrimitive)) }
        a["default"]?.let { out["default"] = it }
        val least = (a["min_value"] as? JsonPrimitive)?.doubleOrNull
        if (least != null) out[if ((a["min_value_is_included"] as? JsonPrimitive)?.booleanOrNull == false) "exclusiveMinimum" else "minimum"] = JsonPrimitive(least)
        a["max_value"]?.let { out["maximum"] = it }
        return JsonObject(out + more)
    }

    private companion object {
        val TYPES = mapOf("string" to "string", "real" to "number", "integer" to "integer", "boolean" to "boolean")
    }
}
