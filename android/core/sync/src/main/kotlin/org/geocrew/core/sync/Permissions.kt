package org.geocrew.core.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * How far a permission reaches: plain permissions are [NONE] or [ALL]; edit_rows,
 * delete_rows, view_rows and keep_rows also take [OWN] (rows one created), and
 * keep_rows [TEAM] (every visible row while in the workspace, own rows after).
 */
enum class Level {
    NONE, OWN, TEAM, ALL;

    /** How the protocol writes this level of a named-level permission. */
    val wire: String get() = name.lowercase()

    companion object {
        /** How the protocol writes [level] of [perm]: a name for the permissions with named levels, true or false for the rest. */
        fun json(perm: String, level: Level): JsonPrimitive =
            if (perm in Workspace.NAMED_LEVELS) JsonPrimitive(level.wire) else JsonPrimitive(level == ALL)

        /** false, true, "none", "own", "team" or "all", as the protocol writes a level. */
        fun of(json: JsonElement): Level {
            val p = json as? JsonPrimitive ?: throw IllegalArgumentException("permission level $json")
            if (!p.isString) return when (p.booleanOrNull) {
                true -> ALL
                false -> NONE
                null -> throw IllegalArgumentException("permission level $json")
            }
            return when (p.content) {
                "none" -> NONE
                "own" -> OWN
                "team" -> TEAM
                "all" -> ALL
                else -> throw IllegalArgumentException("permission level $json")
            }
        }
    }
}

/**
 * A named set of permissions; a higher [position] is more senior. Its
 * [layerDefaults] act as its override on every layer without one of its own,
 * layers made later too (protocol v1 4.4).
 */
data class Role(val position: Int, val permissions: Map<String, Level>, val layerDefaults: Map<String, Level> = emptyMap())

/**
 * What a member may do in a workspace (protocol v1 4; ADR 0009), as the server
 * decides it: the same as server/internal/perm, checked against the cases in
 * protocol/testdata/permissions, so that offline the phone reaches the answers
 * the server will. [members] gives each member's roles besides the base role
 * ([BASE]); [layers] each layer's overrides, by role and permission.
 */
data class Workspace(
    val leader: String,
    val roles: Map<String, Role>,
    val members: Map<String, List<String>>,
    val layers: Map<String, Map<String, Map<String, Level>>> = emptyMap(),
) {
    private fun rolesOf(member: String) = listOf(BASE) + members[member].orEmpty()

    /**
     * [member]'s level of [perm], on [layer] when given. Layer overrides work
     * as in Discord: the base role's override replaces the combined role
     * permissions; if other roles of the member override the same permission,
     * the highest of those replaces it again.
     */
    fun level(member: String, perm: String, layer: String? = null): Level {
        if (member == leader) return Level.ALL
        if (member !in members) return Level.NONE
        var v = if (perm == VIEW_LAYER) Level.ALL else Level.NONE
        for (r in rolesOf(member)) {
            val l = roles[r]?.permissions?.get(perm) ?: if (r == BASE) BASE_DEFAULT[perm] else null
            if (l != null && l > v) v = l
        }
        if (layer == null) return v
        val overrides = layers[layer].orEmpty()
        overrides[BASE]?.get(perm)?.let { v = it }
        val own = members[member].orEmpty().mapNotNull { overrides[it]?.get(perm) ?: roles[it]?.layerDefaults?.get(perm) }
        if (own.isNotEmpty()) v = own.max()
        return v
    }

    /** Whether [member] holds [perm] at all (without layer overrides); safety rights belong to every member. */
    fun has(member: String, perm: String): Boolean =
        if (perm in SAFETY) member in members || member == leader else level(member, perm) > Level.NONE

    /**
     * Whether [a] and [b] may write to each other directly (protocol v1 11.2): always while the workspace lets
     * members ([memberDms], 5.1); otherwise one of them leads or manages members, as the server checks.
     */
    fun mayMessageDirectly(memberDms: Boolean, a: String, b: String): Boolean =
        memberDms || listOf(a, b).any { it == leader || has(it, MANAGE_MEMBERS) }

    /** Whether [member] sees a row on [layer] made by [owner]: the layer, and the row unless view_rows is own and someone else made it. */
    fun canSeeRow(member: String, layer: String, owner: String): Boolean =
        level(member, VIEW_LAYER, layer) != Level.NONE && (level(member, VIEW_ROWS, layer) == Level.ALL || owner == member)

    /** Whether [member] may edit (edit_rows) or delete (delete_rows) a row on [layer] made by [owner]; seeing the row is needed too. */
    fun canTouchRow(member: String, perm: String, layer: String, owner: String): Boolean {
        if (!canSeeRow(member, layer, owner)) return false
        return when (level(member, perm, layer)) {
            Level.ALL, Level.TEAM -> true
            Level.OWN -> owner == member
            Level.NONE -> false
        }
    }

    /** The position of [member]'s most senior role; the leader outranks everyone. */
    fun rank(member: String): Int {
        if (member == leader) return Int.MAX_VALUE
        var best = roles[BASE]?.position ?: 0
        for (r in members[member].orEmpty()) roles[r]?.position?.let { if (it > best) best = it }
        return best
    }

    /** Whether [actor] may edit or delete [role] (via manage_roles), or give it to someone (via manage_members): it must sit below [actor]'s most senior role. */
    fun canManageRole(actor: String, role: String, via: String): Boolean {
        if (actor == leader) return true
        val r = roles[role] ?: return false
        return has(actor, via) && r.position < rank(actor)
    }

    /** Whether [actor] may set [perm] to [level] on [role]: able to manage the role, and holding [perm] at that level or higher. */
    fun canGrant(actor: String, role: String, perm: String, level: Level): Boolean =
        actor == leader || (canManageRole(actor, role, MANAGE_ROLES) && level(actor, perm) >= level)

    /** Whether [actor] may change [target]'s roles or remove them: manage_members, and outranking [target]. Nobody so manages the leader or themselves. */
    fun canManageMember(actor: String, target: String): Boolean {
        if (target !in members || target == leader || actor == target) return false
        if (actor == leader) return true
        return has(actor, MANAGE_MEMBERS) && rank(target) < rank(actor)
    }

    /**
     * Whether [actor] may set [role]'s overrides on a layer to [set]: as for
     * [canGrant], for overridable permissions only. Overrides on the base role
     * bind everyone, those ranked above [actor] too, so only the leader sets them.
     */
    fun canSetOverride(actor: String, role: String, set: Map<String, Level>): Boolean {
        if (actor == leader) return true
        if (role == BASE || !canManageRole(actor, role, MANAGE_ROLES)) return false
        return set.all { (perm, level) -> perm in OVERRIDABLE && level(actor, perm) >= level }
    }

    companion object {
        /** The role every member has. */
        const val BASE = "member"

        const val MANAGE_MEMBERS = "manage_members"
        const val MANAGE_ROLES = "manage_roles"
        const val EDIT_ROWS = "edit_rows"
        const val DELETE_ROWS = "delete_rows"
        const val VIEW_ROWS = "view_rows"
        const val KEEP_ROWS = "keep_rows"
        const val EXPORT_DATA = "export_data"

        /** Set per layer only; without an override everyone sees every layer. */
        const val VIEW_LAYER = "view_layer"

        /** The permissions whose levels have names (protocol v1 4.2); the others are true or false. */
        val NAMED_LEVELS = setOf(EDIT_ROWS, DELETE_ROWS, VIEW_ROWS, KEEP_ROWS)

        /** The permissions a layer override may set. */
        val OVERRIDABLE = setOf(VIEW_LAYER, VIEW_ROWS, KEEP_ROWS, EDIT_ROWS, DELETE_ROWS)

        /** What the base role has of these when it does not say: workspaces made before them see and keep everything. */
        private val BASE_DEFAULT = mapOf(VIEW_ROWS to Level.ALL, KEEP_ROWS to Level.ALL)

        /** Rights every member has, which no setting takes away. */
        val SAFETY = setOf("send_sos", "answer_rollcall", "report_outing", "leave", "share_location")

        /**
         * The read-only preset (ADR 0009, protocol v1 4.4): a role with no
         * permissions of its own whose layer defaults take editing and deleting
         * away on every layer; also what "layer read-only" puts on the base role
         * of one layer.
         */
        val READ_ONLY = mapOf(EDIT_ROWS to Level.NONE, DELETE_ROWS to Level.NONE)
    }
}
