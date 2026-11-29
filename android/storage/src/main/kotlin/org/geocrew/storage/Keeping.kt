package org.geocrew.storage

import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Workspace
import org.geocrew.nativelib.VectorDataset

/**
 * What a team's project may keep on this phone (protocol v1 4.9, ADR 0019),
 * written into the project at each sync, so that putting it away needs no
 * network and no account: this member's id, keep_rows on each shared layer
 * and overall, the keep lease, and when the server last answered.
 */
internal object Keeping {
    const val TABLE = "geocrew_keep"
    private const val SCHEMA = "CREATE TABLE IF NOT EXISTS $TABLE (layer_id TEXT PRIMARY KEY NOT NULL, level TEXT NOT NULL)"

    // The overall level, under a layer id no layer has.
    private const val OVERALL = "*"
    private const val MEMBER = "keep_member"
    private const val LEASE = "keep_lease_days"
    private const val CONTACT = "keep_contact"
    private const val EXPORT = "keep_export"

    private const val DAY = 24 * 60 * 60 * 1000L

    /** The rules of one project. */
    data class Policy(val member: String, val levels: Map<String, Level>, val overall: Level, val leaseDays: Int, val contact: Long, val export: Boolean = false) {
        /**
         * What may stay of layer [layer] at time [now], or once the phone left
         * the team ([leaving]): team-kept rows are put away to one's own after
         * the lease without the server, and on leaving.
         */
        fun level(layer: String, now: Long, leaving: Boolean = false): Level {
            val l = levels[layer] ?: overall
            return if (l == Level.TEAM && (leaving || leaseOver(now))) Level.OWN else l
        }

        /** Whether the lease has run out: [leaseDays] (0: never) without an answer from the server. */
        fun leaseOver(now: Long): Boolean = leaseDays > 0 && now - contact > leaseDays * DAY

        /** Whether anything at all stays once the phone left the team: some layer keeps one's own rows or more. */
        val keepsAfterLeaving: Boolean get() = (levels.values + overall).any { it != Level.NONE }

        /** Whether some layer keeps less than all, which a closing project puts away. */
        fun puts(now: Long, leaving: Boolean = false): Boolean =
            (levels.keys.map { level(it, now, leaving) } + level(OVERALL, now, leaving)).any { it < Level.TEAM }
    }

    /** Writes [member]'s rules from [access], the lease, and that the server answered at [now]. */
    fun record(ds: VectorDataset, member: String, access: MyAccess, leaseDays: Int, now: Long) {
        ds.sql(SCHEMA)
        ds.sql("DELETE FROM $TABLE")
        val levels = access.layers.mapNotNull { (id, set) -> set[Workspace.KEEP_ROWS]?.let { id to it } } +
            (OVERALL to access.level(Workspace.KEEP_ROWS))
        for ((id, level) in levels) ds.sql("INSERT INTO $TABLE (layer_id, level) VALUES (${quote(id)}, ${quote(level.wire)})")
        put(ds, MEMBER, member)
        put(ds, LEASE, leaseDays.toString())
        put(ds, CONTACT, now.toString())
        put(ds, EXPORT, (access.level(Workspace.EXPORT_DATA) == Level.ALL).toString())
    }

    /** The server answered at [now]: the lease starts again. */
    fun contact(ds: VectorDataset, now: Long) {
        if (exists(ds, TABLE)) put(ds, CONTACT, now.toString())
    }

    /** The rules gone: the project keeps everything, as one not in a team or the leader's. */
    fun clear(ds: VectorDataset) {
        if (exists(ds, TABLE)) ds.sql("DROP TABLE $TABLE")
        ds.sql("DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key IN (${listOf(MEMBER, LEASE, CONTACT, EXPORT).joinToString { quote(it) }})")
    }

    /** The project's rules, or null when it has none: then it keeps nothing of the team's when put away (ADR 0018). */
    fun policy(ds: VectorDataset): Policy? {
        if (!exists(ds, TABLE)) return null
        val about = rows(ds, "SELECT key, value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key IN (${listOf(MEMBER, LEASE, CONTACT, EXPORT).joinToString { quote(it) }})")
            .associate { it["key"] to it["value"] }
        val member = about[MEMBER] ?: return null
        val levels = rows(ds, "SELECT layer_id, level FROM $TABLE").mapNotNull { r ->
            val level = when (r["level"]) {
                "none" -> Level.NONE
                "own" -> Level.OWN
                "team" -> Level.TEAM
                "all" -> Level.ALL
                else -> null
            }
            r["layer_id"]?.let { id -> level?.let { id to it } }
        }.toMap()
        return Policy(member, levels - OVERALL, levels[OVERALL] ?: Level.NONE, about[LEASE]?.toIntOrNull() ?: 0, about[CONTACT]?.toLongOrNull() ?: 0, about[EXPORT] == "true")
    }

    private fun exists(ds: VectorDataset, table: String): Boolean =
        rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()

    private fun put(ds: VectorDataset, key: String, value: String) {
        ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES (${quote(key)}, ${quote(value)})")
    }
}
