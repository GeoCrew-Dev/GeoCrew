package org.geocrew.storage

import org.geocrew.core.edit.Saved
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.VectorDataset

/** When the features added on this phone were ([ProjectFormat.MADE_TABLE]), written in the save's own transaction. */
internal object MadeTimes {
    /** Records what a save of layer [layerId] added, and forgets what it deleted. */
    fun record(ds: VectorDataset, layerId: String, changes: List<Saved>, now: Long = System.currentTimeMillis()) {
        val added = changes.filter { it.added && !it.deleted }
        if (added.isNotEmpty()) {
            ds.sql(ProjectFormat.MADE_SCHEMA)
            for (some in added.chunked(200)) {
                ds.sql(
                    "INSERT OR REPLACE INTO ${ProjectFormat.MADE_TABLE} (layer_id, fid, at) VALUES " +
                        some.joinToString { "(${quote(layerId)}, ${it.fid}, ${(it.times.values + listOfNotNull(it.geometryTime)).minOrNull() ?: now})" },
                )
            }
        }
        val deleted = changes.filter { it.deleted }.map { it.fid }
        if (deleted.isEmpty() || !exists(ds, ProjectFormat.MADE_TABLE)) return
        for (some in deleted.chunked(500)) ds.sql("DELETE FROM ${ProjectFormat.MADE_TABLE} WHERE layer_id = ${quote(layerId)} AND fid IN (${some.joinToString()})")
    }

    /** When each saved feature of layer [layerId] was made, for those it is known of, by fid. */
    fun of(ds: VectorDataset, layerId: String): Map<Long, Long> {
        if (!exists(ds, ProjectFormat.MADE_TABLE)) return emptyMap()
        return rows(ds, "SELECT fid AS made_fid, at FROM ${ProjectFormat.MADE_TABLE} WHERE layer_id = ${quote(layerId)}")
            .mapNotNull { r -> r["made_fid"]?.toDoubleOrNull()?.toLong()?.let { fid -> r["at"]?.toDoubleOrNull()?.toLong()?.let { fid to it } } }.toMap()
    }

    fun forgetLayer(ds: VectorDataset, layerId: String) {
        if (exists(ds, ProjectFormat.MADE_TABLE)) ds.sql("DELETE FROM ${ProjectFormat.MADE_TABLE} WHERE layer_id = ${quote(layerId)}")
    }

    private fun exists(ds: VectorDataset, table: String): Boolean = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()
}
