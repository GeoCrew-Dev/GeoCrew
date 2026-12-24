package org.geocrew.core.edit

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
    /** What stands for the shape feature [fid] had when it began to be reshaped: another by now has been changed meanwhile. */
    val before: String? = null,
    /** The record whose form was open above a [Kind.FEATURE]'s, when it had something not saved. */
    val record: Record? = null,
) {
    /** A record under the feature (ADR 0026): the table it is in, by id and by name, its [fid] there (null for a new one) and what was [typed] into its form. */
    data class Record(val tableId: String, val table: String, val fid: Long?, val typed: Typed)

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
     * it had, null when none was added or taken away. [was] is what those fields
     * had when the form opened, and [filesWere] what stands for the files it
     * had then ([keyOf]): a teammate may change them before this is gone on with.
     */
    data class Typed(
        val texts: Map<String, String> = emptyMap(),
        val longitude: String? = null,
        val latitude: String? = null,
        val easting: String? = null,
        val northing: String? = null,
        val files: List<JsonObject>? = null,
        val was: Map<String, String> = emptyMap(),
        val filesWere: List<String> = emptyList(),
    ) {
        val empty: Boolean get() = texts.isEmpty() && listOf(longitude, latitude, easting, northing).all { it == null } && files == null

        /** The fields that have something else now than when this was typed into them, and something else than was typed: by field, what they [have] now. */
        fun overtaken(have: Map<String, String>): Map<String, String> =
            texts.keys.mapNotNull { field -> have[field]?.takeIf { now -> field in was && now != was[field] && now != texts[field] }?.let { field to it } }.toMap()

        /** The files to have when this is gone on with where there are [now]: those of now, without the ones taken away and with the ones added. */
        fun filesOver(now: List<JsonObject>): List<JsonObject> {
            val mine = files ?: return now
            val (added, kept) = mine.partition { keyOf(it) !in filesWere }
            val left = kept.map(::keyOf).toSet()
            val gone = filesWere.toSet() - left
            val there = now.filter { keyOf(it) !in gone }
            // One added may have been saved after all, and has an id by now.
            return there + added.filter { a -> there.none { it["file"] == a["file"] && "file" in a } }
        }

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
        before?.let { put("before", it) }
        typed?.let { put("typed", json(it)) }
        record?.let { r ->
            putJsonObject("record") {
                put("table_id", r.tableId)
                put("table", r.table)
                r.fid?.let { put("fid", it) }
                put("typed", json(r.typed))
            }
        }
    }

    private fun json(t: Typed): JsonObject = buildJsonObject {
        putJsonObject("texts") { for ((field, text) in t.texts) put(field, text) }
        t.longitude?.let { put("longitude", it) }
        t.latitude?.let { put("latitude", it) }
        t.easting?.let { put("easting", it) }
        t.northing?.let { put("northing", it) }
        t.files?.let { files ->
            putJsonArray("files") { files.forEach { add(it) } }
            putJsonArray("files_were") { t.filesWere.forEach { add(it) } }
        }
        if (t.was.isNotEmpty()) putJsonObject("was") { for ((field, text) in t.was) put(field, text) }
    }

    companion object {
        private const val VERSION = 1

        /** What stands for attachment [file] of a feature: its id once saved, else what it holds. */
        fun keyOf(file: JsonObject): String = listOf("id", "file", "path").firstNotNullOfOrNull { (file[it] as? JsonPrimitive)?.contentOrNull } ?: file.toString()

        /** The draft [json] says; null for one this version does not know, or that is not whole. */
        fun of(json: JsonObject): FormDraft? {
            if (json.long("version") != VERSION.toLong()) return null
            val record = (json["record"] as? JsonObject)?.let { r -> Record(r.text("table_id") ?: return@let null, r.text("table").orEmpty(), r.long("fid"), typed(r["typed"]) ?: return@let null) }
            val vertices = (json["vertices"] as? JsonArray).orEmpty().map { v ->
                val at = (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull } ?: return null
                if (at.size != 2) return null
                at[0] to at[1]
            }
            return FormDraft(
                Kind.entries.firstOrNull { it.name.equals(json.text("kind"), ignoreCase = true) } ?: return null,
                json.text("layer_id") ?: return null, json.text("layer").orEmpty(), json.long("at") ?: 0, json.long("fid"), (json["area"] as? JsonPrimitive)?.contentOrNull == "true", vertices, typed(json["typed"]), json.text("before"), record,
            )
        }

        private fun typed(json: JsonElement?): Typed? {
            val t = json as? JsonObject ?: return null
            fun texts(key: String) = (t[key] as? JsonObject).orEmpty().mapNotNull { (field, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { field to it } }.toMap()
            val files = (t["files"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            return Typed(
                texts("texts"), t.text("longitude"), t.text("latitude"), t.text("easting"), t.text("northing"), files, texts("was"),
                // Kept by an earlier version, which did not say: those that were saved with the feature were there.
                (t["files_were"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: files.orEmpty().filter { "id" in it }.map(::keyOf),
            )
        }

        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull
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
