package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.Saved
import org.geocrew.core.files.InPlace
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.VectorDataset

/**
 * A layer whose features are those of a file of the user's, a GeoPackage or a
 * Shapefile, which is changed with it (ADR 0005). The project holds a copy,
 * so that everything works on it as on any layer, and notes with each save
 * which features it touched ([record]); [write] then makes those changes in
 * the file, and no others: what GeoCrew does not know in it stays. The file is
 * never half written ([InPlace]), and not written at all when it is not as it
 * was read.
 */
object Originals {
    /** What layer [layerId] is of: layer [source] of [file], whose fields go by [fields] (the project's field id to the name there), as [stamps] have it, and the copy [kept] of it from before the first write. */
    internal data class Original(val layerId: String, val file: File, val source: String, val fields: Map<String, String>, val stamps: List<InPlace.Stamp>, val kept: String?)

    /** The file is not to be written now, and why ([code]). */
    internal class NotWritten(val code: String, message: String, val name: String? = null) : Exception(message)

    /** What [write] did: how many features it changed, added and deleted, how many values the file could not take whole ([short]), and the fields it does not have ([without]). */
    internal data class Written(val changed: Int, val added: Int, val deleted: Int, val short: Int, val without: List<String>, val kept: String?)

    internal fun of(ds: VectorDataset): List<Original> {
        if (!made(ds)) return emptyList()
        return rows(ds, "SELECT * FROM ${ProjectFormat.ORIGINALS_TABLE}").mapNotNull { r ->
            Original(
                r["layer_id"] ?: return@mapNotNull null, File(r["path"] ?: return@mapNotNull null), r["source"].orEmpty(),
                (runCatching { Json.parseToJsonElement(r["fields"].orEmpty()).jsonObject }.getOrNull() ?: return@mapNotNull null).mapValues { it.value.jsonPrimitive.content },
                stamps(r["stamps"]), r["kept"],
            )
        }
    }

    /** How many features of layer [layerId] are changed here and not in the file yet. */
    internal fun pending(ds: VectorDataset, layerId: String): Int =
        if (!made(ds)) 0 else rows(ds, "SELECT COUNT(DISTINCT fid) AS n FROM ${ProjectFormat.ORIGINAL_EDITS_TABLE} WHERE layer_id = ${quote(layerId)}").single()["n"]?.toDoubleOrNull()?.toInt() ?: 0

    /** Layer [layerId] is of [original] from now on; [fids] gives each feature's fid there for its fid here. */
    internal fun tie(ds: VectorDataset, original: Original, fids: Map<Long, Long>) = ds.transaction {
        ProjectFormat.ORIGINALS_SCHEMA.forEach(ds::sql)
        forget(ds, original.layerId)
        ds.sql(
            "INSERT INTO ${ProjectFormat.ORIGINALS_TABLE} (layer_id, path, source, fields, stamps) VALUES (${quote(original.layerId)}, ${quote(original.file.path)}, ${quote(original.source)}, " +
                "${quote(JsonObject(original.fields.mapValues { JsonPrimitive(it.value) }).toString())}, ${quote(original.stamps.joinToString("\n"))})",
        )
        put(ds, original.layerId, fids)
    }

    private fun put(ds: VectorDataset, layerId: String, fids: Map<Long, Long>) {
        for (some in fids.entries.chunked(500)) {
            ds.sql("INSERT INTO ${ProjectFormat.ORIGINAL_ROWS_TABLE} (layer_id, fid, source_fid) VALUES " + some.joinToString { (here, there) -> "(${quote(layerId)}, $here, $there)" })
        }
    }

    /** Layer [layerId] is a layer like any other from now on. */
    internal fun forget(ds: VectorDataset, layerId: String) {
        if (made(ds)) for (table in TABLES) ds.sql("DELETE FROM $table WHERE layer_id = ${quote(layerId)}")
    }

    /** Takes what is known of the user's files out of file [ds], a copy that goes to others: where they are is nobody else's business. True when there was any. */
    internal fun strip(ds: VectorDataset): Boolean {
        if (!made(ds)) return false
        TABLES.forEach { ds.sql("DROP TABLE $it") }
        return true
    }

    /** Notes [changes] a save made to [layer] (id [layerId]), in the save's own transaction, when it is of a file. */
    internal fun record(ds: VectorDataset, layer: String, layerId: String, changes: List<Saved>) {
        if (changes.isEmpty() || !made(ds) || rows(ds, "SELECT layer_id FROM ${ProjectFormat.ORIGINALS_TABLE} WHERE layer_id = ${quote(layerId)}").isEmpty()) return
        val ids = Outbox.fieldIds(ds, layer)
        // A photo more is nothing the file has a place for.
        for (some in changes.filter { it.deleted || it.geometrySet || it.values.isNotEmpty() }.chunked(500)) {
            ds.sql(
                "INSERT INTO ${ProjectFormat.ORIGINAL_EDITS_TABLE} (layer_id, fid, fields, geometry, gone) VALUES " + some.joinToString { c ->
                    "(${quote(layerId)}, ${c.fid}, ${quote(c.values.keys.mapNotNull(ids::get).joinToString(" "))}, ${if (c.geometrySet) 1 else 0}, ${if (c.deleted) 1 else 0})"
                },
            )
        }
    }

    // A feature's changes since the file was last written, all of its saves together.
    private class Change(val fid: Long, val fields: Set<String>, val geometry: Boolean, val gone: Boolean)

    /**
     * Makes in the file what was changed of [original]'s layer in [project]
     * since the last time; null when there is nothing. [word] is what the copy
     * kept of the file from before the first write is called by. Throws
     * [NotWritten] when the file is not to be touched, and leaves it as it is
     * then; and so whatever else goes wrong.
     */
    internal fun write(project: Project, original: Original, word: String): Written? {
        val file = original.file
        try {
            settle(project, original)
        } catch (e: IOException) {
            throw NotWritten(NO_PLACE, e.message ?: "what was begun cannot be put in place beside ${file.name}")
        }
        val layer = project.layers.single { it.id == original.layerId }
        val (now, last) = project.data { ds -> of(ds).single { it.layerId == original.layerId } to rows(ds, "SELECT MAX(seq) AS s FROM ${ProjectFormat.ORIGINAL_EDITS_TABLE}").single()["s"]?.toDoubleOrNull()?.toLong() }
        val changes = project.data { ds -> rows(ds, "SELECT (fid + 0) AS f, fields, geometry, gone FROM ${ProjectFormat.ORIGINAL_EDITS_TABLE} WHERE layer_id = ${quote(original.layerId)} ORDER BY seq") }
            .groupBy { it.getValue("f")!!.toDouble().toLong() }
            .map { (fid, all) -> Change(fid, all.flatMap { it["fields"].orEmpty().split(' ') }.filter(String::isNotEmpty).toSet(), all.any { flag(it["geometry"]) }, all.any { flag(it["gone"]) }) }
        if (changes.isEmpty()) return null
        check(now)
        val kept = now.kept ?: try {
            InPlace.keep(file, word).name.also { name -> project.data { ds -> ds.sql("UPDATE ${ProjectFormat.ORIGINALS_TABLE} SET kept = ${quote(name)} WHERE path = ${quote(file.path)}") } }
        } catch (e: IOException) {
            throw NotWritten(NO_PLACE, e.message ?: "no copy can be kept beside ${file.name}")
        }
        val rowsNow = project.data { ds -> rows(ds, "SELECT (fid + 0) AS f, (source_fid + 0) AS s FROM ${ProjectFormat.ORIGINAL_ROWS_TABLE} WHERE layer_id = ${quote(original.layerId)}") }
            .associateTo(LinkedHashMap()) { it.getValue("f")!!.toDouble().toLong() to it.getValue("s")!!.toDouble().toLong() }
        try {
            val copy = InPlace.begin(file)
            val names = project.fieldIds(layer.name).entries.associate { (name, id) -> id to name }
            val done = change(project, layer, now, names, copy, changes, rowsNow, kept)
            // What the project is to know once the file is there: found again should the app be gone in between.
            val next = buildJsonObject {
                put("last", last ?: 0)
                put("stamps", InPlace.stamp(copy).joinToString("\n"))
                putJsonArray("rows") { for ((here, there) in rowsNow) addJsonArray { add(here); add(there) } }
            }
            project.data { ds -> ds.sql("UPDATE ${ProjectFormat.ORIGINALS_TABLE} SET next = ${quote(next.toString())} WHERE layer_id = ${quote(original.layerId)}") }
            // Nobody has saved or opened it while this was made.
            check(now)
            InPlace.commit(file, now.stamps, beforeStep)
            settle(project, original)
            return done
        } catch (e: IOException) {
            InPlace.drop(file)
            throw NotWritten(NO_PLACE, e.message ?: "cannot write beside ${file.name}")
        } catch (e: Exception) {
            InPlace.drop(file)
            throw e
        }
    }

    /** For tests: hears of each step of putting a file in its place, and may throw as if the power went. */
    internal var beforeStep: (String) -> Unit = {}

    // Whether [original]'s file may be written: it is there, whole, as it was, and nobody has it open.
    private fun check(original: Original) {
        val file = original.file
        if (!file.isFile) throw NotWritten(GONE, "${file.path} is not there")
        InPlace.missing(file).let { if (it.isNotEmpty()) throw NotWritten(INCOMPLETE, "${file.name} has no ${it.joinToString(" and no ")}", it.joinToString { e -> ".$e" }) }
        val busy = try {
            InPlace.busy(file)
        } catch (e: IOException) {
            throw NotWritten(NO_PLACE, e.message ?: "${file.name} cannot be written")
        }
        if (busy != null) throw NotWritten(IN_USE, "$busy says another program has ${file.name} open", busy)
        if (!InPlace.unchanged(file, original.stamps)) throw NotWritten(CHANGED, "${file.name} was changed by another program")
        // The copy kept, the copy changed, and room for what comes more.
        val needed = InPlace.files(file).sumOf(File::length) * 3 + ROOM
        if ((file.absoluteFile.parentFile.usableSpace).let { it in 1 until needed }) throw NotWritten(NO_ROOM, "there is no room beside ${file.name}")
    }

    /**
     * Ends what a write cut short left of [original]'s file, and has the
     * project know what is in it: when the file is as that write made it, its
     * changes are done, else they are still to be made. Not known while the
     * file is not there, on a card taken out say: looked at again next time.
     */
    internal fun settle(project: Project, original: Original) {
        if (original.file.absoluteFile.parentFile?.isDirectory == true) InPlace.recover(original.file)
        if (!original.file.isFile) return
        val id = quote(original.layerId)
        val next = project.data { ds -> rows(ds, "SELECT next FROM ${ProjectFormat.ORIGINALS_TABLE} WHERE layer_id = $id") }.singleOrNull()?.get("next")?.let { Json.parseToJsonElement(it).jsonObject } ?: return
        val made = stamps(next.getValue("stamps").jsonPrimitive.content)
        val now = if (InPlace.unchanged(original.file, made)) InPlace.stamp(original.file) else null
        project.data { ds ->
            ds.transaction {
                if (now != null) {
                    ds.sql("DELETE FROM ${ProjectFormat.ORIGINAL_EDITS_TABLE} WHERE layer_id = $id AND seq <= ${next.getValue("last").jsonPrimitive.long}")
                    ds.sql("DELETE FROM ${ProjectFormat.ORIGINAL_ROWS_TABLE} WHERE layer_id = $id")
                    put(ds, original.layerId, next.getValue("rows").jsonArray.associate { r -> r.jsonArray.let { it[0].jsonPrimitive.long to it[1].jsonPrimitive.long } })
                    // Another layer of the same file is of it as it is now too.
                    ds.sql("UPDATE ${ProjectFormat.ORIGINALS_TABLE} SET stamps = ${quote(now.joinToString("\n"))} WHERE path = ${quote(original.file.path)}")
                }
                ds.sql("UPDATE ${ProjectFormat.ORIGINALS_TABLE} SET next = NULL WHERE layer_id = $id")
            }
        }
    }

    // Makes [changes] in [copy], the file's own copy; [fids] (here to there) is as it is there after.
    private fun change(project: Project, layer: Project.Layer, original: Original, names: Map<String, String>, copy: File, changes: List<Change>, fids: MutableMap<Long, Long>, kept: String): Written {
        val shapefile = copy.extension.equals("shp", ignoreCase = true)
        val from = project.target(layer.name).store
        var (changed, added, deleted) = Triple(0, 0, 0)
        val without = LinkedHashSet<String>()
        // By fid there, what was to be written, to be read back.
        val wanted = LinkedHashMap<Long, JsonObject>()
        saying(copy, changes.any { c -> from.feature(c.fid)?.properties?.values.orEmpty().any { v -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty().any { it.code > 0x7f } } }) {
            VectorDataset.open(copy.path, update = true).use { ds ->
                val to = VectorLayerStore(ds, original.source)
                val single = (Json.parseToJsonElement(ds.layerInfo(original.source)).jsonObject["geometryType"] as? JsonPrimitive)?.contentOrNull.orEmpty().uppercase().let { "MULTI" !in it && "GEOMETRY" !in it && it.isNotEmpty() }
                val taken = to.fields.map { it.name }.toSet()
                val texts = to.fields.filter { it.type == FieldType.STRING }.map { it.name }.toSet()
                val count = rowCount(ds, original.source)
                fun values(f: org.geocrew.core.edit.Feature, fields: Set<String>): JsonObject = JsonObject(
                    fields.mapNotNull { id ->
                        val name = names[id] ?: return@mapNotNull null // deleted here since: the file keeps it
                        val there = original.fields[id]?.takeIf { it in taken }
                        val value = f.properties[name] ?: JsonNull
                        if (there == null) null.also { if (value !is JsonNull) without += name } else there to value
                    }.toMap(),
                )
                val write = {
                    for (c in changes) {
                        val there = fids[c.fid] ?: continue
                        if (c.gone) continue
                        val f = from.feature(c.fid) ?: continue
                        val set = values(f, c.fields)
                        if (set.isEmpty() && !c.geometry) continue
                        to.update(there, set, c.geometry, if (c.geometry) f.geometry?.let { if (single) alone(it) else it } else null)
                        wanted[there] = set
                        changed++
                    }
                    for (c in changes) if (c.gone) fids.remove(c.fid)?.let { there ->
                        to.delete(there)
                        wanted.remove(there)
                        deleted++
                    }
                }
                if (shapefile) write() else ds.transaction { write() }
                if (shapefile && deleted > 0) {
                    // A Shapefile only marks what is deleted; without them its features are numbered anew, in their order.
                    ds.sql("REPACK ${original.source}")
                    val places = fids.values.sorted().withIndex().associate { (at, there) -> there to at.toLong() }
                    fids.replaceAll { _, there -> places.getValue(there) }
                    wanted.entries.map { (there, set) -> places.getValue(there) to set }.let { wanted.clear(); wanted += it }
                }
                val add = {
                    for (c in changes) {
                        if (c.gone || c.fid in fids) continue
                        val f = from.feature(c.fid) ?: continue
                        val set = values(f, names.keys)
                        val there = to.add(f.geometry?.let { if (single) alone(it) else it }, set)
                        fids[c.fid] = there
                        wanted[there] = set
                        added++
                    }
                }
                if (shapefile) add() else ds.transaction { add() }
                if (!shapefile) fixFeatureCounts(ds, listOf(original.source))
                check(rowCount(ds, original.source) == count + added - deleted) { "${copy.name} did not take the changes" }
                texts
            }.let { texts ->
                // Read again from what is on the disk: a text cut to the field's width, a character its encoding has not.
                var short = 0
                VectorDataset.open(copy.path, update = false).use { ds ->
                    val store = VectorLayerStore(ds, original.source)
                    for ((there, set) in wanted) {
                        val has = checkNotNull(store.feature(there)) { "${copy.name} lost feature $there" }.properties
                        short += set.count { (name, value) -> !same(value, has[name], name in texts) }
                    }
                }
                return@saying Written(changed, added, deleted, short, without.toList(), kept)
            }
        }.also { done ->
            for (end in listOf("-wal", "-shm", "-journal")) File(copy.path + end).let { if (it.length() > 0) error("${copy.name} was not closed whole") else it.delete() }
            return done
        }
    }

    private fun same(wanted: JsonElement, has: JsonElement?, text: Boolean): Boolean {
        val (a, b) = listOf(wanted, has ?: JsonNull).map { v -> (v as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty() }
        if (a == b || a.isBlank() && b.isBlank()) return true
        if (text) return a.trimEnd() == b.trimEnd()
        val (x, y) = (wanted as? JsonPrimitive)?.doubleOrNull to (has as? JsonPrimitive)?.doubleOrNull
        return if (x != null && y != null) kotlin.math.abs(x - y) <= kotlin.math.abs(x) * 1e-9 else a.take(10) == b.take(10).replace('/', '-')
    }

    // [work] on Shapefile [copy], read and written in the encoding its text is in though it does not say so; with nothing to go by and
    // [wide] characters to write, it is in UTF-8 and says that from now on.
    private fun <T> saying(copy: File, wide: Boolean, work: () -> T): T {
        if (!copy.extension.equals("shp", ignoreCase = true)) return work()
        val files = InPlace.files(copy)
        val dbf = files.firstOrNull { it.extension.equals("dbf", ignoreCase = true) } ?: return work()
        if (files.any { it.extension.equals("cpg", ignoreCase = true) }) return work()
        val cpg = File(copy.parentFile, copy.nameWithoutExtension + ".cpg")
        if (ShapefileText.undeclared(copy) != null) {
            cpg.writeText("936")
            // The set of files stays what it was: whoever reads it knows how already.
            return try { work() } finally { cpg.delete() }
        }
        val said = dbf.inputStream().use { input -> ByteArray(32).also { input.read(it) } }[29].toInt() != 0
        if (wide && !said) cpg.writeText("UTF-8")
        return work()
    }

    /** Lets [read] read [file], a Shapefile in GBK that does not say so with its Chinese right: from copies in [scratch], as the file itself is not to be touched. */
    internal fun <T> reading(file: File, scratch: File, read: (VectorDataset) -> T): T {
        scratch.deleteRecursively()
        scratch.mkdirs()
        try {
            for (f in InPlace.files(file)) f.copyTo(File(scratch, f.name))
            val copy = File(scratch, file.name)
            return saying(copy, wide = false) { VectorDataset.open(copy.path, update = false).use(read) }
        } finally {
            scratch.deleteRecursively()
        }
    }

    // A geometry of several parts that has one as that one: the file's layer has single ones.
    private fun alone(g: JsonObject): JsonObject {
        val type = (g["type"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val part = (g["coordinates"] as? kotlinx.serialization.json.JsonArray)?.singleOrNull()
        return if (type.startsWith("Multi") && part != null) JsonObject(mapOf("type" to JsonPrimitive(type.removePrefix("Multi")), "coordinates" to part)) else g
    }

    private fun flag(text: String?) = text != null && text.toDoubleOrNull() != 0.0
    private fun stamps(text: String?) = text.orEmpty().split("\n").mapNotNull(InPlace.Stamp::of)
    private fun made(ds: VectorDataset) = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.ORIGINALS_TABLE}'").isNotEmpty()

    private val TABLES = listOf(ProjectFormat.ORIGINALS_TABLE, ProjectFormat.ORIGINAL_ROWS_TABLE, ProjectFormat.ORIGINAL_EDITS_TABLE)
    private const val ROOM = 16L * 1024 * 1024

    const val GONE = "original_gone"
    const val INCOMPLETE = "original_incomplete"
    const val IN_USE = "original_in_use"
    const val CHANGED = "original_changed"
    const val NO_PLACE = "original_no_place"
    const val NO_ROOM = "original_no_room"
}
