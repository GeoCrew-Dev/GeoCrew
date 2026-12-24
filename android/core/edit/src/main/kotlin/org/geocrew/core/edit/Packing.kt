package org.geocrew.core.edit

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * A row of values under [names] it shares with others like it, reading as the
 * map it stands for. A layer's features all have the same fields, and as maps
 * of their own each takes more memory than its values do: a hundred thousand
 * points with seven fields took 230 MB, half of what a phone lets an app have.
 */
class Row(private val names: Array<String>, private val own: Array<JsonElement>) : Map<String, JsonElement> {
    init {
        require(names.size == own.size) { "${own.size} values under ${names.size} names" }
    }

    private class Entry(override val key: String, override val value: JsonElement) : Map.Entry<String, JsonElement> {
        override fun equals(other: Any?) = other is Map.Entry<*, *> && key == other.key && value == other.value
        override fun hashCode() = key.hashCode() xor value.hashCode()
        override fun toString() = "$key=$value"
    }

    private fun placeOf(name: String): Int {
        for (i in names.indices) if (names[i] == name) return i
        return -1
    }

    override val size: Int get() = names.size
    override fun isEmpty() = names.isEmpty()
    override fun containsKey(key: String) = placeOf(key) >= 0
    override fun containsValue(value: JsonElement) = value in own
    override fun get(key: String): JsonElement? = placeOf(key).let { if (it < 0) null else own[it] }
    override val keys: Set<String> get() = names.asList().toSet()
    override val values: Collection<JsonElement> get() = own.asList()
    override val entries: Set<Map.Entry<String, JsonElement>>
        get() = object : AbstractSet<Map.Entry<String, JsonElement>>() {
            override val size: Int get() = names.size
            override fun iterator(): Iterator<Map.Entry<String, JsonElement>> = names.indices.asSequence().map { Entry(names[it], own[it]) }.iterator()
        }

    override fun equals(other: Any?): Boolean = this === other || other is Map<*, *> && other.size == size && names.indices.all { own[it] == other[names[it]] }
    override fun hashCode(): Int = names.indices.sumOf { names[it].hashCode() xor own[it].hashCode() }
    override fun toString(): String = names.indices.joinToString(", ", "{", "}") { "${names[it]}=${own[it]}" }
}

/**
 * Makes the features of a layer take as little memory as they can while they
 * read as before: their values in [Row]s, their positions as numbers, and a
 * text or a number that comes again and again (a rock, a day, a dip) kept
 * once. One for each time a layer is read.
 */
class Packer {
    private var names = emptyArray<String>()
    private val seen = HashMap<String, JsonPrimitive>()

    fun pack(feature: Feature): Feature = Feature(feature.fid, feature.geometry?.let { Positions.pack(it) }?.let(::shape), row(feature.properties))

    private fun row(properties: JsonObject): JsonObject {
        if (properties.isEmpty()) return NOTHING
        // The same fields in the same order as those before, as they are but for the first.
        if (names.size != properties.size || properties.keys.withIndex().any { (i, name) -> names[i] != name }) names = properties.keys.toTypedArray()
        val values = arrayOfNulls<JsonElement>(names.size)
        properties.values.forEachIndexed { i, v -> values[i] = once(v) }
        return JsonObject(Row(names, values.requireNoNulls()))
    }

    private fun once(value: JsonElement): JsonElement {
        if (value !is JsonPrimitive || value.content.length > LONGEST) return value
        // A number and a text that say the same are two.
        val known = seen[value.content]
        if (known != null) return if (known == value) known else value
        if (seen.size < MOST) seen[value.content] = value
        return value
    }

    private companion object {
        const val LONGEST = 40
        const val MOST = 5_000
        val NOTHING = JsonObject(emptyMap())
    }
}

private val SHAPE = arrayOf("type", "coordinates")
private val KINDS = listOf("Point", "LineString", "Polygon", "MultiPoint", "MultiLineString", "MultiPolygon").associateWith(::JsonPrimitive)

/** GeoJSON [geometry] in as little memory as it can be: a point's position too as numbers, when they read the very same. */
internal fun shape(geometry: JsonObject): JsonObject {
    val coordinates = geometry["coordinates"] as? JsonArray ?: return geometry
    if (geometry.size != 2) return geometry
    val kind = KINDS[(geometry["type"] as? JsonPrimitive)?.content] ?: return geometry
    return JsonObject(Row(SHAPE, arrayOf(kind, Position.pack(coordinates))))
}

/** The point at [numbers] (x, y and what may come after), as GeoJSON. */
fun pointOf(numbers: DoubleArray): JsonObject = JsonObject(Row(SHAPE, arrayOf(KINDS.getValue("Point"), JsonArray(Position(numbers)))))

/** One position as plain numbers, reading as the JSON array it stands for. */
class Position internal constructor(private val numbers: DoubleArray) : AbstractList<JsonElement>(), RandomAccess {
    override val size: Int get() = numbers.size
    override fun get(index: Int): JsonElement = JsonPrimitive(numbers[index])

    companion object {
        /** [array] itself, or packed when it is a position whose numbers are written as Kotlin writes them: 12 would come back as 12.0. */
        fun pack(array: JsonArray): JsonArray {
            if (array.size !in 2..4) return array
            val numbers = DoubleArray(array.size)
            for ((i, e) in array.withIndex()) {
                val p = (e as? JsonPrimitive)?.takeUnless { it.isString } ?: return array
                val n = p.doubleOrNull ?: return array
                if (!n.isFinite() || n.toString() != p.content) return array
                numbers[i] = n
            }
            return JsonArray(Position(numbers))
        }
    }
}
