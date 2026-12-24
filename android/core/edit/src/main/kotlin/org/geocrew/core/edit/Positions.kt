package org.geocrew.core.edit

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * The positions of a line or a ring as plain numbers, [width] to a position,
 * which read as the JSON arrays they stand for. As JSON a position takes some
 * 200 bytes, and a layer of contours has hundreds of thousands of them: more
 * than a phone lets an app hold. A number reads as Kotlin writes it (12.0,
 * where the file may have said 12), so what is compared or kept as text stays
 * unpacked.
 */
class Positions private constructor(private val numbers: DoubleArray, private val width: Int) : AbstractList<JsonElement>(), RandomAccess {
    override val size: Int get() = numbers.size / width

    override fun get(index: Int): JsonElement {
        if (index !in 0..<size) throw IndexOutOfBoundsException("position $index of $size")
        return JsonArray(List(width) { JsonPrimitive(numbers[index * width + it]) })
    }

    fun x(index: Int): Double = numbers[index * width]

    fun y(index: Int): Double = numbers[index * width + 1]

    /** These positions at the x and y that [xy] has from [from] on, in pairs; a height stays as it is. */
    fun movedTo(xy: DoubleArray, from: Int): Positions {
        val moved = numbers.copyOf()
        for (i in 0..<size) {
            moved[i * width] = xy[from + 2 * i]
            moved[i * width + 1] = xy[from + 2 * i + 1]
        }
        return Positions(moved, width)
    }

    internal fun writeTo(out: StringBuilder) {
        out.append('[')
        for (i in numbers.indices) {
            if (i % width == 0) out.append(if (i == 0) "[" else "],[") else out.append(',')
            out.append(numbers[i])
        }
        out.append("]]")
    }

    // The whole of it is itself: a JsonArray keeps its list to itself, but passes this question on to it ([of]).
    override fun subList(fromIndex: Int, toIndex: Int): List<JsonElement> =
        if (fromIndex == 0 && toIndex == size) this else super.subList(fromIndex, toIndex)

    override fun equals(other: Any?): Boolean = when (other) {
        is Positions -> width == other.width && numbers.contentEquals(other.numbers)
        is JsonArray -> other == this // it compares its own list with this one, number by number when that is packed too
        else -> super.equals(other)
    }

    override fun hashCode(): Int = super.hashCode()

    companion object {
        /** GeoJSON [geometry] with its lines and rings packed; a position by itself, and anything that is no list of positions, stays as it is. */
        fun pack(geometry: JsonObject): JsonObject {
            val coordinates = geometry["coordinates"] as? JsonArray
            val parts = geometry["geometries"] as? JsonArray
            return when {
                coordinates != null && coordinates.any { it is JsonArray } -> JsonObject(geometry + ("coordinates" to pack(coordinates)))
                parts != null -> JsonObject(geometry + ("geometries" to JsonArray(parts.map { (it as? JsonObject)?.let(::pack) ?: it })))
                else -> geometry
            }
        }

        /** The positions [array] holds packed, or null when it holds none. */
        fun of(array: JsonArray): Positions? = array.subList(0, array.size) as? Positions

        private fun pack(array: JsonArray): JsonArray = JsonArray(positions(array) ?: array.map { if (it is JsonArray) pack(it) else it })

        // Null unless [array] is positions of one width, all of them numbers.
        private fun positions(array: JsonArray): Positions? {
            val first = array.firstOrNull() as? JsonArray ?: return null
            if (first.size < 2 || first[0] !is JsonPrimitive) return null
            val numbers = DoubleArray(array.size * first.size)
            var n = 0
            for (position in array) {
                if (position !is JsonArray || position.size != first.size) return null
                for (e in position) numbers[n++] = (e as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf(Double::isFinite) ?: return null
            }
            return Positions(numbers, first.size)
        }
    }
}

/** This feature with its lines and rings packed ([Positions]). */
fun Feature.packed(): Feature = geometry?.let { copy(geometry = Positions.pack(it)) } ?: this

/** The features [json] lists, as VectorDataset gives a layer's, each packed as it is read ([packer]), so that they are never all held as JSON. */
fun packedFeatures(json: String, packer: Packer = Packer()): List<Feature> = Json.decodeFromString(ListSerializer(PackedFeature(packer)), json)

private class PackedFeature(private val packer: Packer) : KSerializer<Feature> {
    private val plain = Feature.serializer()
    override val descriptor get() = plain.descriptor
    override fun serialize(encoder: Encoder, value: Feature) = plain.serialize(encoder, value)
    override fun deserialize(decoder: Decoder): Feature = packer.pack(plain.deserialize(decoder))
}

/**
 * These features as the text of one GeoJSON collection, each written as it
 * comes: tens of megabytes for a layer of contours, of which toString(),
 * which makes the text of every level by itself, would hold several copies.
 */
fun Sequence<JsonObject>.toGeoJson(): String = buildString {
    append("{\"type\":\"FeatureCollection\",\"features\":[")
    this@toGeoJson.forEachIndexed { i, feature ->
        if (i > 0) append(',')
        feature.writeTo(this)
    }
    append("]}")
}

private fun JsonElement.writeTo(out: StringBuilder) {
    when (this) {
        is JsonObject -> {
            out.append('{')
            var first = true
            for ((key, value) in this) {
                if (!first) out.append(',')
                first = false
                out.append(JsonPrimitive(key).toString()).append(':')
                value.writeTo(out)
            }
            out.append('}')
        }
        is JsonArray -> {
            Positions.of(this)?.let { return it.writeTo(out) }
            out.append('[')
            for (i in indices) {
                if (i > 0) out.append(',')
                this[i].writeTo(out)
            }
            out.append(']')
        }
        is JsonPrimitive -> out.append(toString())
    }
}
