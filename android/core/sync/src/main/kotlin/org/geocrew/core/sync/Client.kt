package org.geocrew.core.sync

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** How the client reaches a server: one request, its answer (an HTTP connection, or a fake in tests). */
fun interface Transport {
    /** Sends [body] (JSON, or null) to [path] with [method], signed in with [token] when there is one. */
    fun send(method: String, path: String, token: String?, body: String?): Reply

    /** Sends [body] as raw bytes (a chunk of a file) to [path] with [method]; the answer is JSON as with [send]. */
    fun sendBytes(method: String, path: String, token: String?, body: ByteArray): Reply =
        throw UnsupportedOperationException("this transport sends no files")

    /**
     * GETs [path] as raw bytes from byte [from] on (a file, or the rest of
     * one): they go to the stream [open] gives, told whether they are the whole
     * file (the server took no range). The answer's status, and an error's body.
     */
    fun fetch(path: String, token: String?, from: Long, open: (whole: Boolean) -> OutputStream): Reply =
        throw UnsupportedOperationException("this transport fetches no files")
}

/** A server's answer: HTTP [status], the [body] as text, and GeoCrew's own [headers] (`x-geocrew-*`, names in lower case). */
data class Reply(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

/**
 * A refusal (protocol v1 3.2): HTTP [status], the machine [code] to act on,
 * the [body] with any keys the code brings (a stale layer, the missing
 * permission); its message is for people.
 */
class ServerError(val status: Int, val code: String, message: String, val body: JsonObject?) : Exception(message) {
    /**
     * Whether the team's server itself said so. Without its JSON it may be a
     * Wi-Fi's sign-in page, a router out of credit, or a proxy in between, and
     * just as well a server from before the call: nothing to give up over.
     */
    val own: Boolean get() = body?.get("error") != null
}

/**
 * A workspace (protocol v1 5.1): its name, its leader's member id, whether it
 * is archived, the invite code for those who may invite, the days phones wait
 * without the server before putting team-kept layers away (4.9), and the
 * caller's own access version (10.2).
 */
data class WorkspaceInfo(
    val name: String,
    val leader: String,
    val archived: Boolean,
    val inviteCode: String?,
    val keepLeaseDays: Int = 3,
    val accessVersion: Long = 0,
    val memberDms: Boolean = true,
)

/** What an invite code is for, looked at before joining (protocol v1 5.1): the workspace's name and what its base role may see, keep and export. */
data class InvitePreview(val name: String, val viewRows: Level, val keepRows: Level, val exportData: Boolean)

/** The base role's permissions (protocol v1 5.4), at [version], for changing them with it. */
data class BaseRole(val version: Long, val permissions: Map<String, Level>)

/** A one-time transfer code (protocol v1 5.3), good until [expiresAt]. */
data class TransferCode(val code: String, val expiresAt: Instant?)

/** What a server says of itself (protocol v1 3.3). */
data class ServerInfo(
    val protocol: Int,
    val version: String,
    val capabilities: Set<String>,
    val maxPushBatch: Int,
    val maxPullBatch: Int,
    val maxFileSize: Long,
)

/** Signed in to a workspace (protocol v1 3.4): who the member is, and the device's token, given only once. */
data class Joined(
    val workspace: String,
    val workspaceName: String,
    val member: String,
    val leader: String,
    val inviteCode: String?,
    val token: String,
)

/**
 * Where the upload of a file stands (protocol v1 9.2): the workspace has the
 * file already ([exists]), or [upload] goes on from [offset], in chunks of at
 * most [chunkSize] bytes.
 */
data class UploadStart(val exists: Boolean, val upload: String, val offset: Long, val chunkSize: Long)

/** A member as the workspace lists them (protocol v1 5.2): the id conflict records and fields name, and their nickname. */
data class Member(val id: String, val nickname: String, val roles: List<String> = emptyList())

/**
 * A role of the workspace as the server lists it (protocol v1 5.4): its
 * [permissions] and [layerDefaults] (4.4). [readOnly] tells the read-only
 * preset (ADR 0009) by what it is, whatever it is called.
 */
data class RoleInfo(val id: String, val name: String, val permissions: Map<String, Level>, val layerDefaults: Map<String, Level>, val version: Long) {
    val readOnly: Boolean get() = id != Workspace.BASE && permissions.values.none { it != Level.NONE } && layerDefaults == Workspace.READ_ONLY
}

/** A field of a shared layer (protocol v1 7.2), by the stable id rows use. */
data class FieldDef(val id: String, val name: String, val type: String, val options: JsonArray? = null)

/**
 * A shared layer to create (protocol v1 5.6): its id is the client's, kept
 * from the local project; with its [style] (ADR 0006) and [order] (its place,
 * 0 drawn on top) when it has them (7.1).
 */
data class LayerSpec(
    val id: String,
    val name: String,
    val geometryType: String,
    val crs: String,
    val fields: List<FieldDef>,
    val style: JsonObject? = null,
    val order: Double? = null,
)

/** One row's edits to push (protocol v1 6.2, 8.1); [id] is the change's, the same again when it is retried. */
data class PushChange(val id: String, val layer: String, val row: String, val baseSeq: Long, val set: Map<String, FieldEdit>, val delete: FieldEdit? = null)

/** What became of one pushed change (protocol v1 8.1). */
data class PushResult(val id: String, val status: String, val seq: Long?, val conflicts: List<Conflict>, val error: String?, val message: String?) {
    companion object {
        const val APPLIED = "applied"
        const val DUPLICATE = "duplicate"
        const val REJECTED = "rejected"
    }
}

/**
 * A shared layer as a pull gives it (protocol v1 7.1, 8.2). Its merged
 * [style] is null when nobody set one, JsonNull when it was cleared; [order]
 * null when nobody set one.
 */
data class PulledLayer(
    val id: String,
    val geometryType: String,
    val crs: String,
    val fields: List<FieldDef>,
    val schemaVersion: Long,
    val name: String?,
    val deleted: Boolean,
    val seq: Long,
    val style: JsonElement? = null,
    val order: Double? = null,
)

/** A row as a pull gives it: every field with who set it, when and at which seq. */
data class PulledRow(val layer: String, val id: String, val fields: Map<String, FieldValue>, val deleted: Boolean, val conflicted: Boolean, val owner: String = "")

/** A conflict record (protocol v1 6.5) and where it is. */
data class PulledConflict(val id: String, val layer: String, val row: String, val seq: Long, val resolved: Boolean, val conflict: Conflict)

/** One page of changes (protocol v1 8.2): [seq] is the next since; [more] means pull again at once. */
data class Pulled(val layers: List<PulledLayer>, val rows: List<PulledRow>, val conflicts: List<PulledConflict>, val seq: Long, val more: Boolean)

/**
 * A team's server, protocol v1 (protocol-v1.md): the calls a phone makes to
 * join a workspace and keep a project in sync with it. Each call blocks;
 * a refusal is a [ServerError], a network failure an [IOException].
 */
class SyncClient(private val transport: Transport) {
    private val json = Json { ignoreUnknownKeys = true }

    fun info(): ServerInfo {
        val o = call("GET", "/api/v1/info", null, null)
        val limits = o.obj("limits")
        return ServerInfo(
            protocol = o.int("protocol"),
            version = o.text("version").orEmpty(),
            capabilities = o.array("capabilities").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet(),
            maxPushBatch = limits.int("max_push_batch"),
            maxPullBatch = limits.int("max_pull_batch"),
            maxFileSize = limits.long("max_file_size"),
        )
    }

    /** A new workspace of [type] ([WorkspaceTypes]; the server's default, shared, when null) with the caller as its leader. */
    fun create(name: String, nickname: String, device: String, type: String? = null): Joined =
        joined(
            call(
                "POST", "/api/v1/workspaces", null,
                buildJsonObject {
                    put("name", name)
                    put("nickname", nickname)
                    put("device", device)
                    type?.let { put("type", it) }
                },
            ),
        )

    /** Joins with an invite code as a new member. */
    fun join(inviteCode: String, nickname: String, device: String): Joined =
        joined(call("POST", "/api/v1/join", null, buildJsonObject { put("invite_code", inviteCode); put("nickname", nickname); put("device", device) }))

    /** Signs this device in as the member a transfer code was issued for. */
    fun joinWithTransferCode(code: String, device: String): Joined =
        joined(call("POST", "/api/v1/join", null, buildJsonObject { put("transfer_code", code); put("device", device) }))

    /**
     * A one-time code for member [member] to sign in on another phone
     * (protocol v1 5.3): the member's own, or the leader's for one who lost
     * theirs. It lasts ten minutes and serves once; a new one ends the last.
     */
    fun transferCode(workspace: String, token: String, member: String): TransferCode {
        val o = call("POST", "/api/v1/workspaces/${segment(workspace)}/members/${segment(member)}/transfer-code", token, null)
        return TransferCode(o.text("code").orEmpty(), o.text("expires_at")?.let { runCatching { Instant.parse(it) }.getOrNull() })
    }

    /** The workspace as its members see it (protocol v1 5.1). */
    fun workspace(workspace: String, token: String): WorkspaceInfo =
        workspaceInfo(call("GET", "/api/v1/workspaces/${segment(workspace)}", token, null))

    /**
     * The leader hands the lead to member [member] (protocol v1 5.2), staying
     * on as a member with their other roles; the workspace as it is then.
     * Only the leader may: a [ServerError] forbidden for the others.
     */
    fun handOver(workspace: String, token: String, member: String): WorkspaceInfo =
        workspaceInfo(call("POST", "/api/v1/workspaces/${segment(workspace)}/leader", token, buildJsonObject { put("member", member) }))

    private fun workspaceInfo(o: JsonObject) = WorkspaceInfo(
        o.text("name").orEmpty(), o.text("leader").orEmpty(), o.text("archived_at") != null, o.text("invite_code"),
        (o["keep_lease_days"] as? JsonPrimitive)?.intOrNull ?: 3, o.long("access_version"),
        (o["member_dms"] as? JsonPrimitive)?.booleanOrNull ?: true,
    )

    /** The days phones wait without the server before putting team-kept layers away, 0 for never (protocol v1 4.9, 5.1; manage_workspace); the workspace then. */
    fun setKeepLease(workspace: String, token: String, days: Int): WorkspaceInfo =
        workspaceInfo(call("PATCH", "/api/v1/workspaces/${segment(workspace)}", token, buildJsonObject { put("keep_lease_days", days) }))

    /** What invite code [code] is for, before joining (protocol v1 5.1): a [ServerError] bad_invite or archived otherwise. */
    fun invite(code: String): InvitePreview {
        val o = call("GET", "/api/v1/invites/${segment(code.trim())}", null, null)
        fun level(key: String, absent: Level) = o[key]?.let { runCatching { Level.of(it) }.getOrNull() } ?: absent
        return InvitePreview(o.text("name").orEmpty(), level("view_rows", Level.ALL), level("keep_rows", Level.ALL), level("export_data", Level.NONE) == Level.ALL)
    }

    /** What the caller may do, worked out by the server (protocol v1 5.8). */
    fun access(workspace: String, token: String): MyAccess {
        val o = call("GET", "/api/v1/workspaces/${segment(workspace)}/access", token, null)
        fun levels(set: JsonObject) = set.entries.mapNotNull { (k, v) -> runCatching { Level.of(v) }.getOrNull()?.let { k to it } }.toMap()
        return MyAccess(
            o.long("access_version"),
            (o["leader"] as? JsonPrimitive)?.booleanOrNull == true,
            levels(o.obj("permissions")),
            o.obj("layers").entries.mapNotNull { (id, set) -> (set as? JsonObject)?.let { id to levels(it) } }.toMap(),
        )
    }

    /** The base role (protocol v1 5.4), which every member may read: what a workspace type sets (4.8). */
    fun baseRole(workspace: String, token: String): BaseRole {
        val roles = request("GET", "/api/v1/workspaces/${segment(workspace)}/roles", token, null) as? JsonArray
            ?: throw IOException("the server's role list is not a JSON array")
        val base = roles.mapNotNull { it as? JsonObject }.firstOrNull { it.text("id") == Workspace.BASE }
            ?: throw IOException("the server lists no base role")
        return baseRoleOf(base)
    }

    /**
     * The base role's permissions set to [permissions], the whole set, changed
     * from [version] (protocol v1 5.4; only the leader may): a [ServerError]
     * stale when someone changed it since.
     */
    fun setBaseRole(workspace: String, token: String, permissions: Map<String, Level>, version: Long): BaseRole =
        baseRoleOf(
            call(
                "PATCH", "/api/v1/workspaces/${segment(workspace)}/roles/${Workspace.BASE}", token,
                buildJsonObject {
                    put("permissions", buildJsonObject { permissions.forEach { (p, l) -> put(p, Level.json(p, l)) } })
                    put("base_version", version)
                },
            ),
        )

    private fun baseRoleOf(o: JsonObject) = BaseRole(
        o.long("version"),
        o.obj("permissions").entries.mapNotNull { (k, v) -> runCatching { Level.of(v) }.getOrNull()?.let { k to it } }.toMap(),
    )

    /**
     * Archives workspace [workspace], or with [archived] false reopens it
     * (protocol v1 5.1; manage_workspace): while archived nothing is sent to
     * it, and it is still read and pulled, and members still leave.
     */
    fun archive(workspace: String, token: String, archived: Boolean) {
        call("PATCH", "/api/v1/workspaces/${segment(workspace)}", token, buildJsonObject { put("archived", archived) })
    }

    /** The team's AI model service as this member may know it, and their use this month (protocol v1 13.1). */
    fun teamAI(workspace: String, token: String): JsonObject = call("GET", "/api/v1/workspaces/${segment(workspace)}/ai", token, null)

    /** Turns the leader's record of what members ask the team's model on or off, and its days (protocol v1 13.3). */
    fun setTeamAILogging(workspace: String, token: String, logging: JsonObject): JsonObject =
        call("PUT", "/api/v1/workspaces/${segment(workspace)}/ai/logging", token, logging)

    /** The leader's record, newest first, after the entry [before] when there is one (protocol v1 13.3). */
    fun teamAILogs(workspace: String, token: String, before: String?, limit: Int = 50): JsonArray =
        request("GET", "/api/v1/workspaces/${segment(workspace)}/ai/logs?limit=$limit" + (before?.let { "&before=" + segment(it) } ?: ""), token, null)
            as? JsonArray ?: throw IOException("the server's record is not a list")

    /** Sets the team's AI model service; the leader only (protocol v1 13.1). */
    fun setTeamAI(workspace: String, token: String, settings: JsonObject): JsonObject =
        call("PUT", "/api/v1/workspaces/${segment(workspace)}/ai", token, settings)

    /** The workspace's invite code, for those who may invite (manage_members); null for the others (protocol v1 5.1). */
    fun inviteCode(workspace: String, token: String): String? =
        call("GET", "/api/v1/workspaces/${segment(workspace)}", token, null).text("invite_code")

    /** The browser a web login code is for (protocol v1 12.1): its device name, shown before approving; 404 bad_code when none. */
    fun webLoginDevice(workspace: String, token: String, code: String): String =
        call("GET", "/api/v1/workspaces/${segment(workspace)}/web-logins/${segment(code.trim())}", token, null).text("device").orEmpty()

    /** Lets the browser with login [code] in as this phone's member, as a new device (protocol v1 12.1): that device. */
    fun approveWebLogin(workspace: String, token: String, code: String): NewDevice {
        val d = call("POST", "/api/v1/workspaces/${segment(workspace)}/web-logins", token, buildJsonObject { put("code", code.trim()) }).obj("device")
        return NewDevice(d.text("id").orEmpty(), d.text("device").orEmpty(), d.text("created_at")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.now(), NewDevice.WEB_LOGIN)
    }

    /** Signs device [device] out (protocol v1 5.3): one of the member's own, or of someone they can manage. */
    fun signOut(workspace: String, token: String, device: String) {
        request("DELETE", "/api/v1/workspaces/${segment(workspace)}/devices/${segment(device)}", token, null)
    }

    /** The workspace's members, which every member may read (protocol v1 5.2). */
    fun members(workspace: String, token: String): List<Member> {
        val listed = request("GET", "/api/v1/workspaces/${segment(workspace)}/members", token, null) as? JsonArray
            ?: throw IOException("the server's member list is not a JSON array")
        return listed.mapNotNull { it as? JsonObject }.map { o ->
            Member(o.text("id").orEmpty(), o.text("nickname").orEmpty(), (o["roles"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
        }
    }

    /** The workspace's roles, which every member may read (protocol v1 5.4). */
    fun roles(workspace: String, token: String): List<RoleInfo> {
        val listed = request("GET", "/api/v1/workspaces/${segment(workspace)}/roles", token, null) as? JsonArray
            ?: throw IOException("the server's role list is not a JSON array")
        return listed.mapNotNull { it as? JsonObject }.map(::roleOf)
    }

    /** A new role named [name] at [position], with [permissions] and [layerDefaults] (protocol v1 5.4; manage_roles). */
    fun createRole(workspace: String, token: String, name: String, position: Int, permissions: Map<String, Level>, layerDefaults: Map<String, Level>): RoleInfo =
        roleOf(
            call("POST", "/api/v1/workspaces/${segment(workspace)}/roles", token, buildJsonObject {
                put("name", name)
                put("position", position)
                put("permissions", levelsJson(permissions))
                put("layer_defaults", levelsJson(layerDefaults))
            }),
        )

    /** Role [role] deleted, taken from every member and override (protocol v1 5.4; manage_roles). */
    fun deleteRole(workspace: String, token: String, role: String) {
        request("DELETE", "/api/v1/workspaces/${segment(workspace)}/roles/${segment(role)}", token, null)
    }

    /** Member [member]'s roles besides the base role set to [roles] (protocol v1 5.2; manage_members). */
    fun setMemberRoles(workspace: String, token: String, member: String, roles: List<String>) {
        call("PATCH", "/api/v1/workspaces/${segment(workspace)}/members/${segment(member)}", token, buildJsonObject {
            putJsonArray("roles") { roles.forEach { add(JsonPrimitive(it)) } }
        })
    }

    /** Layer [layer]'s overrides, by role and permission (protocol v1 5.5). */
    fun layerOverrides(workspace: String, token: String, layer: String): Map<String, Map<String, Level>> =
        call("GET", "/api/v1/workspaces/${segment(workspace)}/layers/${segment(layer)}/overrides", token, null).entries
            .mapNotNull { (role, set) -> (set as? JsonObject)?.let { role to levelsOf(it) } }.toMap()

    /** Role [role]'s overrides on layer [layer] replaced by [set]; empty takes them away (protocol v1 5.5). */
    fun setLayerOverride(workspace: String, token: String, layer: String, role: String, set: Map<String, Level>) {
        request("PUT", "/api/v1/workspaces/${segment(workspace)}/layers/${segment(layer)}/overrides/${segment(role)}", token, levelsJson(set))
    }

    private fun roleOf(o: JsonObject) = RoleInfo(
        o.text("id").orEmpty(), o.text("name").orEmpty(), levelsOf(o["permissions"] as? JsonObject), levelsOf(o["layer_defaults"] as? JsonObject), o.long("version"),
    )

    private fun levelsOf(o: JsonObject?) = o.orEmpty().entries.mapNotNull { (k, v) -> runCatching { Level.of(v) }.getOrNull()?.let { k to it } }.toMap()

    private fun levelsJson(levels: Map<String, Level>) = buildJsonObject { levels.forEach { (p, l) -> put(p, Level.json(p, l)) } }

    /** Begins the upload of the file [sha256], or picks up this member's unfinished one of it (protocol v1 9.2). */
    fun startUpload(workspace: String, token: String, sha256: String, size: Long, type: String): UploadStart {
        val o = call("POST", "/api/v1/workspaces/${segment(workspace)}/uploads", token, buildJsonObject {
            put("sha256", sha256)
            put("size", size)
            put("type", type)
        })
        if ((o["exists"] as? JsonPrimitive)?.booleanOrNull == true) return UploadStart(true, "", 0, 0)
        return UploadStart(false, o.text("upload").orEmpty(), o.long("offset"), o.long("chunk_size"))
    }

    /**
     * Sends [bytes] at [offset] of [upload]: the bytes the server has after
     * them, or null once the file is whole and stored. A chunk that does not
     * start where the upload stands is a [ServerError] offset_mismatch whose
     * body has the right offset; bytes that are not the file named, hash_mismatch.
     */
    fun putChunk(workspace: String, token: String, upload: String, offset: Long, bytes: ByteArray): Long? {
        val path = "/api/v1/workspaces/${segment(workspace)}/uploads/${segment(upload)}?offset=$offset"
        val reply = transport.sendBytes("PUT", path, token, bytes)
        val o = answer("PUT", path, reply) as? JsonObject ?: throw IOException("the server's answer to PUT $path is not a JSON object")
        return if (reply.status == 201) null else o.long("offset")
    }

    /**
     * Fetches file [sha256] from byte [from] on into the stream [open] gives
     * (protocol v1 9.2): the status, 200 for the whole file, 206 for the rest,
     * 416 when there is nothing past [from]. A file nobody it can see refers
     * to is a [ServerError] not_found; one not uploaded yet, not_uploaded.
     */
    fun fetchFile(workspace: String, token: String, sha256: String, from: Long, open: (whole: Boolean) -> OutputStream): Int {
        val path = "/api/v1/workspaces/${segment(workspace)}/files/${segment(sha256)}"
        val reply = transport.fetch(path, token, from, open)
        if (reply.status != 416) answer("GET", path, Reply(reply.status, reply.body.ifEmpty { "{}" }))
        return reply.status
    }

    /** Creates a shared layer; the same id again with the same schema gives the layer as it is (a retry). */
    fun createLayer(workspace: String, token: String, layer: LayerSpec): PulledLayer {
        val body = buildJsonObject {
            put("id", layer.id)
            put("name", layer.name)
            put("geometry_type", layer.geometryType)
            put("crs", layer.crs)
            putJsonArray("fields") { for (f in layer.fields) add(fieldJson(f)) }
            layer.style?.let { put("style", it) }
            layer.order?.let { put("order", it) }
        }
        return layerOf(call("POST", "/api/v1/workspaces/${segment(workspace)}/layers", token, body))
    }

    /**
     * Adds [fields] to shared layer [layer] (protocol v1 7.3): a request of
     * adds only, so not checked against [baseVersion]; the same field sent
     * again changes nothing. The layer as it is after. A name another field
     * has is a [ServerError] name_taken whose body's field is that one; an id
     * the layer has or had for another field, id_taken.
     */
    fun addFields(workspace: String, token: String, layer: String, baseVersion: Long, fields: List<FieldDef>): PulledLayer =
        changeSchema(workspace, token, layer, baseVersion, fields.map { f -> buildJsonObject { put("op", "add_field"); put("field", fieldJson(f)) } })

    /**
     * Renames field [field] of shared layer [layer] to [name] (protocol v1
     * 7.3): online only, from [baseVersion], the version the phone has. One
     * the layer is past is a [ServerError] stale whose body's layer is it as it
     * is now; a name another field has, name_taken. The layer as it is after.
     */
    fun renameField(workspace: String, token: String, layer: String, baseVersion: Long, field: String, name: String): PulledLayer =
        changeSchema(workspace, token, layer, baseVersion, listOf(buildJsonObject { put("op", "rename_field"); put("id", field); put("name", name) }))

    /** Gives field [field] of shared layer [layer] [options], or with null none (protocol v1 7.3), as [renameField] renames one. */
    fun setOptions(workspace: String, token: String, layer: String, baseVersion: Long, field: String, options: List<String>?): PulledLayer =
        changeSchema(
            workspace, token, layer, baseVersion,
            listOf(
                buildJsonObject {
                    put("op", "set_options")
                    put("id", field)
                    options?.let { put("options", JsonArray(it.map(::JsonPrimitive))) }
                },
            ),
        )

    /** Deletes field [field] of shared layer [layer] (protocol v1 7.3), as [renameField] renames one; its values stay in the server's history. */
    fun deleteField(workspace: String, token: String, layer: String, baseVersion: Long, field: String): PulledLayer =
        changeSchema(workspace, token, layer, baseVersion, listOf(buildJsonObject { put("op", "delete_field"); put("id", field) }))

    /** Brings back shared layer [layer] the team deleted (protocol v1 5.6; manage_layers). The layer as it is after. */
    fun restoreLayer(workspace: String, token: String, layer: String): PulledLayer =
        layerOf(call("POST", "/api/v1/workspaces/${segment(workspace)}/layers/${segment(layer)}/restore", token, null))

    /** Deletes shared layer [layer] (protocol v1 5.6): a tombstone there, which can be restored. The layer as it is after. */
    fun deleteLayer(workspace: String, token: String, layer: String): PulledLayer =
        layerOf(call("DELETE", "/api/v1/workspaces/${segment(workspace)}/layers/${segment(layer)}", token, null))

    private fun changeSchema(workspace: String, token: String, layer: String, baseVersion: Long, ops: List<JsonObject>): PulledLayer {
        val body = buildJsonObject {
            put("base_version", baseVersion)
            put("ops", JsonArray(ops))
        }
        return layerOf(call("POST", "/api/v1/workspaces/${segment(workspace)}/layers/${segment(layer)}/schema", token, body))
    }

    /**
     * Takes member [member] out of workspace [workspace] (protocol v1 5.2):
     * one's own member, to leave, a right no setting takes away. The leader
     * hands over first: a [ServerError] leader_must_transfer otherwise.
     */
    fun removeMember(workspace: String, token: String, member: String) {
        request("DELETE", "/api/v1/workspaces/${segment(workspace)}/members/${segment(member)}", token, null)
    }

    /** The layer as it is now that a stale refusal brings (protocol v1 5.6, 7.3); null for another refusal. */
    fun layerIn(error: ServerError): PulledLayer? = (error.body?.get("layer") as? JsonObject)?.let(::layerOf)

    /** The field that has the name a name_taken refusal is about (protocol v1 7.3); null for another refusal. */
    fun fieldIn(error: ServerError): FieldDef? = (error.body?.get("field") as? JsonObject)?.let { x ->
        FieldDef(x.text("id").orEmpty(), x.text("name").orEmpty(), x.text("type").orEmpty(), x["options"] as? JsonArray)
    }

    /** Pushes [changes] (at most max_push_batch, one a row), the results in their order, and the workspace's latest seq. */
    fun push(workspace: String, token: String, clientNow: Instant, changes: List<PushChange>): Pair<List<PushResult>, Long> {
        val body = buildJsonObject {
            put("client_now", clientNow.toString())
            putJsonArray("changes") {
                for (c in changes) add(
                    buildJsonObject {
                        put("id", c.id)
                        put("layer", c.layer)
                        put("row", c.row)
                        put("base_seq", c.baseSeq)
                        if (c.set.isNotEmpty()) put("set", JsonObject(c.set.mapValues { (_, e) -> editJson(e) }))
                        c.delete?.let { put("delete", editJson(it)) }
                    },
                )
            }
        }
        val o = call("POST", "/api/v1/workspaces/${segment(workspace)}/rows", token, body)
        val results = o.array("results").map { r ->
            val x = r.jsonObject
            PushResult(
                id = x.text("id").orEmpty(),
                status = x.text("status").orEmpty(),
                seq = (x["seq"] as? JsonPrimitive)?.longOrNull,
                conflicts = (x["conflicts"] as? JsonArray).orEmpty().map { conflictOf(it.jsonObject) },
                error = x.text("error"),
                message = x.text("message"),
            )
        }
        return results to o.long("seq")
    }

    /** What changed after [since], oldest first; [limit] at most max_pull_batch. */
    fun pull(workspace: String, token: String, since: Long, limit: Int? = null, layers: Collection<String> = emptyList()): Pulled {
        // Only [layers] when given: a pull again from the start of the ones newly seen (protocol v1 8.2, 10.4).
        val query = "since=$since" + (limit?.let { "&limit=$it" } ?: "") +
            (if (layers.isEmpty()) "" else "&layers=" + layers.sorted().joinToString(",") { URLEncoder.encode(it, "UTF-8") })
        val o = call("GET", "/api/v1/workspaces/${segment(workspace)}/changes?$query", token, null)
        return Pulled(
            layers = o.array("layers").map { layerOf(it.jsonObject) },
            rows = o.array("rows").map { r ->
                val x = r.jsonObject
                PulledRow(
                    layer = x.text("layer").orEmpty(),
                    id = x.text("id").orEmpty(),
                    fields = (x["fields"] as? JsonObject).orEmpty().mapValues { (_, f) -> fieldValueOf(f.jsonObject) },
                    deleted = (x["deleted"] as? JsonObject)?.let { fieldValueOf(it).value == JsonPrimitive(true) } == true,
                    conflicted = (x["conflicted"] as? JsonPrimitive)?.booleanOrNull == true,
                    owner = x.text("owner").orEmpty(),
                )
            },
            conflicts = o.array("conflicts").map { pulledConflictOf(it.jsonObject) },
            seq = o.long("seq"),
            more = (o["more"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

    /** Resolves conflict [conflict] by keeping the current value ([KEPT]) or putting the losing one back ([LOST]). */
    fun resolve(workspace: String, token: String, conflict: String, choose: String): PulledConflict {
        val o = call("POST", "/api/v1/workspaces/${segment(workspace)}/conflicts/${segment(conflict)}/resolve", token, buildJsonObject { put("choose", choose) })
        return pulledConflictOf(o.obj("conflict"))
    }

    companion object {
        /** Resolving a conflict: keep the current value, only marking the conflict resolved. */
        const val KEPT = "kept"

        /** Resolving a conflict: put the losing value back, as a change by the one resolving it. */
        const val LOST = "lost"
    }

    private fun call(method: String, path: String, token: String?, body: JsonObject?): JsonObject =
        request(method, path, token, body) as? JsonObject ?: throw IOException("the server's answer to $method $path is not a JSON object")

    // The server's answer as JSON, an object or an array; a refusal as a ServerError.
    private fun request(method: String, path: String, token: String?, body: JsonObject?): JsonElement? =
        answer(method, path, transport.send(method, path, token, body?.toString()))

    private fun answer(method: String, path: String, reply: Reply): JsonElement? {
        val parsed = runCatching { json.parseToJsonElement(reply.body) }.getOrNull()
        if (reply.status !in 200..299) {
            val o = parsed as? JsonObject
            throw ServerError(reply.status, o?.text("error") ?: "http_${reply.status}", o?.text("message") ?: reply.body.take(200), o)
        }
        return parsed
    }

    private fun joined(o: JsonObject): Joined {
        val ws = o.obj("workspace")
        return Joined(
            ws.text("id").orEmpty(), ws.text("name").orEmpty(), o.obj("member").text("id").orEmpty(), ws.text("leader").orEmpty(),
            ws.text("invite_code"), o.text("token").orEmpty(),
        )
    }

    private fun layerOf(o: JsonObject) = PulledLayer(
        id = o.text("id").orEmpty(),
        geometryType = o.text("geometry_type").orEmpty(),
        crs = o.text("crs").orEmpty(),
        fields = o.array("fields").map { f ->
            val x = f.jsonObject
            FieldDef(x.text("id").orEmpty(), x.text("name").orEmpty(), x.text("type").orEmpty(), x["options"] as? JsonArray)
        },
        schemaVersion = o.long("schema_version"),
        name = (o["name"] as? JsonObject)?.let { (it["value"] as? JsonPrimitive)?.contentOrNull },
        deleted = (o["deleted"] as? JsonObject)?.let { it["value"] == JsonPrimitive(true) } == true,
        seq = o.long("seq"),
        style = (o["style"] as? JsonObject)?.let { it["value"] ?: JsonNull },
        order = ((o["order"] as? JsonObject)?.get("value") as? JsonPrimitive)?.doubleOrNull,
    )

    private fun pulledConflictOf(o: JsonObject) =
        PulledConflict(o.text("id").orEmpty(), o.text("layer").orEmpty(), o.text("row").orEmpty(), o.long("seq"), (o["resolved"] as? JsonPrimitive)?.booleanOrNull == true, conflictOf(o))

    private fun conflictOf(o: JsonObject) = Conflict(
        kind = o.text("kind").orEmpty(),
        field = o.text("field"),
        kept = (o["kept"] as? JsonObject)?.let(::fieldValueOf),
        lost = (o["lost"] as? JsonObject)?.let(::fieldValueOf),
    )

    // RFC 3339 allows an offset as well as Z (protocol v1 3.1); Instant.parse takes only Z on older java.time.
    private fun fieldValueOf(o: JsonObject) =
        FieldValue(o["value"] ?: JsonNull, o.text("by").orEmpty(), OffsetDateTime.parse(o.text("at") ?: "1970-01-01T00:00:00Z").toInstant(), o.long("seq"))

    private fun fieldJson(f: FieldDef) = buildJsonObject {
        put("id", f.id)
        put("name", f.name)
        put("type", f.type)
        f.options?.let { put("options", it) }
    }

    private fun editJson(e: FieldEdit) = buildJsonObject {
        put("value", e.value)
        put("edited_at", e.editedAt.toString())
    }

    // A path segment; the Charset overload of encode is not on Android before API 33.
    private fun segment(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0
    private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0
    private fun JsonObject.obj(key: String): JsonObject = this[key] as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: buildJsonArray { }
}

/**
 * The transport over HTTP(S) to the server at [base] (its root, as an invite
 * gives it), with [HttpURLConnection]: no library of its own. PATCH is not
 * among the methods it sends; sync does not use it.
 *
 * With a [pin] (ADR 0014, protocol v1 3.4) it takes only a certificate with
 * that key, over https, and not a name or an authority: a different key is
 * [KeyChanged]. Without one the system's certificate authorities decide, and
 * a certificate they do not vouch for is [Untrusted].
 */
class HttpTransport(
    private val base: String,
    private val pin: String? = null,
    private val timeoutMs: Int = 30_000,
    // A server out of reach is said in a few seconds: a sync then gives way rather than keep the phone waiting.
    private val connectTimeoutMs: Int = CONNECT_MS,
) : Transport {
    private val pinned = pin?.let(Pins::pinned)

    override fun send(method: String, path: String, token: String?, body: String?): Reply =
        guarded { exchange(method, path, token, body?.toByteArray(Charsets.UTF_8), "application/json; charset=utf-8") }

    override fun sendBytes(method: String, path: String, token: String?, body: ByteArray): Reply =
        guarded { exchange(method, path, token, body, "application/octet-stream") }

    override fun fetch(path: String, token: String?, from: Long, open: (whole: Boolean) -> OutputStream): Reply = guarded {
        val c = connect(path)
        try {
            c.requestMethod = "GET"
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val status = c.responseCode
            if (status == 200 || status == 206) {
                open(status == 200).use { out -> c.inputStream.use { it.copyTo(out) } }
                Reply(status, "")
            } else {
                Reply(status, c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
            }
        } finally {
            c.disconnect()
        }
    }

    // A failure of the certificate as what it means here: a key changed, or one not to be trusted.
    private inline fun guarded(block: () -> Reply): Reply = try {
        block()
    } catch (e: IOException) {
        val mismatch = Pins.mismatchIn(e)
        throw when {
            mismatch != null -> KeyChanged(mismatch.seen)
            pin == null && Pins.isTrustFailure(e) -> Untrusted(e)
            else -> e
        }
    }

    // A connection to [path], taking only the pinned key when there is one, with this transport's timeouts.
    internal fun connect(path: String): HttpURLConnection {
        val c = URI(base.trimEnd('/') + path).toURL().openConnection() as HttpURLConnection
        if (pinned != null) {
            if (c !is HttpsURLConnection) throw IOException("a pinned key needs an https address")
            c.sslSocketFactory = pinned.socketFactory
            c.setHostnameVerifier { _, _ -> true }
        }
        c.connectTimeout = connectTimeoutMs
        c.readTimeout = timeoutMs
        return c
    }

    companion object {
        /** How long a connection to the server is waited for, in milliseconds; an answer once connected may take longer. */
        const val CONNECT_MS = 10_000
    }

    private fun exchange(method: String, path: String, token: String?, body: ByteArray?, type: String): Reply {
        val c = connect(path)
        try {
            c.requestMethod = method
            c.setRequestProperty("Accept", "application/json")
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val ours = c.headerFields.orEmpty().entries
                .filter { (k, v) -> k != null && k.lowercase().startsWith("x-geocrew-") && v.isNotEmpty() }
                .associate { (k, v) -> k.lowercase() to v.first() }
            return Reply(status, stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty(), ours)
        } finally {
            c.disconnect()
        }
    }
}

