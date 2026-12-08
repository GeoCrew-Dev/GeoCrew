package org.geocrew.core.sync

/**
 * Workspace types (protocol v1 4.8, ADR 0019): each a preset for the base
 * role's permissions, the same table the server fills a new workspace in by.
 * A workspace is of a type while its base role matches the preset on the
 * permissions the table names; otherwise it is custom ([of] gives null).
 */
object WorkspaceTypes {
    const val SHARED = "shared"
    const val COLLAB = "collab"
    const val OWN = "own"
    const val SECRET = "secret"

    /** The types in the order they are offered; [SHARED] is the default. */
    val ALL = listOf(SHARED, COLLAB, OWN, SECRET)

    private fun preset(view: Level, keep: Level, edit: Level, export: Level, links: Level) = mapOf(
        Workspace.VIEW_ROWS to view, Workspace.KEEP_ROWS to keep, Workspace.EDIT_ROWS to edit, Workspace.DELETE_ROWS to edit,
        Workspace.EXPORT_DATA to export, CREATE_VIEW_LINKS to links, CREATE_AI_LINKS to links,
    )

    /** What each type sets on the base role; the base role's other permissions stay as they are. */
    val PRESETS: Map<String, Map<String, Level>> = mapOf(
        SHARED to preset(Level.ALL, Level.ALL, Level.ALL, Level.ALL, Level.ALL),
        COLLAB to preset(Level.ALL, Level.TEAM, Level.ALL, Level.ALL, Level.ALL),
        OWN to preset(Level.OWN, Level.OWN, Level.OWN, Level.ALL, Level.ALL),
        SECRET to preset(Level.ALL, Level.NONE, Level.ALL, Level.NONE, Level.NONE),
    )

    /** The type a base role with [permissions] is of, or null for a custom one. A base role that does not say sees and keeps all (4.2). */
    fun of(permissions: Map<String, Level>): String? = PRESETS.entries.firstOrNull { (_, preset) ->
        preset.all { (perm, level) -> (permissions[perm] ?: absent(perm)) == level }
    }?.key

    /** The base role's [permissions] made type [type]: the preset's permissions set, the others kept. */
    fun applied(permissions: Map<String, Level>, type: String): Map<String, Level> =
        permissions + requireNotNull(PRESETS[type]) { "workspace type $type" }

    private fun absent(perm: String) = if (perm == Workspace.VIEW_ROWS || perm == Workspace.KEEP_ROWS) Level.ALL else Level.NONE

    private const val CREATE_VIEW_LINKS = "create_view_links"
    private const val CREATE_AI_LINKS = "create_ai_links"
}

/**
 * What this member may do, worked out by the server (protocol v1 5.8): every
 * permission overall, and the per-layer ones on each shared layer the member
 * sees; [version] is the access_version it was worked out at.
 */
data class MyAccess(val version: Long, val leader: Boolean, val permissions: Map<String, Level>, val layers: Map<String, Map<String, Level>>) {
    /** The level of [perm] on [layer], or overall when the layer is not listed (one the member does not see is not there). */
    fun level(perm: String, layer: String? = null): Level = layer?.let { layers[it]?.get(perm) } ?: permissions[perm] ?: Level.NONE

    /** The least this phone may keep of any shared layer, or overall (protocol v1 4.9). */
    val leastKept: Level get() = (layers.values.mapNotNull { it[Workspace.KEEP_ROWS] } + level(Workspace.KEEP_ROWS)).min()

    /**
     * The shared layers this access shows or keeps more of than [before] did (protocol v1 10.4 step 3): layers
     * newly seen, and those whose view_rows or keep_rows went up; every layer for a member who became the leader.
     * Their rows from before never came in the pulls since, so they are pulled again from the start. Nothing when
     * [before] is not known: a member's first pull starts from the start anyway.
     */
    fun widenedFrom(before: MyAccess?): Set<String> {
        if (before == null) return emptySet()
        if (leader && !before.leader) return layers.keys
        return layers.filter { (id, now) ->
            val was = before.layers[id] ?: return@filter true
            listOf(Workspace.VIEW_ROWS, Workspace.KEEP_ROWS).any { perm ->
                val level = now[perm] ?: level(perm)
                val earlier = was[perm] ?: before.level(perm)
                level > earlier
            }
        }.keys
    }

    /** Whether this member sees shared layer [layer]: it is listed, and not with view_layer off. */
    fun sees(layer: String): Boolean = layers[layer]?.let { leader || (it[Workspace.VIEW_LAYER] ?: Level.ALL) != Level.NONE } == true

    /** Whether only this member's own rows of [layer] show to them (view_rows own); never for the leader. */
    fun onlyOwnRows(layer: String): Boolean = !leader && level(Workspace.VIEW_ROWS, layer) <= Level.OWN

    /**
     * What this access shows less of than [before] did (protocol v1 10.4 step 2): the shared layers [before] saw that
     * this one does not, and those whose view_rows went down to own. Nothing when [before] is not known, or for the
     * leader, who sees all.
     */
    fun narrowedFrom(before: MyAccess?): Narrowed {
        if (before == null || leader) return Narrowed()
        val was = before.layers.keys.filter(before::sees)
        return Narrowed(
            hidden = was.filterTo(HashSet()) { !sees(it) },
            ownOnly = was.filterTo(HashSet()) { sees(it) && onlyOwnRows(it) && !before.onlyOwnRows(it) },
        )
    }
}

/**
 * Shared layers a member came to see less of (protocol v1 10.4 step 2): [hidden] ones no longer seen at all, and
 * [ownOnly] ones where only the member's own rows show now. The rows that went out of sight go from the phone.
 */
data class Narrowed(val hidden: Set<String> = emptySet(), val ownOnly: Set<String> = emptySet()) {
    fun isEmpty(): Boolean = hidden.isEmpty() && ownOnly.isEmpty()

    /**
     * This narrowing and [other] as access [now] leaves them, for one not done yet when the access changed again: a
     * layer seen again with all its rows drops out, one seen again with only one's own rows is [ownOnly], one no
     * longer seen is [hidden]. Nothing for the leader.
     */
    fun plus(other: Narrowed, now: MyAccess): Narrowed {
        if (now.leader) return Narrowed()
        val all = hidden + ownOnly + other.hidden + other.ownOnly
        return Narrowed(
            hidden = all.filterTo(HashSet()) { !now.sees(it) },
            ownOnly = all.filterTo(HashSet()) { now.sees(it) && now.onlyOwnRows(it) },
        )
    }
}
