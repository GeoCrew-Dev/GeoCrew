package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.geocrew.core.project.Shapes.Xy

/**
 * A shape moved in a plane (a projection in metres): turned [degrees]
 * clockwise (as a bearing turns) and made [scale] times as large about
 * [about], then moved [east] and [north]. A height and anything after it
 * stay as they are; a position that is not numbers stays as it is.
 */
data class Move(val east: Double, val north: Double, val degrees: Double, val scale: Double, val about: Xy) {
    private val c = cos(degrees * PI / 180)
    private val s = sin(degrees * PI / 180)

    /** Where the point [x], [y] goes. */
    fun at(x: Double, y: Double): Xy {
        val dx = (x - about.x) * scale
        val dy = (y - about.y) * scale
        // Clockwise: east turns towards south.
        return Xy(about.x + dx * c + dy * s + east, about.y - dx * s + dy * c + north)
    }

    private fun walk(e: JsonElement?): JsonElement? {
        val a = e as? JsonArray ?: return e
        val first = a.firstOrNull()
        if (first is JsonPrimitive) {
            val x = first.takeUnless { it.isString }?.doubleOrNull ?: return a
            val y = (a.getOrNull(1) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return a
            val p = at(x, y)
            return JsonArray(listOf(JsonPrimitive(p.x), JsonPrimitive(p.y)) + a.drop(2))
        }
        return JsonArray(a.map { walk(it) ?: it })
    }

    /** [geometry] moved; null stays null. */
    fun of(geometry: JsonObject?): JsonObject? {
        geometry ?: return null
        val out = HashMap<String, JsonElement>(geometry)
        geometry["coordinates"]?.let { out["coordinates"] = walk(it) ?: it }
        (geometry["geometries"] as? JsonArray)?.let { g -> out["geometries"] = JsonArray(g.map { (it as? JsonObject)?.let(::of) ?: it }) }
        return JsonObject(out)
    }
}
