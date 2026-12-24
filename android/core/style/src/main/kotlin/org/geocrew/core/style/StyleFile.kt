package org.geocrew.core.style

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * A layer's style in a file of its own, to be used on another layer, in
 * another project or on another phone (ADR 0006): JSON with "geocrew_style",
 * the format's version, the layer it was made on and what that holds
 * ([geometry], an OGC name), and the style as layer.style takes it.
 */
class StyleFile(val layer: String, val geometry: String?, val style: LayerStyle) {
    fun text(): String = PRETTY.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("geocrew_style", VERSION)
            put("layer", layer)
            geometry?.let { put("geometry", it) }
            put("style", style.json())
        },
    )

    /** Why a file is no style that can be used. */
    enum class Problem { NOT_STYLE, NEWER }

    class Unreadable(val problem: Problem) : IllegalArgumentException("not a style file this version reads: $problem")

    companion object {
        const val VERSION = 1

        /** No style is longer than this, in bytes: a file that is, is not read at all. */
        const val MOST_BYTES = 2_000_000L

        private val PRETTY = Json { prettyPrint = true }

        /** The style [text] holds; throws [Unreadable] when it holds none. What this version does not know of it is left out. */
        fun of(text: String): StyleFile {
            val read = try {
                Json.parseToJsonElement(text.removePrefix("\uFEFF")) as? JsonObject
            } catch (_: SerializationException) {
                null
            }
            val version = (read?.get("geocrew_style") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: throw Unreadable(Problem.NOT_STYLE)
            if (version > VERSION) throw Unreadable(Problem.NEWER)
            val style = read["style"] as? JsonObject ?: throw Unreadable(Problem.NOT_STYLE)
            fun name(key: String) = (read[key] as? JsonPrimitive)?.contentOrNull
            return StyleFile(name("layer").orEmpty(), name("geometry"), styleOf(read, (style["color"] as? JsonPrimitive)?.contentOrNull?.let(::colorOf) ?: PALETTE.first()))
        }
    }
}
