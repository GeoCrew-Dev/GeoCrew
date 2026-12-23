package org.geocrew.storage

import java.io.File
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.edit.Attachment
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.VectorDataset

/**
 * Photos and other files in a GeoPackage, tied to its features as the
 * Related Tables Extension has it: in a table of media, with the bytes in
 * its column data and their type in content_type, as [AttachmentTables.pack]
 * writes them and other programs may.
 */
internal object PackedFiles {
    /**
     * Gives the features of [layer], just imported from layer [from] of
     * [source], the files theirs have there, as attachments of their own; [fids]
     * says which feature each became, by the fid it had. Left out: a row with
     * nothing in it, a file over [AttachmentTables.MAX_PACKED], and what
     * the phone has no room for. The files it brought into the project join [made].
     */
    fun attach(source: VectorDataset, from: String, project: Project, layer: String, fids: Map<Long, Long>, made: MutableList<File>): KmzPhotos.Counts {
        fun has(table: String) = rows(source, "SELECT name FROM sqlite_master WHERE type IN ('table', 'view') AND lower(name) = lower(${quote(table)})").isNotEmpty()
        if (!has("gpkgext_relations")) return KmzPhotos.Counts(0, 0)
        val held = LinkedHashMap<Long, ArrayList<Attachment>>()
        // The same file of several features is read once.
        val kept = HashMap<Pair<String, String>, AttachmentFiles.Stored?>()
        var taken = 0
        var leftOut = 0
        val relations = rows(source, "SELECT mapping_table_name AS map, related_table_name AS media, related_primary_column AS key FROM gpkgext_relations WHERE lower(base_table_name) = lower(${quote(from)}) ORDER BY id")
        for (relation in relations) {
            val map = relation["map"] ?: continue
            val media = relation["media"] ?: continue
            if (!has(map) || !has(media)) continue
            val columns = columns(source, media)
            if ("data" !in columns || "content_type" !in columns) continue // no table of media
            val key = ProjectFormat.identifier(relation["key"]?.takeIf { it.lowercase() in columns } ?: "id")
            val table = ProjectFormat.identifier(media)
            val order = if ("position" in columns(source, map)) "m.position" else "m.related_id"
            val name = listOf("name", "title", "file_name", "filename").firstOrNull { it in columns }?.let { "a.$it" } ?: "NULL"
            val meta = if ("meta" in columns) "a.meta" else "NULL"
            val links = rows(
                source,
                "SELECT (m.base_id + 0) AS holder, CAST(m.related_id AS TEXT) AS related, a.content_type AS type, length(a.data) AS size, $name AS name, $meta AS meta " +
                    "FROM ${ProjectFormat.identifier(map)} m JOIN $table a ON a.$key = m.related_id ORDER BY m.base_id, $order",
            )
            for ((i, link) in links.withIndex()) {
                LongWork.at(i, links.size)
                val to = fids[link["holder"]?.toDoubleOrNull()?.toLong()] ?: continue
                val related = link["related"] ?: continue
                val type = link["type"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"
                val stored = kept.getOrPut(media to related) {
                    val size = link["size"]?.toDoubleOrNull()?.toLong() ?: 0
                    if (size !in 1..AttachmentTables.MAX_PACKED || !KmzPhotos.hasRoom(project.attachments, size)) return@getOrPut null
                    val out = File.createTempFile("geocrew-packed", null)
                    try {
                        read(source, "$table a WHERE a.$key = ${quote(related)}", size, out)
                        AttachmentFiles.store(project.attachments, out, type, made)
                    } catch (_: Exception) {
                        null // one that cannot be read is left out; the rest still come
                    } finally {
                        out.delete()
                    }
                }
                if (stored == null) {
                    leftOut++
                    continue
                }
                val called = link["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: "$related${AttachmentFiles.fileOf(File(""), "", type).name}"
                val about = link["meta"]?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                held.getOrPut(to) { ArrayList() } += Attachment(UUID.randomUUID().toString(), stored.file, stored.type, stored.size, called, stored.thumb, about)
                taken++
            }
        }
        val store = project.target(layer).store
        for ((fid, attachments) in held) store.setAttachments(fid, attachments)
        return KmzPhotos.Counts(taken, leftOut)
    }

    // The bytes in column data of the row [where] picks, [size] of them, written to [out] a piece at a time.
    private fun read(source: VectorDataset, where: String, size: Long, out: File) {
        out.outputStream().buffered().use { stream ->
            var at = 0L
            while (at < size) {
                val piece = rows(source, "SELECT hex(substr(CAST(a.data AS BLOB), ${at + 1}, $PIECE)) AS piece FROM $where").single()["piece"].orEmpty()
                check(piece.isNotEmpty()) { "the file ends before its size" }
                for (i in piece.indices step 2) stream.write((Character.digit(piece[i], 16) shl 4) or Character.digit(piece[i + 1], 16))
                at += piece.length / 2
            }
        }
    }

    // The names of the columns of [table], in lower case.
    private fun columns(source: VectorDataset, table: String): Set<String> =
        rows(source, "SELECT name FROM pragma_table_info(${quote(table)})").mapNotNullTo(HashSet()) { it["name"]?.lowercase() }

    private const val PIECE = 2 * 1024 * 1024
}
