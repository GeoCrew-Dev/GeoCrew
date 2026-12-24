package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MyAccess

/**
 * The workspace a project syncs with, on server [server], and how this phone
 * signs in to it: as [member], with the device's [token] (protocol v1 3.4).
 * [pin] is the server's key the phone takes, when no certificate authority
 * vouches for it (ADR 0014). [path] is the folder of the project the account
 * was made for: a project with its id elsewhere is a copy (ADR 0008).
 * [background]: the user keeps it connected while the app is not in front.
 */
data class SyncAccount(
    val server: String,
    val workspace: String,
    val member: String,
    val token: String,
    val pin: String? = null,
    val path: String? = null,
    val background: Boolean = false,
)

/**
 * Each project's [SyncAccount], by project id, in [dir]: the app's own
 * storage, left out of backups. The token is a secret (threat model), so it is
 * never written into the project, which people copy and share.
 */
internal class SyncAccounts(private val dir: File) {
    fun of(project: String): SyncAccount? = read(file(project))

    private fun read(file: File): SyncAccount? {
        if (!file.isFile) return null
        val o = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return null
        fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        return SyncAccount(text("server") ?: return null, text("workspace") ?: return null, text("member") ?: return null, text("token") ?: return null, text("pin"), text("path"), text("background") == "true")
    }

    // Written under another name first: a file cut short never stands for an account.
    fun put(project: String, account: SyncAccount) {
        dir.mkdirs()
        val json = buildJsonObject {
            put("server", account.server)
            put("workspace", account.workspace)
            put("member", account.member)
            put("token", account.token)
            account.pin?.let { put("pin", it) }
            account.path?.let { put("path", it) }
            if (account.background) put("background", true)
        }
        val part = File(dir, "${file(project).name}.part")
        part.writeText(json.toString())
        check(part.renameTo(file(project))) { "cannot keep the sync account" }
    }

    fun remove(project: String) {
        file(project).delete()
        members(project).delete()
        team(project).delete()
    }

    /**
     * This phone lets go of the project's team but may come back to it: the
     * account goes aside, where [left] finds it and nothing syncs with it.
     */
    fun leave(project: String, dissolved: Boolean) {
        val was = of(project) ?: return
        // Under the account's own shape, with whether the team was dissolved from here. Written before the other goes: cut off
        // in between, the project still has its team, and no token is lost.
        put(LEFT + project, was.copy(background = dissolved))
        remove(project)
    }

    /** The team let go of from here, which this phone is still a member of as far as it knows, and whether it was dissolved. */
    fun left(project: String): Pair<SyncAccount, Boolean>? = of(LEFT + project)?.let { it.copy(background = false) to it.background }

    fun forgetLeft(project: String) {
        file(LEFT + project).delete()
    }

    /** The workspace as the last sync found it: its [Team]; null before one did. */
    fun teamOf(project: String): Team? {
        val file = team(project)
        if (!file.isFile) return null
        val o = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return null
        fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        val leader = text("leader") ?: return null
        fun levels(set: JsonObject?) = set.orEmpty().entries.mapNotNull { (k, v) -> runCatching { Level.of(v) }.getOrNull()?.let { k to it } }.toMap()
        val access = (o["access"] as? JsonObject)?.let { a ->
            MyAccess(
                (a["version"] as? JsonPrimitive)?.longOrNull ?: 0,
                (a["leader"] as? JsonPrimitive)?.booleanOrNull == true,
                levels(a["permissions"] as? JsonObject),
                (a["layers"] as? JsonObject).orEmpty().entries.associate { (id, set) -> id to levels(set as? JsonObject) },
            )
        }
        return Team(leader, text("archived") == "true", (o["keep_lease_days"] as? JsonPrimitive)?.intOrNull ?: 3, text("type"), access, text("server_version"))
    }

    fun putTeam(project: String, team: Team) {
        dir.mkdirs()
        val part = File(dir, "${team(project).name}.part")
        part.writeText(
            buildJsonObject {
                put("leader", team.leader)
                put("archived", team.archived)
                put("keep_lease_days", team.keepLeaseDays)
                team.type?.let { put("type", it) }
                team.serverVersion?.let { put("server_version", it) }
                team.access?.let { a ->
                    put(
                        "access",
                        buildJsonObject {
                            put("version", a.version)
                            put("leader", a.leader)
                            put("permissions", buildJsonObject { a.permissions.forEach { (p, l) -> put(p, l.wire) } })
                            put("layers", buildJsonObject { a.layers.forEach { (id, set) -> put(id, buildJsonObject { set.forEach { (p, l) -> put(p, l.wire) } }) } })
                        },
                    )
                }
            }.toString(),
        )
        check(part.renameTo(team(project))) { "cannot keep the team" }
    }

    /**
     * The nicknames of the workspace's members by id, as the last sync listed
     * them: for conflict records, which name members by id. Kept here with the
     * account, not in the project people copy and share.
     */
    fun nicknames(project: String): Map<String, String> {
        val file = members(project)
        if (!file.isFile) return emptyMap()
        val o = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return emptyMap()
        return o.entries.mapNotNull { (id, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { id to it } }.toMap()
    }

    fun putNicknames(project: String, nicknames: Map<String, String>) {
        dir.mkdirs()
        val part = File(dir, "${members(project).name}.part")
        part.writeText(buildJsonObject { nicknames.forEach { (id, name) -> put(id, name) } }.toString())
        check(part.renameTo(members(project))) { "cannot keep the members" }
    }

    /**
     * Every account on [server] that pinned [old] pins [new] now (ADR 0014):
     * the key the leader confirmed, for each of this phone's projects with
     * that server. How many changed.
     */
    fun repin(server: String, old: String, new: String): Int {
        var n = 0
        for ((project, account) in all()) {
            if (account.server == server && account.pin == old) {
                put(project, account.copy(pin = new))
                n++
            }
        }
        return n
    }

    /** Every account on this phone, by project id. */
    fun all(): Map<String, SyncAccount> =
        // An account's own file: the project's safe name and .json, no other dot (members, team and chat files have two).
        dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".json") && it.name.count { c -> c == '.' } == 1 }
            .map { it.name.removeSuffix(".json") }.filterNot { it.startsWith(LEFT) }.sorted().mapNotNull { id -> of(id)?.let { id to it } }.toMap()

    private fun file(project: String) = File(dir, safe(project) + ".json")

    private fun members(project: String) = File(dir, safe(project) + ".members.json")

    private fun team(project: String) = File(dir, safe(project) + ".team.json")

    private fun safe(project: String) = project.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private companion object {
        /** Before the project's id in the name of an account put aside; an id is a UUID. */
        const val LEFT = "left-"
    }
}

/**
 * A workspace as the last sync found it: its leader (a member id), whether it
 * is archived (the team dissolved), its keep lease (protocol v1 4.9), its type
 * ([org.geocrew.core.sync.WorkspaceTypes], [CUSTOM] for none of them, null
 * when not known yet) and this member's own [access] (5.8).
 */
internal data class Team(
    val leader: String,
    val archived: Boolean,
    val keepLeaseDays: Int = 3,
    val type: String? = null,
    val access: MyAccess? = null,
    /** The server's version as it said at the last sync (protocol v1 3.3), for telling a team to update together. */
    val serverVersion: String? = null,
) {
    /**
     * Whether [member]'s phone keeps the team's project in the app's own
     * files, sealed when closed (ADR 0018): someone besides the leader, who
     * may keep some shared layer less than all of it (keep_rows none, own or
     * team; protocol v1 4.9).
     */
    fun online(member: String): Boolean = member != leader && access?.let { !it.leader && it.leastKept < Level.ALL } == true

    companion object {
        /** A base role that matches no workspace type. */
        const val CUSTOM = "custom"
    }
}
