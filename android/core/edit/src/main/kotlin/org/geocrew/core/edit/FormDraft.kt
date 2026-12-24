package org.geocrew.core.edit

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * What was typed into a feature's form, or drawn on the map, and not saved
 * yet: kept as it is typed, so that it is there again when the phone closes
 * the app meanwhile. The layer is known by its id, for it may be renamed; the
 * name is for saying which it was.
 */
data class FormDraft(
    val kind: Kind,
    val layerId: String,
    val layer: String,
    /** When it was last typed into, in milliseconds since 1970. */
    val at: Long,
    /** The feature, of a [Kind.FEATURE] and of a shape being reshaped. */
    val fid: Long? = null,
    /** Whether a shape is an area; a line when not. */
    val area: Boolean = false,
    /** A shape's vertices, or the one place of a new point: longitude, latitude. */
    val vertices: List<Pair<Double, Double>> = emptyList(),
    val typed: Typed? = null,
) {
    enum class Kind {
        /** A new point's form. */
        POINT,

        /** A line or an area on the map, not finished. */
        DRAWING,

        /** The form of one just drawn. */
        SHAPE,

        /** The form of a feature that is there. */
        FEATURE,
    }

    /**
     * The form: [texts] of the fields the user changed, by field; the
     * coordinates as typed, null when they were not touched; and the [files]
     * it had, null when none was added or taken away.
     */
    data class Typed(
        val texts: Map<String, String> = emptyMap(),
        val longitude: String? = null,
        val latitude: String? = null,
        val easting: String? = null,
        val northing: String? = null,
        val files: List<JsonObject>? = null,
    ) {
        val empty: Boolean get() = this == Typed()

        /** The fields of [texts] that are not among [fields] any more, renamed or deleted since, with what was typed. */
        fun homeless(fields: Collection<String>): Map<String, String> = texts.filterKeys { it !in fields }
    }

    fun json(): JsonObject = buildJsonObject {
        put("version", VERSION)
        put("kind", kind.name.lowercase())
        put("layer_id", layerId)
        put("layer", layer)
        put("at", at)
        fid?.let { put("fid", it) }
        if (area) put("area", true)
        if (vertices.isNotEmpty()) putJsonArray("vertices") { for ((x, y) in vertices) addJsonArray { add(x); add(y) } }
        typed?.let { t ->
            putJsonObject("typed") {
                putJsonObject("texts") { for ((field, text) in t.texts) put(field, text) }
                t.longitude?.let { put("longitude", it) }
                t.latitude?.let { put("latitude", it) }
                t.easting?.let { put("easting", it) }
                t.northing?.let { put("northing", it) }
                t.files?.let { files -> putJsonArray("files") { files.forEach { add(it) } } }
            }
        }
    }

    companion object {
        private const val VERSION = 1

        /** The draft [json] says; null for one this version does not know, or that is not whole. */
        fun of(json: JsonObject): FormDraft? {
            fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull
            if (json.long("version") != VERSION.toLong()) return null
            val typed = (json["typed"] as? JsonObject)?.let { t ->
                Typed(
                    (t["texts"] as? JsonObject).orEmpty().mapNotNull { (field, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { field to it } }.toMap(),
                    t.text("longitude"), t.text("latitude"), t.text("easting"), t.text("northing"),
                    (t["files"] as? JsonArray)?.mapNotNull { it as? JsonObject },
                )
            }
            val vertices = (json["vertices"] as? JsonArray).orEmpty().map { v ->
                val at = (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull } ?: return null
                if (at.size != 2) return null
                at[0] to at[1]
            }
            return FormDraft(
                Kind.entries.firstOrNull { it.name.equals(json.text("kind"), ignoreCase = true) } ?: return null,
                json.text("layer_id") ?: return null, json.text("layer").orEmpty(), json.long("at") ?: 0, json.long("fid"), (json["area"] as? JsonPrimitive)?.contentOrNull == "true", vertices, typed,
            )
        }
    }
}

/**
 * The one draft of a project, in [file]. Written beside it first and on the
 * disk before it takes the old one's place: power lost at any moment leaves
 * the old one or the new one, whole.
 */
class DraftFile(private val file: File) {
    private val part = File(file.path + ".part")

    /** Throws [IOException] when the phone is full, say; the old one is there still. */
    fun write(draft: FormDraft) {
        file.parentFile?.mkdirs()
        try {
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(0)
                out.write(draft.json().toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        } catch (e: IOException) {
            part.delete()
            throw e
        }
        if (!part.renameTo(file)) throw IOException("cannot keep $file")
    }

    /** The draft kept; null for none, or one that cannot be read. */
    fun read(): FormDraft? {
        val text = try {
            file.readText()
        } catch (_: IOException) {
            return null
        }
        return runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()?.let(FormDraft::of)
    }

    fun drop() {
        part.delete()
        file.delete()
    }
}
