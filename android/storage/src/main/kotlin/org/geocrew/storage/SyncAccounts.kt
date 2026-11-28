package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.sync.MemberStorage

/**
 * The workspace a project syncs with, on server [server], and how this phone
 * signs in to it: as [member], with the device's [token] (protocol v1 3.4).
 * [pin] is the server's key the phone takes, when no certificate authority
 * vouches for it (ADR 0014).
 */
data class SyncAccount(val server: String, val workspace: String, val member: String, val token: String, val pin: String? = null)

/**
 * Each project's [SyncAccount], by project id, in [dir]: the app's own
 * storage, left out of backups. The token is a secret (threat model), so it is
 * never written into the project, which people copy and share.
 */
internal class SyncAccounts(private val dir: File) {
    fun of(project: String): SyncAccount? {
        val file = file(project)
        if (!file.isFile) return null
        val o = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return null
        fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        return SyncAccount(text("server") ?: return null, text("workspace") ?: return null, text("member") ?: return null, text("token") ?: return null, text("pin"))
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

    /** The workspace's leader (a member id) and whether it is archived, as the last sync found them; null before one did. */
    fun teamOf(project: String): Team? {
        val file = team(project)
        if (!file.isFile) return null
        val o = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: return null
        val leader = (o["leader"] as? JsonPrimitive)?.contentOrNull ?: return null
        val storage = (o["member_storage"] as? JsonPrimitive)?.contentOrNull ?: MemberStorage.LOCAL
        return Team(leader, (o["archived"] as? JsonPrimitive)?.contentOrNull == "true", storage)
    }

    fun putTeam(project: String, team: Team) {
        dir.mkdirs()
        val part = File(dir, "${team(project).name}.part")
        part.writeText(
            buildJsonObject {
                put("leader", team.leader)
                put("archived", team.archived)
                put("member_storage", team.memberStorage)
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

    private fun file(project: String) = File(dir, safe(project) + ".json")

    private fun members(project: String) = File(dir, safe(project) + ".members.json")

    private fun team(project: String) = File(dir, safe(project) + ".team.json")

    private fun safe(project: String) = project.replace(Regex("[^A-Za-z0-9_-]"), "_")
}

/**
 * A workspace's leader (a member id), whether it is archived (the team
 * dissolved) and where members keep it, [MemberStorage] (protocol v1 5.1).
 */
internal data class Team(val leader: String, val archived: Boolean, val memberStorage: String = MemberStorage.LOCAL)
