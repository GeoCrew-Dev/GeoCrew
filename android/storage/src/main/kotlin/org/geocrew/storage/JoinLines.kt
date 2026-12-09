package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * [lines] (each a list of positions, two or more) joined where the end of
 * one is the end of exactly one other ([key] of the two positions the same):
 * each run of lines that meet two at a time becomes one line, turned round
 * where needed; where three lines or more meet, or one ends alone, a run
 * stops. A run that closes on itself becomes a closed line. Gives each joined
 * line with how many of [lines] it is made of, in the order the lines were
 * given (a run starting from the first line it has that ends alone).
 */
fun <T> joinLines(lines: List<List<T>>, key: (T) -> Any): List<Pair<List<T>, Int>> {
    val usable = lines.filter { it.size >= 2 }
    // At each place, the lines that end there: (line, true for its start).
    val ends = HashMap<Any, MutableList<Pair<Int, Boolean>>>()
    for ((i, line) in usable.withIndex()) {
        ends.getOrPut(key(line.first())) { mutableListOf() }.add(i to true)
        ends.getOrPut(key(line.last())) { mutableListOf() }.add(i to false)
    }
    val used = BooleanArray(usable.size)
    val joined = mutableListOf<Pair<List<T>, Int>>()
    fun run(first: Int, forward: Boolean) {
        val out = (if (forward) usable[first] else usable[first].reversed()).toMutableList()
        used[first] = true
        var count = 1
        while (true) {
            val here = ends.getValue(key(out.last()))
            if (here.size != 2) break
            val (next, atStart) = here.firstOrNull { !used[it.first] } ?: break
            val piece = if (atStart) usable[next] else usable[next].reversed()
            out.addAll(piece.drop(1))
            used[next] = true
            count++
        }
        joined.add(out to count)
    }
    for (i in usable.indices) {
        if (used[i]) continue
        val startAlone = ends.getValue(key(usable[i].first())).size != 2
        val endAlone = ends.getValue(key(usable[i].last())).size != 2
        if (startAlone) run(i, forward = true) else if (endAlone) run(i, forward = false)
    }
    // What is left meets two at a time all round: rings.
    for (i in usable.indices) if (!used[i]) run(i, forward = true)
    return joined
}

/**
 * Adds to [project] a new layer [name] of lines: the saved lines of [layer]
 * (each part of a multipart line on its own) joined where they meet end to
 * end two at a time ([joinLines], the ends at exactly the same place), of
 * all of them or of those of each value of field [by] (those with no value
 * one more), such as a fault drawn in several pieces made one line, with the
 * value of [by] and how many pieces each line is made of in a field named in
 * [language] (段数 for zh, pieces for en; numbered when [by] has that name),
 * in the layer's CRS. Like an imported layer it is saved at once and not
 * undone. Throws [NotLines] for a layer that holds no lines and
 * [NothingToBuffer] when it has no line of two points or more.
 */
fun joinLinesLayer(project: Project, layer: String, by: String?, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    val store = project.target(layer).store
    val group = by?.let { b -> store.fields.singleOrNull { it.name == b } ?: throw IllegalArgumentException("$layer has no field $b") }
    require(group?.type != FieldType.OTHER) { "$by is not a field GeoCrew can edit" }
    val count = freeField(if (language == "zh") "段数" else "pieces", listOfNotNull(by))
    fun position(e: JsonElement?): JsonArray? {
        val a = e as? JsonArray ?: return null
        if ((a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull == null || (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull == null) return null
        return a
    }
    fun linesOf(geometry: JsonObject?): List<List<JsonArray>> {
        val coordinates = geometry?.get("coordinates") as? JsonArray ?: return emptyList()
        val parts = when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
            "LineString" -> listOf(coordinates)
            "MultiLineString" -> coordinates.mapNotNull { it as? JsonArray }
            else -> emptyList()
        }
        return parts.map { part -> part.mapNotNull { position(it) } }.filter { it.size >= 2 }
    }
    val located = store.features().map { it to linesOf(it.geometry) }.filter { it.second.isNotEmpty() }
    if (located.isEmpty()) throw NothingToBuffer("$layer has no line of two points or more")
    fun xy(p: JsonArray) = (p[0] as JsonPrimitive).content.toDouble() to (p[1] as JsonPrimitive).content.toDouble()
    val rows = located.groupBy { (f, _) -> by?.let { splitKey(f.properties[it]) } }.values.flatMap { members ->
        val value = by?.let { members.first().first.properties[it] ?: JsonNull }
        joinLines(members.flatMap { it.second }, ::xy).map { (line, pieces) ->
            val geometry = buildJsonObject {
                put("type", "LineString")
                put("coordinates", JsonArray(line))
            }
            geometry to buildMap<String, JsonElement> {
                if (by != null) put(by, value ?: JsonNull)
                put(count, JsonPrimitive(pieces))
            }
        }
    }
    val described = buildJsonArray {
        if (group != null) add(buildJsonObject { put("name", group.name); put("type", group.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name)
}
