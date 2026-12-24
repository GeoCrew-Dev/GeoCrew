package org.geocrew.storage

import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.LiveRefused
import org.geocrew.core.sync.LiveSocket
import org.geocrew.core.sync.WorkspaceInfo
import org.geocrew.core.sync.WorkspaceTypes
import org.geocrew.core.sync.Workspace as Rules
import org.geocrew.core.sync.Pins
import org.geocrew.core.sync.Received
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.ServerInfo
import org.geocrew.core.sync.ServerKey
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted

/**
 * Syncing the open project with a team workspace (protocol v1, ADR 0008):
 * sharing it on a server, sending its saved edits, and how far it is. Each
 * project's account is kept in [accountsDir] on this phone; [transport] reaches a
 * server by its address and the key pinned for it, if any (HTTP, or a fake in
 * tests), and [keyOf] reads a server's key for the user to check.
 */
class SyncActions(
    private val workspace: Workspace,
    private val accountsDir: File,
    private val keyOf: (String) -> ServerKey = { Pins.keyOf(it) },
    // What else the phone keeps of a team, deleted with its sign-in when the phone is no longer in it: its chat (ADR 0022).
    private val forgetTeam: (projectId: String) -> Unit = {},
    // The registry the actions run in: sync.now and sync.file wait on the server with its lock let go (ADR 0010).
    private val lock: Aside = Aside.DIRECT,
    // Whether photos and other files may go to [server] now, not their thumbnails alone: the user may keep them for Wi-Fi.
    private val originals: (server: String) -> Boolean = { true },
    // The network the phone is on, each connection to one by a number of its own; null for none, or not known.
    private val network: StateFlow<Long?> = MutableStateFlow(null),
    // That the phone may have slept, or could not use the network: whether a channel is still there is to be asked, not believed.
    private val wakes: SharedFlow<Unit> = MutableSharedFlow(),
    // The user had a project stay connected in the background, or no longer.
    private val backgroundChanged: (projectId: String, on: Boolean) -> Unit = { _, _ -> },
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)
    private val going = ConcurrentHashMap.newKeySet<String>() // the projects a sync.now of is going

    init {
        // On a shared layer whose rows this member may not edit or delete at all (edit_rows, delete_rows none, protocol
        // v1 4.2) the phone refuses it too, as the last sync found the team; the server still decides.
        workspace.denies = { project, layer, permission ->
            val access = accounts.teamOf(project.id)?.access
            access != null && !access.leader && layer in access.layers && access.level(permission, layer) == Level.NONE
        }
        workspace.mayComeBack = { project -> accounts.left(project.id) != null }
    }

    val actions: List<Action> = listOf(
        SyncAction(
            KEY, "Server key",
            "The key of the server at [server] (an https address): its fingerprint, and whether a certificate authority vouches for " +
                "it. One not vouched for is checked with the leader, then given as the [pin] to share or join",
            Risk.VIEW, KEY_PARAMS, """{"server": "https://192.168.1.20:8080"}""",
        ) { p ->
            remote {
                val key = keyOf(p.text("server")!!.trim())
                ActionResult.Done(
                    buildJsonObject {
                        put("fingerprint", key.fingerprint)
                        put("trusted", key.trusted)
                    },
                )
            }
        },
        SyncAction(
            DELETED_LAYERS, "Layers the team deleted",
            "The open project's shared layers the team deleted, hidden here with their features (protocol v1 5.6): each one's " +
                "id and name, to bring back with sync.layer.restore",
            Risk.VIEW, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val hidden = project.hiddenLayers()
            val named = if (hidden.isEmpty()) emptyList() else project.data { ds -> rows(ds, "SELECT id, table_name FROM ${ProjectFormat.LAYERS_TABLE}") }
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("layers") {
                        for (l in named.filter { it["id"] in hidden }) add(buildJsonObject { put("id", l["id"]); put("name", l["table_name"]) })
                    }
                },
            )
        },
        SyncAction(
            LAYER_RESTORE, "Bring back a deleted layer",
            "Brings back shared layer [id] the team deleted, with its features (protocol v1 5.6); it shows here again after the " +
                "next sync, which this runs. Needs managing layers",
            Risk.EDIT, LAYER_ID_PARAMS, """{"id": "4f0e…"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val id = p.text("id")!!
            if (id !in project.hiddenLayers()) return@SyncAction ActionResult.Failed(BAD_REQUEST, "no such deleted layer")
            remote {
                SyncClient(transport(account.server, account.pin)).restoreLayer(account.workspace, account.token, id)
                ActionResult.Done(buildJsonObject { put("id", id) })
            }
        },
        SyncAction(
            REPIN, "Take the server's new key",
            "The server of the open project's team shows a key other than the one pinned (key_changed): once the user has " +
                "checked the new [fingerprint] with the leader, it is pinned instead, for every project of this phone on that " +
                "server, and only if the server shows that very key now. Only the user does this, on screen (ADR 0014)",
            Risk.SETTINGS, REPIN_PARAMS, """{"fingerprint": "q3V2…"}""", userOnly = true,
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val wanted = p.text("fingerprint")!!.trim()
            val old = account.pin ?: return@SyncAction ActionResult.Failed(BAD_REQUEST, "no key is pinned for this server")
            remote {
                // What the server shows now, read without sending anything: it must be the key the user checked.
                val seen = keyOf(account.server).fingerprint
                if (seen != wanted) return@remote ActionResult.Failed(KEY_CHANGED, "the server shows $seen, not the key checked")
                val changed = accounts.repin(account.server, old, wanted)
                ActionResult.Done(buildJsonObject { put("fingerprint", wanted); put("projects", changed) })
            }
        },
        SyncAction(
            SHARE, "Share project",
            "Creates a team workspace for the open project on the server at [server] (taking only the key [pin] when given), with " +
                "the user as its leader ([nickname], on [device]), sends it the project's layers and features, and syncs the project with it from then on; gives the invite code. " +
                "[type] is the workspace type, which says what members see, keep on their phones and export (protocol v1 4.8, ADR 0019): " +
                "shared (the default), collab, own or secret",
            Risk.SEND, SHARE_PARAMS, """{"server": "https://geo.example.org", "nickname": "张三", "device": "Galaxy S24"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            if (accounts.of(project.id) != null) return@SyncAction ActionResult.Failed(LINKED, "the project already syncs with a workspace")
            // With another team it goes whole: what ties it to the one it let go of is of no use there.
            if (accounts.left(project.id) != null) return@SyncAction ActionResult.Failed(Workspace.LEFT_TEAM, "the project can still come back to its team: do that, or give it up first ($FORGET)")
            val server = p.text("server")!!.trim()
            val pin = p.text("pin")?.takeIf { it.isNotBlank() }
            remote {
                val client = SyncClient(transport(server, pin))
                val info = client.info()
                newerProtocol(info)?.let { return@remote it }
                if (info.protocol != PROTOCOL || "sync" !in info.capabilities) return@remote ActionResult.Failed(UNSUPPORTED, "the server does not speak protocol v1 sync")
                if ("create" !in info.capabilities) return@remote ActionResult.Failed(UNSUPPORTED, "the server takes no new workspaces")
                // Every layer is checked before the workspace is made: none is left behind for a project that cannot go.
                ProjectSync.specs(project)
                val type = p.text("type") ?: WorkspaceTypes.SHARED
                val joined = client.create(p.text("name")?.takeIf { it.isNotBlank() } ?: project.name, p.text("nickname")!!, p.text("device")!!, type)
                val account = SyncAccount(server, joined.workspace, joined.member, joined.token, pin, project.folder.canonicalPath)
                accounts.put(project.id, account)
                accounts.putTeam(project.id, Team(joined.member, archived = false, type = type))
                val ended = ArrayList<String>()
                val sync = ProjectSync(project, client, account, changing(ended))
                sync.share()
                val pushed = sync.push(info.maxPushBatch, info.maxFileSize, originals(server))
                ActionResult.Done(
                    buildJsonObject {
                        put("workspace", joined.workspace)
                        joined.inviteCode?.let { put("invite_code", it) }
                        put("sent", pushed.sent)
                        put("rejected", pushed.rejected)
                    },
                    endsUndo = ended.distinct(),
                )
            }
        },
        SyncAction(
            JOIN, "Join workspace",
            "Joins the team workspace on the server at [server] (taking only the key [pin] when given) with an [invite_code] as a new member ([nickname], on [device]), or with " +
                "a [transfer_code] as the member it was issued for, makes a new project for it (named in [language]) and brings in its " +
                "layers and features; the open project closes, and nothing in it may be unsaved",
            Risk.SEND, JOIN_PARAMS, """{"server": "https://geo.example.org", "invite_code": "K7QX2MPA", "nickname": "李四", "device": "Mate 60"}""",
        ) { p ->
            unsaved()?.let { return@SyncAction it }
            val server = p.text("server")!!.trim()
            val invite = p.text("invite_code")?.takeIf { it.isNotBlank() }
            val transfer = p.text("transfer_code")?.takeIf { it.isNotBlank() }
            val pin = p.text("pin")?.takeIf { it.isNotBlank() }
            if ((invite == null) == (transfer == null)) return@SyncAction ActionResult.Failed(BAD_REQUEST, "an invite code or a transfer code, one of them")
            if (invite != null && p.text("nickname").isNullOrBlank()) return@SyncAction ActionResult.Failed(BAD_REQUEST, "a nickname comes with an invite code")
            remote {
                val client = SyncClient(transport(server, pin))
                val info = client.info()
                newerProtocol(info)?.let { return@remote it }
                if (info.protocol != PROTOCOL || "sync" !in info.capabilities) return@remote ActionResult.Failed(UNSUPPORTED, "the server does not speak protocol v1 sync")
                val joined = if (transfer != null) client.joinWithTransferCode(transfer, p.text("device")!!) else client.join(invite!!, p.text("nickname")!!, p.text("device")!!)
                // A team that keeps some layer off members' phones gets an online project; its leader keeps the team's (ADR 0018, 0019).
                // Not known (the request failed): the invite's preview of what members keep says, when there is one; the next
                // sync moves the project where the team's settings for this member say.
                val access = runCatching { client.access(joined.workspace, joined.token) }.getOrNull()
                val online = when {
                    joined.member == joined.leader -> false
                    access != null -> Team(joined.leader, archived = false, access = access).online(joined.member)
                    else -> invite != null && runCatching { client.invite(invite).keepRows == Level.NONE }.getOrDefault(false)
                }
                val opened = workspace.createAndOpen(joined.workspaceName, p.text("language") ?: "en", online)
                if (opened !is ActionResult.Done) return@remote opened
                val project = checkNotNull(workspace.current)
                val account = SyncAccount(server, joined.workspace, joined.member, joined.token, pin, project.folder.canonicalPath)
                accounts.put(project.id, account)
                project.link(joined.workspace)
                val ended = ArrayList(opened.endsUndo)
                val sync = ProjectSync(project, client, account, changing(ended))
                val pulled = sync.pull(info.maxPullBatch)
                keepNicknames(sync.project, client, account)
                keepTeam(sync.project, client, account)?.let { keepRules(sync.project, it, account) }
                ActionResult.Done(
                    buildJsonObject {
                        put("project", sync.project.name)
                        put("workspace", joined.workspace)
                        put("pulled", pulled.rows)
                        put("layers", pulled.layers)
                        renamed(sync)
                    },
                    endsUndo = ended.distinct(),
                )
            }
        },
        SyncAction(
            NOW, "Sync now",
            "Sends the open project's saved edits to the workspace it syncs with, then brings in the workspace's changes; a share cut " +
                "short is finished first. Changes come in only while nothing is unsaved (pulled is null then, also when edits start while " +
                "the phone waits on the server: the pull stops and goes on next time). One sync of a project at a time (busy). A dissolved team " +
                "(archived) takes nothing: its changes still come in. The project then moves where the team's settings for this member " +
                "say (moved: online or local, ADR 0018, 0019); an online project is deleted once this phone is no longer in the team (removed) " +
                "or the team is dissolved (dissolved)",
            Risk.SEND, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            // The lock is let go while it waits on the server: a second sync.now of the project could start meanwhile.
            if (!going.add(project.id)) return@SyncAction ActionResult.Failed(BUSY, "a sync of the project is going already")
            try {
                var done = syncNow(project, account)
                // A field or a layer changed while it waited opens the project's file again: the sync starts anew on what it is now.
                repeat(SYNC_TRIES - 1) {
                    if ((done as? ActionResult.Failed)?.code != CLOSED) return@SyncAction done
                    val again = workspace.current?.takeIf { it.id == project.id && accounts.of(it.id)?.token == account.token } ?: return@SyncAction done
                    done = syncNow(again, account)
                }
                done
            } finally {
                going.remove(project.id)
            }
        },
        SyncAction(
            INVITE, "Invite code",
            "The invite code of the workspace the open project syncs with, for a member who may invite others; null for the others",
            Risk.VIEW, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote {
                val code = SyncClient(transport(account.server, account.pin)).inviteCode(account.workspace, account.token)
                ActionResult.Done(buildJsonObject { if (code == null) put("invite_code", JsonNull) else put("invite_code", code) })
            }
        },
        SyncAction(
            TEAM_AI, "Team AI service",
            "The open project's team's AI model service (protocol v1 13): whether it is on, the service's host, the model, " +
                "this member's monthly tokens and use; the leader also sees its address and everyone's use",
            Risk.VIEW, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote { ActionResult.Done(SyncClient(transport(account.server, account.pin)).teamAI(account.workspace, account.token)) }
        },
        SyncAction(
            TEAM_AI_SET, "Set team AI service",
            "Sets the team's AI model service, the leader only: [enabled], an OpenAI-compatible [base_url] (https, up to /v1), " +
                "the [model], the [key] (left out to keep it), each member's [monthly_tokens] (left out for no limit). The key goes to " +
                "the server and stays there, so only the user does this, on screen",
            Risk.SETTINGS, TEAM_AI_PARAMS, """{"enabled": true, "base_url": "https://api.example.com/v1", "model": "some-model"}""", userOnly = true,
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote { ActionResult.Done(SyncClient(transport(account.server, account.pin)).setTeamAI(account.workspace, account.token, p)) }
        },
        SyncAction(
            TEAM_AI_LOGGING, "Keep what members ask",
            "Turns the leader's record of what members ask the team's AI on or off ([enabled]) and how many [days] it keeps (1 to 30); " +
                "the leader only. The team is told; turning it off deletes the record. Only the user does this, on screen",
            Risk.SETTINGS, TEAM_AI_LOGGING_PARAMS, """{"enabled": true, "days": 7}""", userOnly = true,
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote { ActionResult.Done(SyncClient(transport(account.server, account.pin)).setTeamAILogging(account.workspace, account.token, p)) }
        },
        SyncAction(
            TEAM_AI_LOGS, "What members asked",
            "The leader's record of what members asked the team's AI, newest first, 50 at a time after [before]: each entry's id, " +
                "member, nickname, time, what was sent and the answer. Members' own words, so only the user reads them, on screen",
            Risk.VIEW, TEAM_AI_LOGS_PARAMS, "{}", userOnly = true,
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote {
                val client = SyncClient(transport(account.server, account.pin))
                val entries = client.teamAILogs(account.workspace, account.token, p.text("before"))
                val names = runCatching { client.members(account.workspace, account.token).associate { it.id to it.nickname } }
                    .getOrElse { accounts.nicknames(project.id) }
                ActionResult.Done(
                    buildJsonObject {
                        putJsonArray("entries") {
                            for (e in entries) {
                                val o = e as? JsonObject ?: continue
                                add(JsonObject(o + ("nickname" to JsonPrimitive(names[o.text("member")] ?: ""))))
                            }
                        }
                    },
                )
            }
        },
        SyncAction(
            MEMBER_READ_ONLY, "Member read-only",
            "Makes team member [member] read-only ([on] true: they see and keep what they may, and change nothing on any layer, " +
                "new ones too), or not any more; by the read-only role (ADR 0009), made the first time as [name]. Needs managing members",
            Risk.SETTINGS, MEMBER_READ_ONLY_PARAMS, """{"member": "8d3c", "on": true, "name": "只读"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val on = (p["on"] as? JsonPrimitive)?.booleanOrNull == true
            remote {
                val client = SyncClient(transport(account.server, account.pin))
                val member = client.members(account.workspace, account.token).firstOrNull { it.id == p.text("member") }
                    ?: return@remote ActionResult.Failed(GONE_MEMBER, "no such member")
                val presets = client.roles(account.workspace, account.token).filter { it.readOnly }
                var preset = presets.firstOrNull()
                if (on && preset == null) {
                    preset = client.createRole(account.workspace, account.token, p.text("name")?.trim()?.ifEmpty { null } ?: "Read only", 1, emptyMap(), Rules.READ_ONLY)
                    // A server from before layer defaults (protocol v1 4.4) makes a role that restricts nothing: taken back, and said.
                    if (!preset.readOnly) {
                        runCatching { client.deleteRole(account.workspace, account.token, preset.id) }
                        return@remote ActionResult.Failed(UNSUPPORTED, "the server is too old for read-only members")
                    }
                }
                val next = when {
                    preset == null -> member.roles
                    on -> (member.roles + preset.id).distinct()
                    // Every read-only role goes, should there be more than one.
                    else -> member.roles - presets.map { it.id }.toSet()
                }
                if (next != member.roles) client.setMemberRoles(account.workspace, account.token, member.id, next)
                ActionResult.Done(buildJsonObject { put("member", member.id); put("read_only", on) })
            }
        },
        SyncAction(
            LAYER_READ_ONLY_STATE, "Layer read-only?",
            "Whether shared layer [layer] of the open project is read-only for the team: nobody but the leader changes it (ADR 0009)",
            Risk.VIEW, LAYER_PARAMS, """{"layer": "泉点"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val layer = project.layers.firstOrNull { it.name == p.text("layer") } ?: return@SyncAction ActionResult.Failed(BAD_REQUEST, "no such layer")
            remote {
                val base = SyncClient(transport(account.server, account.pin)).layerOverrides(account.workspace, account.token, layer.id)[Rules.BASE].orEmpty()
                ActionResult.Done(buildJsonObject { put("layer", layer.name); put("read_only", Rules.READ_ONLY.all { (k, v) -> base[k] == v }) })
            }
        },
        SyncAction(
            LAYER_READ_ONLY, "Layer read-only",
            "Makes shared layer [layer] of the open project read-only for the team ([on] true: members see it and change nothing " +
                "on it, deputies too), or not any more; the leader only (ADR 0009)",
            Risk.SETTINGS, LAYER_READ_ONLY_PARAMS, """{"layer": "泉点", "on": true}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val layer = project.layers.firstOrNull { it.name == p.text("layer") } ?: return@SyncAction ActionResult.Failed(BAD_REQUEST, "no such layer")
            val on = (p["on"] as? JsonPrimitive)?.booleanOrNull == true
            remote {
                val client = SyncClient(transport(account.server, account.pin))
                // The base role's other overrides on the layer stay as they are.
                val base = client.layerOverrides(account.workspace, account.token, layer.id)[Rules.BASE].orEmpty()
                val next = if (on) base + Rules.READ_ONLY else base - Rules.READ_ONLY.keys
                if (next != base) client.setLayerOverride(account.workspace, account.token, layer.id, Rules.BASE, next)
                ActionResult.Done(buildJsonObject { put("layer", layer.name); put("read_only", on) })
            }
        },
        SyncAction(
            STATUS, "Sync status",
            "Whether the open project syncs with a workspace, which, and how many changes wait to be sent or were refused; " +
                "files over the server's limit (too_large, with max_file_size) are not among those waiting (files), which wait for Wi-Fi when the user wants so (for_wifi)",
            Risk.VIEW, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id)
            val (waiting, rejected) = project.data(Sending::counts)
            val files = project.data(Outbox::filesWaiting)
            val tooLarge = project.data(Outbox::filesTooLarge)
            ActionResult.Done(
                buildJsonObject {
                    put("linked", account != null)
                    // Let go of from here, with this phone still a member there: dissolved by it, or only disconnected.
                    if (account == null) accounts.left(project.id)?.let { (was, dissolved) ->
                        put("left", if (dissolved) "dissolved" else "here")
                        put("left_server", was.server)
                    }
                    account?.let {
                        put("server", it.server)
                        put("workspace", it.workspace)
                        it.pin?.let { pin -> put("fingerprint", pin) }
                        put("background", it.background)
                        // As the last sync found them: who leads, and whether the team dissolved.
                        val team = accounts.teamOf(project.id)
                        put("leader", team?.leader == it.member)
                        put("archived", team?.archived == true)
                        // The workspace type (custom when the base role matches none), null when not known yet; the keep lease.
                        if (team?.type == null) put("type", JsonNull) else put("type", team.type)
                        put("keep_lease_days", team?.keepLeaseDays ?: 3)
                        team?.serverVersion?.let { v -> put("server_version", v) }
                        // This phone's project is kept in the app (ADR 0018): leaving deletes it, or keeps one's own rows
                        // when the team's rules let some stay (keeps_after_leaving, ADR 0019).
                        put("online", workspace.isOnline(project.name))
                        if (workspace.isOnline(project.name)) put("keeps_after_leaving", project.data(Keeping::policy)?.keepsAfterLeaving == true)
                    }
                    put("waiting", waiting)
                    put("rejected", rejected)
                    put("files", files)
                    if (files > 0 && account != null && !originals(account.server)) put("for_wifi", true)
                    // Files the server refused as over its limit, not counted among those to upload: with that limit.
                    put("too_large", tooLarge)
                    if (tooLarge > 0) put("max_file_size", project.data(Outbox::tooLarge).limit)
                    put("structure", project.data { SharedSchema.unsent(it, project) }.size)
                    put("conflicts", Conflicts.open(project))
                },
            )
        },
        SyncAction(
            FILE, "Fetch attachment file",
            "Fetches the file [file] (its SHA-256) of type [type], an attachment's original or thumbnail, from the workspace the open " +
                "project syncs with into the project's attachment folder, going on from where an earlier try stopped; gives its path. " +
                "not_uploaded: it is not up yet; later: time ran out (30 seconds, so the phone is not held up), the next try goes on",
            Risk.VIEW, FILE_PARAMS, """{"file": "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08", "type": "image/jpeg"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val sha = p.text("file")!!
            // The hash names the file in the attachment folder: nothing else may.
            if (!HASH.matches(sha)) return@SyncAction ActionResult.Failed(BAD_REQUEST, "file is a SHA-256 in lower-case hex")
            val type = p.text("type")!!
            remote {
                val client = SyncClient(AsideTransport(transport(account.server, account.pin), lock) { stillThere(project, account) })
                when (ProjectSync(project, client, account).fetch(sha, type, until = System.currentTimeMillis() + FETCH_MS)) {
                    Received.DONE -> ActionResult.Done(buildJsonObject { put("path", AttachmentFiles.fileOf(project.attachments, sha, type).path) })
                    Received.NOT_UPLOADED -> ActionResult.Failed(NOT_UPLOADED, "the file is not uploaded yet")
                    Received.BROKEN -> ActionResult.Failed(BROKEN, "what came is not the file its hash names")
                    Received.LATER -> ActionResult.Failed(LATER, "time ran out; the next try goes on from where this one stopped")
                }
            }
        },
        SyncAction(
            SAME_NAMES, "Points of the same name",
            "The names that points of one layer of the open project have from two members or more (each phone counts from D001 by itself), as " +
                "the project here is: the layer, the name and its points (fid, and whose: collector, mine, or left for someone no longer in the " +
                "team), at most 200 names, count telling how many there are. Nothing is changed",
            Risk.VIEW, NO_PARAMS, "{}",
        ) {
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            ActionResult.Done(SameNames.list(project, account.member, accounts.nicknames(project.id)))
        },
        SyncAction(
            CONFLICTS, "Conflicts",
            "The conflicts of the open project waiting to be settled (protocol v1 6.5), as their records came: the layer, the feature (fid, " +
                "name), the field (or geometry), and the value kept against the one that lost, each with whose it is and when, and whether this phone may settle it (settles: " +
                "the leader and the two sides, protocol v1 8.3). A " +
                "geometry's two places are in the layer's CRS, or in srs when given (as the map wants EPSG:4490)",
            Risk.VIEW, CONFLICTS_PARAMS, "{}",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            ActionResult.Done(buildJsonObject { put("conflicts", Conflicts.list(project, account.member, accounts.nicknames(project.id), p.text("srs"), leader = accounts.teamOf(project.id)?.leader == account.member)) })
        },
        SyncAction(
            BACKGROUND, "Stay connected in the background",
            "Whether the open team project stays connected while GeoCrew is not in front ([on]), so that calls for help, roll calls, messages to " +
                "the user and tasks reach them, and their shared position goes on; it uses more battery. On this phone only",
            Risk.EDIT, ON_PARAMS, """{"on": true}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val on = p.text("on") == "true"
            if (on != account.background) {
                accounts.put(project.id, account.copy(background = on))
                backgroundChanged(project.id, on)
            }
            ActionResult.Done(buildJsonObject { put("on", on) })
        },
        SyncAction(
            TEAMS_ON, "Team projects on a server",
            "The projects on this phone that sync with a workspace on the server at [server], by name: where a link from that " +
                "server, as a web login's QR code, belongs",
            Risk.VIEW, SERVER_PARAMS, """{"server": "https://geo.example.org"}""",
        ) { p ->
            val server = sameServer(p.text("server")!!)
            val names = workspace.projectIds().filterValues { id -> accounts.of(id)?.let { sameServer(it.server) == server } == true }.keys.sorted()
            ActionResult.Done(buildJsonObject { putJsonArray("projects") { names.forEach { add(JsonPrimitive(it)) } } })
        },
        SyncAction(
            WEB_LOGIN_DEVICE, "Web login device",
            "The computer a web console login [code] is for (protocol v1 12.1): its browser and system, to show before letting it in. " +
                "The login signs the computer in as this phone's member, so only the user asks for it, on screen",
            Risk.VIEW, WEB_LOGIN_PARAMS, """{"code": "K7QX-2MPA"}""", userOnly = true,
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote {
                val device = SyncClient(transport(account.server, account.pin)).webLoginDevice(account.workspace, account.token, p.text("code")!!)
                ActionResult.Done(buildJsonObject { put("device", device) })
            }
        },
        SyncAction(
            WEB_LOGIN, "Sign in on a computer",
            "Lets the computer showing web console login [code] in as this phone's member, as a new device of theirs that can be " +
                "revoked like any other (protocol v1 12.1). Only the user asks for it, on screen",
            Risk.SETTINGS, WEB_LOGIN_PARAMS, """{"code": "K7QX-2MPA"}""", userOnly = true,
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote {
                val device = SyncClient(transport(account.server, account.pin)).approveWebLogin(account.workspace, account.token, p.text("code")!!)
                // The user did this here and now: this phone need not tell them of it.
                NewDevices.known(accountsDir, project.id, device.at)
                ActionResult.Done(buildJsonObject { put("device", device.name) })
            }
        },
        SyncAction(
            SIGN_OUT_DEVICE, "Sign a device out",
            "Signs device [id] out of the open project's team (protocol v1 5.3): one signed in as the user, that they did not let in. It can " +
                "read and send nothing more, at once; what it had still to send is lost. Coming back takes a new transfer code or login",
            Risk.DELETE, DEVICE_PARAMS, """{"id": "7c9e6679-7425-40de-944b-e07fc1f90ae7"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote {
                try {
                    SyncClient(transport(account.server, account.pin)).signOut(account.workspace, account.token, p.text("id")!!)
                } catch (e: ServerError) {
                    if (e.code != "not_found") throw e // signed out already
                }
                ActionResult.Done(buildJsonObject { put("signed_out", p.text("id")!!) })
            }
        },
        SyncAction(
            TRANSFER, "Transfer code",
            "A one-time code for this phone's member, or with [member] (an id from sync.members) for one who lost their phone, " +
                "issued by the leader, to sign in on another phone (protocol v1 5.3; sync.join with transfer_code there): it lasts " +
                "ten minutes and serves once, a new one ending the last. With the server's address and the key pinned for it, " +
                "which the other phone needs too. The code signs in as that member, so only the user asks for it, on screen",
            Risk.SEND, TRANSFER_PARAMS, """{"member": "7c9e6679-7425-40de-944b-e07fc1f90ae7"}""", userOnly = true,
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val member = p.text("member") ?: account.member
            remote {
                val issued = SyncClient(transport(account.server, account.pin)).transferCode(account.workspace, account.token, member)
                ActionResult.Done(
                    buildJsonObject {
                        put("code", issued.code)
                        issued.expiresAt?.let { put("expires_at", it.toString()) }
                        put("server", account.server)
                        account.pin?.let { put("fingerprint", it) }
                    },
                )
            }
        },
        SyncAction(
            DISSOLVE, "Dissolve team",
            "Dissolves the team the open project syncs with, for its leader: the server archives the workspace (protocol v1 5.1), " +
                "keeping all of it, and members can send nothing more and may leave; their projects stay with them. The project here " +
                "stays as this phone's own, and what it had still to send is not sent",
            Risk.DELETE, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            if (workspace.isOnline(project.name)) unsaved()?.let { return@SyncAction it }
            remote {
                var there = true
                try {
                    SyncClient(transport(account.server, account.pin)).archive(account.workspace, account.token, true)
                } catch (e: ServerError) {
                    // Signed out or the workspace gone: there is no team to end, only this phone to unlink.
                    if (e.code !in GONE) throw e
                    there = false
                }
                letGo(project, account, comeBack = there, dissolved = true)
                ActionResult.Done(buildJsonObject { put("dissolved", account.workspace) })
            }
        },
        SyncAction(
            BACK, "Back to the team",
            "Ties the open project to the team it let go of on this phone again (sync.status: left): it syncs from then on, what was edited here " +
                "meanwhile going too. A team its leader dissolved is opened again by this, for everyone; only the leader can (archived for the others)",
            Risk.SEND, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            if (accounts.of(project.id) != null) return@SyncAction ActionResult.Failed(LINKED, "the project already syncs with a workspace")
            val (account, _) = accounts.left(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project let go of no team it could come back to")
            // Given up for good, and cut off before that was written down: there is nothing to come back with.
            if (!project.records(Outbox::linked)) {
                accounts.forgetLeft(project.id)
                return@SyncAction ActionResult.Failed(NOT_LINKED, "the project was given up as the team's")
            }
            remote {
                val client = SyncClient(AsideTransport(transport(account.server, account.pin), lock))
                val ws = client.workspace(account.workspace, account.token)
                if (ws.archived) {
                    if (ws.leader != account.member) return@remote ActionResult.Failed(DISSOLVED, "the team was dissolved: only its leader opens it again")
                    client.archive(account.workspace, account.token, false)
                }
                if (workspace.current !== project || accounts.left(project.id)?.first != account) return@remote ActionResult.Failed(CLOSED, "the project was closed meanwhile")
                // A copy of it made meanwhile is a project of its own (ADR 0008): the first to come back is the team's.
                accounts.put(project.id, account.copy(path = project.folder.canonicalPath))
                accounts.forgetLeft(project.id)
                accounts.putTeam(project.id, Team(ws.leader, archived = false))
                ActionResult.Done(buildJsonObject { put("workspace", account.workspace); put("reopened", ws.archived) })
            }
        },
        SyncAction(
            FORGET, "Give up the team let go of",
            "The open project will not come back to the team it let go of on this phone (sync.status: left): it is the phone's own from then on, its layers and fields free to change, " +
                "and it can be shared with another team, whole. What was not sent to the old team never will be. Cannot be undone",
            Risk.DELETE, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            if (accounts.of(project.id) != null || accounts.left(project.id) == null) return@SyncAction ActionResult.Failed(NOT_LINKED, "the project let go of no team")
            project.unlink()
            accounts.forgetLeft(project.id)
            ActionResult.Done(buildJsonObject { put("forgotten", true) })
        },
        SyncAction(
            WORKSPACE_TYPE, "Workspace type",
            "Makes the team the open project syncs with of workspace type [type] (protocol v1 4.8, ADR 0019): shared, collab, own " +
                "or secret, which set what members see, keep on their phones and export; the base role's other permissions stay. " +
                "Only the leader may (forbidden). Members' phones follow at their next sync",
            Risk.SETTINGS, TYPE_PARAMS, """{"type": "collab"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val type = p.text("type")!!
            remote {
                val client = SyncClient(transport(account.server, account.pin))
                val base = client.baseRole(account.workspace, account.token)
                val now = client.setBaseRole(account.workspace, account.token, WorkspaceTypes.applied(base.permissions, type), base.version)
                val kept = WorkspaceTypes.of(now.permissions) ?: Team.CUSTOM
                accounts.teamOf(project.id)?.let { accounts.putTeam(project.id, it.copy(type = kept)) }
                ActionResult.Done(buildJsonObject { put("type", kept) })
            }
        },
        SyncAction(
            KEEP_LEASE, "Keep lease",
            "The days members' phones go without reaching the server before they put the team's layers kept only while in the " +
                "team (keep_rows team) away to their own rows, 0 for never (protocol v1 4.9), for one who may change the workspace " +
                "(manage_workspace)",
            Risk.SETTINGS, LEASE_PARAMS, """{"days": 14}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val days = p.text("days")!!.toInt()
            remote {
                val ws = SyncClient(transport(account.server, account.pin)).setKeepLease(account.workspace, account.token, days)
                val team = accounts.teamOf(project.id)?.copy(leader = ws.leader, archived = ws.archived, keepLeaseDays = ws.keepLeaseDays)
                    ?: Team(ws.leader, ws.archived, ws.keepLeaseDays)
                accounts.putTeam(project.id, team)
                ActionResult.Done(buildJsonObject { put("keep_lease_days", ws.keepLeaseDays) })
            }
        },
        SyncAction(
            INVITE_PREVIEW, "Look at an invite",
            "What invite code [invite_code] on the server at [server] (taking only the key [pin] when given) is for, before " +
                "joining (protocol v1 5.1): the workspace's name and what a new member sees (view_rows), keeps on the phone " +
                "(keep_rows) and may export (export_data), overall: a layer may be stricter",
            Risk.VIEW, PREVIEW_PARAMS, """{"server": "https://geo.example.org", "invite_code": "K7QX2MPA"}""",
        ) { p ->
            val server = p.text("server")!!.trim()
            remote {
                val preview = SyncClient(transport(server, p.text("pin")?.takeIf { it.isNotBlank() })).invite(p.text("invite_code")!!)
                ActionResult.Done(
                    buildJsonObject {
                        put("name", preview.name)
                        put("view_rows", preview.viewRows.wire)
                        put("keep_rows", preview.keepRows.wire)
                        put("export_data", preview.exportData)
                    },
                )
            }
        },
        SyncAction(
            MEMBERS, "Team members",
            "The members of the team the open project syncs with, as the server lists them now: id and nickname, which one is " +
                "this phone's (me), which one leads, and those this phone may not write to directly (direct false, protocol v1 11.2)",
            Risk.VIEW, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            remote {
                val client = SyncClient(transport(account.server, account.pin))
                val members = client.members(account.workspace, account.token)
                accounts.putNicknames(project.id, members.associate { it.id to it.nickname })
                val info = runCatching { client.workspace(account.workspace, account.token) }.getOrNull()
                val leader = keepTeam(project, client, account, known = info)?.leader
                val roles = runCatching { client.roles(account.workspace, account.token) }.getOrDefault(emptyList())
                // Who has the read-only preset (ADR 0009), by what the role is.
                val readOnly = roles.filter { it.readOnly }.map { it.id }.toSet()
                // Whom this phone's member may write to directly (protocol v1 11.2); the server decides, this only spares asking in vain.
                val perms = Rules(
                    leader.orEmpty(),
                    roles.associate { it.id to org.geocrew.core.sync.Role(0, it.permissions) },
                    members.associate { it.id to it.roles },
                )
                val memberDms = info?.memberDms ?: true
                ActionResult.Done(
                    buildJsonObject {
                        putJsonArray("members") {
                            for (m in members) {
                                add(
                                    buildJsonObject {
                                        put("id", m.id)
                                        put("nickname", m.nickname)
                                        if (m.id == account.member) put("me", true)
                                        if (m.id == leader) put("leader", true)
                                        if (m.roles.any { it in readOnly }) put("read_only", true)
                                        if (!perms.mayMessageDirectly(memberDms, account.member, m.id)) put("direct", false)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
        SyncAction(
            REMOVE_MEMBER, "Remove member",
            "Takes member [member] (an id from sync.members) out of the team the open project syncs with (protocol v1 5.2), for " +
                "one who may manage members: their phones can sync no more, and what they kept stays with them. Not this phone's " +
                "own member (sync.leave) nor the leader",
            Risk.DELETE, MEMBER_PARAMS, """{"member": "7c9e6679-7425-40de-944b-e07fc1f90ae7"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val member = p.text("member")!!
            if (member == account.member) return@SyncAction ActionResult.Failed(BAD_REQUEST, "one's own member leaves with sync.leave")
            remote {
                SyncClient(transport(account.server, account.pin)).removeMember(account.workspace, account.token, member)
                ActionResult.Done(buildJsonObject { put("removed", member) })
            }
        },
        SyncAction(
            HAND_OVER, "Hand over the lead",
            "The leader hands the lead of the team the open project syncs with to member [member] (an id from sync.members; " +
                "protocol v1 5.2) and stays on as a member, who may then leave. Only the leader may (forbidden)",
            Risk.SETTINGS, MEMBER_PARAMS, """{"member": "7c9e6679-7425-40de-944b-e07fc1f90ae7"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val member = p.text("member")!!
            if (member == account.member) return@SyncAction ActionResult.Failed(BAD_REQUEST, "the lead goes to another member")
            remote {
                val ws = SyncClient(transport(account.server, account.pin)).handOver(account.workspace, account.token, member)
                accounts.putTeam(project.id, accounts.teamOf(project.id)?.copy(leader = ws.leader, archived = ws.archived) ?: Team(ws.leader, ws.archived))
                ActionResult.Done(buildJsonObject { put("leader", ws.leader) })
            }
        },
        SyncAction(
            LEAVE, "Leave team",
            "Leaves the team the open project syncs with (protocol v1 5.2), a right no setting takes away: the project stays here " +
                "as this phone's own, and what it had still to send is not sent. The leader hands over first (leader_must_transfer). " +
                "With [here_only] the server is not asked: for one that cannot be reached any more, this phone lets go of the team " +
                "and stays a member there",
            Risk.DELETE, LEAVE_PARAMS, """{"here_only": true}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            // What may stay moves out of the app's files, which waits for unsaved edits.
            if (workspace.isOnline(project.name)) unsaved()?.let { return@SyncAction it }
            if (p.text("here_only") == "true") {
                letGo(project, account, comeBack = true)
                return@SyncAction ActionResult.Done(buildJsonObject { put("left", account.workspace); put("here_only", true) })
            }
            remote {
                try {
                    SyncClient(transport(account.server, account.pin)).removeMember(account.workspace, account.token, account.member)
                } catch (e: ServerError) {
                    // The leader, which this phone may not have known yet: kept, for the settings to offer handing over.
                    if (e.code == LEADER_MUST_TRANSFER) accounts.putTeam(project.id, Team(account.member, accounts.teamOf(project.id)?.archived == true))
                    // Signed out or the workspace gone: this phone is no member there already.
                    if (e.code !in GONE) throw e
                }
                letGo(project, account)
                ActionResult.Done(buildJsonObject { put("left", account.workspace) })
            }
        },
        SyncAction(
            REJECTED, "Changes not accepted",
            "The open project's changes the server refused (protocol v1 4.6), kept here and not sent again by themselves: the " +
                "reason's code (forbidden, unknown_layer, ...), what each is (feature, attachment, layer) and where, and for a " +
                "feature the fields it changed and whether it moved or deleted it",
            Risk.VIEW, NO_PARAMS, "{}",
        ) { _ ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            ActionResult.Done(buildJsonObject { put("rejected", Rejected.list(project)) })
        },
        SyncAction(
            RETRY, "Send again",
            "Puts a change the server refused, or with none given every one, back to be sent at the next sync (sync.now), as " +
                "it was; one refused for want of a permission goes once the member has it again",
            Risk.EDIT, RETRY_PARAMS, """{"change": "c2b1"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            ActionResult.Done(buildJsonObject { put("retried", Rejected.retry(project, p.text("change"))) })
        },
        SyncAction(
            DISCARD, "Give up change",
            "Gives up a change the server refused: it is not sent, and what this phone has stays as it is",
            Risk.DELETE, DISCARD_PARAMS, """{"change": "c2b1"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            if (!Rejected.discard(project, p.text("change")!!)) return@SyncAction ActionResult.Failed("not_found", "no such refused change")
            ActionResult.Done(buildJsonObject { put("rejected", Rejected.list(project).size) })
        },
        SyncAction(
            RESOLVE, "Settle conflict",
            "Settles [conflict] on the server: [choose] kept leaves the value as it is, lost puts the losing value back (for a " +
                "refused deletion: deletes the feature). Only the leader and the two members it is between may settle it. A value " +
                "put back comes in at once when nothing is unsaved or on its way (pulled is null otherwise, and it comes with the next sync)",
            Risk.SEND, RESOLVE_PARAMS, """{"conflict": "k91x", "choose": "lost"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            val choose = p.text("choose")!!
            remote {
                val client = SyncClient(transport(account.server, account.pin))
                val ended = ArrayList<String>()
                val sync = ProjectSync(project, client, account, changing(ended))
                sync.resolve(p.text("conflict")!!, choose)
                // Nor with changes on their way: a pull leaves their rows as they are here and goes on past them, and the server,
                // that has them already when only its answer was lost, would not send them again. The next sync sends, then pulls.
                val pulled = if (choose == SyncClient.LOST && unsaved() == null && !project.records(Sending::unanswered)) sync.pull(client.info().maxPullBatch) else null
                ActionResult.Done(
                    buildJsonObject {
                        put("open_conflicts", Conflicts.open(sync.project))
                        if (pulled == null) put("pulled", JsonNull) else put("pulled", pulled.rows)
                        renamed(sync)
                    },
                    endsUndo = ended.distinct(),
                )
            }
        },
        SyncAction(
            EDITORS, "Feature editors",
            "Who last edited each feature of a layer of the open project, or with [collected] who collected it, as the team's workspace says " +
                "(protocol v1 6.1, 8.2): by fid, the member's nickname, mine for this phone's user, or left for someone no longer in the team. Features it is not known of are left out; with [collected], unknown lists those that came before the phone kept who collected them",
            Risk.VIEW, EDITORS_PARAMS, """{"layer": "野外点"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val layer = p.text("layer")!!
            val id = project.layers.firstOrNull { it.name == layer }?.id ?: return@SyncAction ActionResult.Failed("invalid", "there is no layer $layer")
            val account = accounts.of(project.id)
            val nicknames = accounts.nicknames(project.id)
            val collected = (p["collected"] as? JsonPrimitive)?.booleanOrNull == true
            val editors = project.data { if (collected) Outbox.owners(it, id) else Outbox.editors(it, id) }
            val unknown = if (collected) project.data { Outbox.unowned(it, id) } else emptyList()
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("editors") {
                        for ((fid, editor) in editors.toSortedMap()) {
                            val mine = editor == Outbox.ME || editor == account?.member
                            val nickname = nicknames[editor]
                            // Nobody listed yet: not known. The list comes with each sync, as the rows do.
                            if (!mine && nickname == null && nicknames.isEmpty()) continue
                            add(buildJsonObject { put("fid", fid); if (mine) put("mine", true) else if (nickname != null) put("nickname", nickname) else put("left", true) })
                        }
                    }
                    if (unknown.isNotEmpty()) putJsonArray("unknown") { unknown.forEach { add(JsonPrimitive(it)) } }
                },
            )
        },
        SyncAction(
            FIELD_RENAME, "Rename shared field",
            "Renames a field of a layer the open project shares with its team, there and here (protocol v1 7.3), online only: its " +
                "values stay. The team having changed the layer meanwhile fails stale, the layer coming in as it is now, to do it again on",
            Risk.EDIT, FIELD_RENAME_PARAMS, """{"layer": "野外点", "field": "描述", "to": "备注"}""",
        ) { p -> changeField(p.text("layer")!!, p.text("field")!!, p.text("to")!!.trim()) },
        SyncAction(
            FIELD_DELETE, "Delete shared field",
            "Deletes a field of a layer the open project shares with its team, there (its values stay in the server's history) and " +
                "here with every value in it, online only; it cannot be undone. The team having changed the layer meanwhile fails stale",
            Risk.DELETE, FIELD_DELETE_PARAMS, """{"layer": "野外点", "field": "备注"}""",
        ) { p -> changeField(p.text("layer")!!, p.text("field")!!, null) },
        SyncAction(
            FIELD_OPTIONS, "Set shared field options",
            "Lets a text field of a layer the open project shares with its team take only one of options, there and here " +
                "(protocol v1 7.3), online only; with none, any text. The team having changed the layer meanwhile fails stale",
            Risk.EDIT, FIELD_OPTIONS_PARAMS, """{"layer": "野外点", "field": "岩性", "options": ["花岗岩", "灰岩"]}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            unsaved()?.let { return@SyncAction it }
            val layer = p.text("layer")!!
            val field = p.text("field")!!
            val found = project.target(layer).store.fields.firstOrNull { it.name == field } ?: throw IllegalArgumentException("$layer has no field $field")
            require(found.type == FieldType.STRING) { "only text fields have options, and $field is ${found.type.name.lowercase()}" }
            val options = p["options"]?.jsonArray?.map { it.jsonPrimitive.content.trim() }?.filter { it.isNotEmpty() }?.distinct()?.ifEmpty { null }
            val ended = ArrayList<String>()
            val done = remote {
                ProjectSync(project, SyncClient(transport(account.server, account.pin)), account, changing(ended)).setOptions(layer, field, options)
                ActionResult.Done(
                    buildJsonObject {
                        put("layer", layer)
                        put("field", field)
                        put("options", optionsJson(options) ?: JsonNull)
                    },
                    endsUndo = ended.distinct(),
                )
            }
            if (done is ActionResult.Failed) done.copy(endsUndo = ended.distinct()) else done
        },
        SyncAction(
            LAYER_DELETE, "Delete shared layer",
            "Deletes a layer the open project shares with its team, there (where it can be restored) and here with all its " +
                "features, online only; here it cannot be undone. No layer may have unsaved edits",
            Risk.DELETE, LAYER_PARAMS, """{"layer": "泉点"}""",
        ) { p ->
            val project = workspace.current ?: return@SyncAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return@SyncAction ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
            unsaved()?.let { return@SyncAction it }
            val layer = p.text("layer")!!
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            remote {
                ProjectSync(project, SyncClient(transport(account.server, account.pin)), account).deleteLayer(layer)
                workspace.deleteLayer(project, layer)
            }
        },
    )

    // Field [field] of shared layer [layer] renamed [to] another name, or deleted with null, with the team (protocol v1 7.3).
    private fun changeField(layer: String, field: String, to: String?): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
        val account = accounts.of(project.id) ?: return ActionResult.Failed(NOT_LINKED, "the project syncs with no workspace")
        unsaved()?.let { return it }
        if (to == null) project.checkFieldDelete(layer, field) else project.checkFieldRename(layer, field, to)
        val ended = ArrayList<String>()
        val done = remote {
            val sync = ProjectSync(project, SyncClient(transport(account.server, account.pin)), account, changing(ended))
            sync.changeField(layer, field, to)
            ActionResult.Done(buildJsonObject { put("layer", layer); put("field", to ?: field); filters(sync.filtersUnsure, sync.filtersCleared) }, endsUndo = ended.distinct())
        }
        // Stale: the layer came in as the team has it now, editing having stopped for it.
        return if (done is ActionResult.Failed) done.copy(endsUndo = ended.distinct()) else done
    }

    // The fields of this phone's that sync gave other names, the team having theirs (protocol v1 7.4), and the filters
    // that a change of fields touched, to tell the user.
    private fun JsonObjectBuilder.renamed(sync: ProjectSync) {
        putJsonArray("renamed") { for (r in sync.renamed) add(buildJsonObject { put("layer", r.layer); put("from", r.from); put("to", r.to) }) }
        filters(sync.filtersUnsure, sync.filtersCleared)
    }

    /** The team projects that stay connected in the background, by id, with the name each has on this phone. */
    fun background(): Map<String, String> {
        val kept = accounts.all().filterValues { it.background }.keys
        // A project deleted from the phone leaves its sign-in behind: nothing is told of it.
        return if (kept.isEmpty()) emptyMap() else workspace.projectIds().entries.filter { it.value in kept }.associate { it.value to it.key }
    }

    /**
     * Follows the realtime channel (protocol v1 section 10) of team project
     * [project] until cancelled, handing each message to [onMessage]: after a
     * connection drops it tries again in 1, 2, 4... seconds, a minute at most,
     * with some jitter, from 1 again once a hello came. On another network,
     * or on one again after none, it connects anew at once: the connection of
     * the network before is dead, though nothing says so. After the phone
     * slept ([wakes]) it tries again at once, or asks the server for a sign
     * of life and connects anew when none comes. It ends when the
     * project syncs with no workspace, or the server says this phone is no
     * longer in (401, 4401). Data itself is pulled: the channel only reminds.
     * A connection that had said hello and dropped is told as a message of
     * this phone's own, of type [LIVE_LOST], so that who was online is not
     * taken as still known.
     * Positions come with the member's nickname as the last sync listed it
     * (nickname). What [outgoing] gives goes to the server while connected,
     * this phone's shared position say (10.3); the rest waits for a connection.
     */
    suspend fun follow(project: String, outgoing: ReceiveChannel<String>? = null, onMessage: suspend (JsonObject) -> Unit) = withContext(Dispatchers.IO) {
        var wait = 1_000L
        while (isActive) {
            val account = accounts.of(project) ?: return@withContext
            val on = network.value
            val socket = try {
                runInterruptible { LiveSocket.open(account.server, account.workspace, account.token, account.pin) }
            } catch (e: LiveRefused) {
                if (e.status == 401 || e.status == 403 || e.status == 404) return@withContext
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (socket != null) {
                coroutineScope {
                    // A read blocked on the socket ends only when it closes: being cancelled closes it. Begun at once: one
                    // cancelled before it ran would close nothing, and the read would go on for a minute.
                    val watch = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            socket.close()
                        }
                    }
                    val moving = launch {
                        var last = on
                        network.collect {
                            if (it != null && last != null && it != last) socket.close()
                            last = it ?: last
                        }
                    }
                    val heard = AtomicLong()
                    // Listening before the server can have said hello: a wake right after it counts.
                    val waking = launch(start = CoroutineStart.UNDISPATCHED) {
                        wakes.collect {
                            // The team's server moved (sync.move_server): the one here is the old one, however well it answers.
                            if (accounts.of(project)?.server != account.server) socket.close()
                            val before = heard.get()
                            if (runCatching { socket.send(PING) }.isSuccess) delay(ANSWER_MS)
                            if (heard.get() == before) socket.close()
                        }
                    }
                    val sending = outgoing?.let { out -> launch { for (m in out) runCatching { socket.send(m) } } }
                    var greeted = false
                    try {
                        while (isActive) {
                            val text = socket.receive() ?: break
                            heard.incrementAndGet()
                            val message = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                            if (message.text("type") == "hello") {
                                wait = 1_000L
                                greeted = true
                            }
                            onMessage(named(project, message))
                        }
                    } catch (e: IOException) {
                        // Dropped: tried again below.
                    } finally {
                        sending?.cancel()
                        moving.cancel()
                        waking.cancel()
                        watch.cancel()
                        socket.close()
                    }
                    if (greeted && isActive) onMessage(JsonObject(mapOf("type" to JsonPrimitive(LIVE_LOST))))
                }
                if (socket.closeCode == LiveSocket.GONE) return@withContext
            }
            val sooner = withTimeoutOrNull(wait + Random.nextLong(wait / 4 + 1)) { merge(network.filter { it != null && it != on }, wakes).first() }
            wait = if (sooner != null) 1_000L else (wait * 2).coerceAtMost(60_000L)
        }
    }

    /**
     * Asks the team's model service through the server for project
     * [projectId] (protocol v1 13.2): [body] is an OpenAI-compatible chat
     * completions request, the answer its status and body as they came. Not
     * an action: it is the assistant's own way to its model, which runs no
     * action itself, and it holds no lock while the model thinks.
     */
    fun teamAIPost(projectId: String, body: String): TeamAIAnswer {
        val account = accounts.of(projectId) ?: throw IOException("the project syncs with no workspace")
        val reply = transport(account.server, account.pin)
            .send("POST", "/api/v1/workspaces/${URLEncoder.encode(account.workspace, "UTF-8")}/ai/chat/completions", account.token, body)
        return TeamAIAnswer(reply.status, reply.body, reply.headers["x-geocrew-ai-logged"] == "1")
    }

    /**
     * Project [project] as it is opened (ADR 0008, 19th supplement): a copy
     * of a team's project - its id signed in for another folder that still
     * holds it - becomes a plain project of its own, with a new id and no
     * sync state; a project that moved takes its sign-in along. Returns the
     * project to go on with.
     */
    fun adopt(project: Project): Project {
        val account = accounts.of(project.id) ?: return project
        val here = project.folder.canonicalPath
        val recorded = account.path
        if (recorded == here) return project
        val there = recorded?.let(::File)
        // The original still where it was signed in: this is the copy. A sealed original (ADR 0018) is there too.
        val gpkg = there?.let { File(it, it.name + ".gpkg") }
        val original = gpkg != null && (if (gpkg.isFile) Projects.idIn(gpkg) == project.id else File(gpkg.path + Sealing.SUFFIX).isFile)
        if (original) return workspace.detach(project)
        accounts.put(project.id, account.copy(path = here))
        return project
    }

    // A realtime message with the members' nicknames put in: a position's, and each of hello's positions.
    private fun named(project: String, message: JsonObject): JsonObject {
        fun withName(o: JsonObject, names: Map<String, String>): JsonObject =
            o.text("member")?.let(names::get)?.let { JsonObject(o + ("nickname" to JsonPrimitive(it))) } ?: o
        return when (message.text("type")) {
            "position" -> withName(message, accounts.nicknames(project))
            "hello" -> {
                val names = accounts.nicknames(project)
                val positions = (message["positions"] as? JsonArray)?.map { (it as? JsonObject)?.let { p -> withName(p, names) } ?: it }
                if (positions == null) message else JsonObject(message + ("positions" to JsonArray(positions)))
            }
            else -> message
        }
    }

    // One sync of [project], the open one, with its team: sync.now's work.
    private fun syncNow(project: Project, account: SyncAccount): ActionResult = remote {
        val online = workspace.isOnline(project.name)
        // Each request waits with the lock let go; once it is back, the project must still be the one open (or
        // the one a change of fields reopened it as).
        var syncing: ProjectSync? = null
        val client = SyncClient(AsideTransport(transport(account.server, account.pin), lock) { stillOurs(syncing?.project ?: project, account) })
        val info = client.info()
        newerProtocol(info)?.let { return@remote it }
        val sync = ProjectSync(project, client, account, changing(null), held = { unsaved() != null }).also { syncing = it }
        // The team dissolved: nothing goes, which the server would refuse change by change; the last of it still comes.
        val team = keepTeam(project, client, account, info.version)
        team?.let { keepRules(project, it, account) }
        val archived = team?.archived == true
        // An online project keeps of a team that ended only what may stay after it (ADR 0018, 0019).
        if (archived && online) return@remote letGoOnline(project, DISSOLVED, "the team was dissolved")
        val out = try {
            if (!archived && !project.data(Outbox::linked)) sync.share()
            val pushed = if (archived) ProjectSync.Pushed(0, 0, 0) else sync.push(info.maxPushBatch, info.maxFileSize, originals(account.server))
            // Rows written into the file under an edit buffer with unsaved edits could clash with them on save.
            val pulled = if (unsaved() == null) sync.pull(info.maxPullBatch) else null
            keepNicknames(sync.project, client, account)
            buildJsonObject {
                put("sent", pushed.sent)
                put("rejected", pushed.rejected)
                put("conflicts", pushed.conflicts + (pulled?.conflicts ?: 0))
                put("open_conflicts", Conflicts.open(sync.project))
                put("same_names", SameNames.count(sync.project, account.member))
                put("structure", sync.project.data { SharedSchema.unsent(it, sync.project) }.size)
                renamed(sync)
                if (pulled == null || pulled.held) put("pulled", JsonNull) else put("pulled", pulled.rows)
                put("layers", pulled?.layers ?: 0)
                put("archived", archived)
            }
        } catch (e: ServerError) {
            // No longer in the team (taken out, signed out, the workspace gone): an online project goes. Asked once
            // more of the workspace itself first: a request within the sync may answer not_found for its own reasons.
            val gone = e.code in GONE && online &&
                try {
                    client.workspace(account.workspace, account.token)
                    false
                } catch (x: ProjectClosed) {
                    throw x
                } catch (x: Exception) {
                    x is ServerError && x.code in GONE
                }
            if (gone) return@remote letGoOnline(project, REMOVED, "this phone is no longer in the team")
            throw e
        }
        // Then where the team's settings for this member say: online when some shared layer is kept off the phone.
        val wanted = team?.online(account.member)
        // Not under edits unsaved, those started while the phone waited too: moveCurrent leaves it for the next sync.
        val ended = if (wanted != null && wanted != online) workspace.moveCurrent(wanted) else null
        ActionResult.Done(
            if (ended == null) out else JsonObject(out + ("moved" to JsonPrimitive(if (wanted == true) MOVED_ONLINE else MOVED_LOCAL))),
            endsUndo = ended.orEmpty(),
        )
    }

    // Fields changed for sync (protocol v1 7.4), the project opened again after; the undo histories that end go into
    // [ended], for the action's result, or without one end at once: sync.now goes on waiting on the server, and what the
    // user does meanwhile is to stay undoable.
    private fun changing(ended: MutableList<String>?): (Project, () -> Unit) -> Project? = { p, change ->
        workspace.changeFieldsForSync(p, change)?.let { (again, closed) ->
            if (ended == null) lock.endUndo(closed) else ended += closed
            again
        }
    }

    // The team let go of here: a project kept on the phone stays as its own; one kept in the app keeps what may stay after
    // the team, as the phone's own, or is deleted when nothing may (ADR 0018, 0019). With [comeBack] this phone stays a
    // member there: one kept on the phone keeps what ties it to the team, and goes on noting its edits for it.
    private fun letGo(project: Project, account: SyncAccount, comeBack: Boolean = false, dissolved: Boolean = false) {
        if (comeBack && !workspace.isOnline(project.name)) {
            accounts.leave(project.id, dissolved)
            forgetTeam(project.id)
            return
        }
        when {
            !workspace.isOnline(project.name) -> project.unlink()
            project.data(Keeping::policy)?.keepsAfterLeaving == true -> keepWhatStays(project)
            else -> workspace.deleteCurrent()
        }
        accounts.remove(project.id)
        forgetTeam(project.id)
    }

    // The team being no longer this phone's, found at a sync: the open online project keeps what may stay, or is deleted;
    // a failure [code] that says which (code_kept). Unsaved edits wait for the next sync when something stays.
    private fun letGoOnline(project: Project, code: String, message: String): ActionResult {
        if (project.data(Keeping::policy)?.keepsAfterLeaving == true) {
            unsaved()?.let { return it }
            keepWhatStays(project)
            accounts.remove(project.id)
            forgetTeam(project.id)
            return ActionResult.Failed("${code}_kept", "$message: what this member may keep stays as the phone's own project")
        }
        workspace.deleteCurrent()
        accounts.remove(project.id)
        forgetTeam(project.id)
        return ActionResult.Failed(code, "$message: the online project is deleted")
    }

    // What may stay after the team (protocol v1 4.9), taken out of the app's files as the phone's own project.
    private fun keepWhatStays(project: Project) {
        project.prune(leaving = true)
        project.unlink()
        project.data(Keeping::clear)
        workspace.moveCurrent(false)
    }

    // This member's keeping rules written into the project, kept in the app's files, with the server's answer just now
    // (protocol v1 4.9); one kept on the phone keeps everything and has none.
    private fun keepRules(project: Project, team: Team, account: SyncAccount) {
        val access = team.access
        project.records { ds ->
            if (team.online(account.member) && access != null) {
                Keeping.record(ds, account.member, access, team.keepLeaseDays, System.currentTimeMillis())
            } else {
                Keeping.clear(ds)
            }
        }
    }

    // A server of a protocol newer than this app's (protocol v1 3.3): asked nothing more, the app to be updated first.
    private fun newerProtocol(info: ServerInfo): ActionResult.Failed? =
        if (info.protocol > PROTOCOL) ActionResult.Failed(APP_TOO_OLD, "the server speaks protocol v${info.protocol}, this app v$PROTOCOL: update the app") else null

    // The workspace as the server says now, kept for the status and for where the project goes; null when the server did
    // not say. This member's access is worked out again only when its version moved, and the type with it; the server's
    // [serverVersion] when given, else the one kept. Layers the new access shows more of are queued for the project's next
    // pull to bring from the start (protocol v1 10.4), and the rows it no longer shows to go from the phone, before the
    // access is kept: whichever call comes to know it, the next sync compares with it.
    private fun keepTeam(project: Project, client: SyncClient, account: SyncAccount, serverVersion: String? = null, known: WorkspaceInfo? = null): Team? {
        val ws = known ?: unlessClosed { client.workspace(account.workspace, account.token) } ?: return null
        val last = accounts.teamOf(project.id)
        val fresh = last?.access?.takeIf { it.version == ws.accessVersion && last.leader == ws.leader } == null
        val access = if (fresh) unlessClosed { client.access(account.workspace, account.token) } ?: last?.access else last?.access
        val type = if ((fresh && access !== last?.access) || last?.type == null) {
            unlessClosed { WorkspaceTypes.of(client.baseRole(account.workspace, account.token).permissions) ?: Team.CUSTOM } ?: last?.type
        } else {
            last.type
        }
        val version = serverVersion?.takeIf { it.isNotBlank() } ?: last?.serverVersion
        if (access != null && access !== last?.access) {
            ProjectSync.queueBackfill(project, access.widenedFrom(last?.access))
            ProjectSync.queueNarrowing(project, access.narrowedFrom(last?.access), access)
        }
        return Team(ws.leader, ws.archived, ws.keepLeaseDays, type, access, version).also { accounts.putTeam(project.id, it) }
    }

    // The members' nicknames for conflict records, as the server lists them now; when that fails, the last ones stay.
    private fun keepNicknames(project: Project, client: SyncClient, account: SyncAccount) {
        val members = unlessClosed { client.members(account.workspace, account.token) } ?: return
        accounts.putNicknames(project.id, members.associate { it.id to it.nickname })
    }

    // After each wait on the server: [project] must still be the one open, and [account]'s. Left meanwhile, it keeps nothing
    // of the team, and what a sync still under way wrote into it would be missed when it is shared again.
    private fun stillOurs(project: Project, account: SyncAccount) {
        if (workspace.current !== project || accounts.of(project.id)?.token != account.token) throw ProjectClosed()
    }

    // As stillOurs, for a file coming into the project's folder: its fields or layers changed meanwhile are no matter.
    private fun stillThere(project: Project, account: SyncAccount) {
        val now = workspace.current
        if (now?.id != project.id || now.folder != project.folder || accounts.of(project.id)?.token != account.token) throw ProjectClosed()
    }

    // Unsaved edits in the open project, which a pull must not write under: those being made, and those left in a
    // journal by a crash with the layer not edited since, which come back when it is (a pull under them could make an
    // interrupted save look done, and they would be lost).
    private fun unsaved(): ActionResult.Failed? {
        val editing = workspace.editing.layersBeingEdited
        val left = workspace.current?.let { p -> p.layers.filter { it.name !in editing && p.journaled(it.id) }.map { it.name } }.orEmpty()
        val layers = editing.filter(workspace.editing::isModified) + left
        return if (layers.isEmpty()) null else ActionResult.Failed(UNSAVED, "save or discard the edits of ${layers.joinToString()} first")
    }

    // A call to the server: a refusal and a network failure each become a failure of the action, with what to tell the user.
    private inline fun remote(block: () -> ActionResult): ActionResult = try {
        block()
    } catch (e: ProjectClosed) {
        ActionResult.Failed(CLOSED, e.message ?: "the project was closed")
    } catch (e: ServerError) {
        ActionResult.Failed(e.code, e.message ?: "the server refused")
    } catch (e: Untrusted) {
        ActionResult.Failed(UNTRUSTED, "the server's certificate is not vouched for: check its key (sync.key) with the leader, then give it as the pin")
    } catch (e: KeyChanged) {
        ActionResult.Failed(KEY_CHANGED, "the server's key changed to ${e.seen}: never taken without the leader's word")
    } catch (e: ProjectSync.Unsupported) {
        ActionResult.Failed(MIXED, e.message ?: "a layer the workspace cannot take")
    } catch (e: IOException) {
        ActionResult.Failed(OFFLINE, e.message ?: "the server cannot be reached")
    }

    private class SyncAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        params: JsonObject,
        example: String,
        // A credential in the output: for the user's own screen, not the AI, a plugin or MCP.
        private val userOnly: Boolean = false,
        private val body: suspend (JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW, examples = listOf(schema(example)))

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult =
            if (userOnly && caller != Caller.USER) ActionResult.Failed(USER_ONLY, "only the user asks for this, on screen") else body(params)
    }

    companion object {
        const val SHARE = "sync.share"
        const val JOIN = "sync.join"
        const val INVITE = "sync.invite"
        const val NOW = "sync.now"
        const val STATUS = "sync.status"
        const val KEY = "sync.key"
        const val CONFLICTS = "sync.conflicts"
        const val SAME_NAMES = "sync.same_names"
        const val FILE = "sync.file"
        const val RESOLVE = "sync.resolve"
        const val REJECTED = "sync.rejected"
        const val LEAVE = "sync.leave"
        const val TRANSFER = "sync.transfer_code"
        const val SIGN_OUT_DEVICE = "sync.device_sign_out"
        const val TEAM_AI = "sync.team_ai"
        const val TEAM_AI_SET = "sync.team_ai_set"

        /** The type of [follow]'s own message when a connection drops; never a server's (protocol v1 10.2). */
        const val LIVE_LOST = "geocrew.connection_lost"

        // The app's own ping (10.1), and how long its answer may take on a poor signal.
        private const val PING = """{"type": "ping"}"""
        private const val ANSWER_MS = 10_000L
        const val REPIN = "sync.repin"
        const val DELETED_LAYERS = "sync.deleted_layers"
        const val LAYER_RESTORE = "sync.layer.restore"
        const val MEMBER_READ_ONLY = "sync.member_read_only"
        const val LAYER_READ_ONLY = "sync.layer_read_only"
        const val LAYER_READ_ONLY_STATE = "sync.layer_read_only_state"
        const val TEAM_AI_LOGGING = "sync.team_ai_logging"
        const val TEAM_AI_LOGS = "sync.team_ai_logs"
        const val WEB_LOGIN_DEVICE = "sync.web_login_device"
        const val TEAMS_ON = "sync.teams_on"
        const val BACKGROUND = "sync.background"
        const val WEB_LOGIN = "sync.web_login"

        /** A failure: the web login code is wrong, used or out of time (protocol v1 12.1). */
        const val BAD_CODE = "bad_code"

        /** A failure: this phone is no longer in the team, and its online project was deleted (ADR 0018). */
        const val REMOVED = "removed"

        /** A failure: the team was dissolved, and this phone's online project was deleted (ADR 0018). */
        const val DISSOLVED = "dissolved"

        /** Failures: as [REMOVED] and [DISSOLVED], but what this member may keep stays as the phone's own project (ADR 0019). */
        const val REMOVED_KEPT = "removed_kept"
        const val DISSOLVED_KEPT = "dissolved_kept"
        const val DISSOLVE = "sync.dissolve"
        const val BACK = "sync.back_to_team"
        const val FORGET = "sync.forget_team"
        const val MEMBERS = "sync.members"
        const val WORKSPACE_TYPE = "sync.workspace_type"
        const val KEEP_LEASE = "sync.keep_lease"
        const val INVITE_PREVIEW = "sync.invite_preview"
        const val HAND_OVER = "sync.hand_over"
        const val REMOVE_MEMBER = "sync.remove_member"

        /** Where sync.now moved the project (moved): into the app as an online one, or out to the phone's folder. */
        const val MOVED_ONLINE = "online"
        const val MOVED_LOCAL = "local"

        /** A failure: the action gives out a credential, so only the user runs it. */
        const val USER_ONLY = "user_only"

        /** A failure: the leader leaves only once someone else leads (protocol v1 5.2). */
        const val LEADER_MUST_TRANSFER = "leader_must_transfer"

        // Refusals that say this phone is no member of the workspace any more.
        private val GONE = setOf("unauthorized", "not_found")
        const val RETRY = "sync.retry"
        const val DISCARD = "sync.discard"
        const val EDITORS = "sync.editors"
        const val FIELD_RENAME = "sync.field.rename"
        const val FIELD_DELETE = "sync.field.delete"
        const val FIELD_OPTIONS = "sync.field.options"
        const val LAYER_DELETE = "sync.layer.delete"

        /** [RESOLVE]'s choices (protocol v1 8.3): keep the value as it is, or take the one that lost. */
        const val KEEP = SyncClient.KEPT
        const val TAKE_LOST = SyncClient.LOST

        /** Failure codes besides the server's own (protocol v1 3.2). */
        const val NO_PROJECT = "no_project"
        const val LINKED = "linked"
        const val NOT_LINKED = "not_linked"
        const val UNSUPPORTED = "unsupported"

        /** The server speaks a newer protocol than this app (protocol v1 3.3): the app is to be updated first. */
        const val APP_TOO_OLD = "app_too_old"

        /** The protocol's major version this app speaks. */
        const val PROTOCOL = 1
        const val MIXED = "mixed_geometry"
        const val OFFLINE = "offline"

        /** A failure: the team changed the layer since the phone's structure of it (protocol v1 7.3); sync.now brings it in. */
        const val STALE = "stale"

        /** A failure: another field of the team's layer has the name (protocol v1 7.2). */
        const val NAME_TAKEN = "name_taken"
        const val UNSAVED = "unsaved"

        /** A failure: the project was closed while the phone waited on the server; nothing more of it was touched. */
        const val CLOSED = "closed"

        // How often a sync starts anew when the project's fields or layers change under it.
        private const val SYNC_TRIES = 5

        /** A failure: another sync.now of the project is going; what was saved since it started may need one more after it. */
        const val BUSY = "busy"
        const val BAD_REQUEST = "invalid"
        const val GONE_MEMBER = "not_found"
        const val UNTRUSTED = "untrusted"
        const val KEY_CHANGED = "key_changed"
        const val NOT_UPLOADED = "not_uploaded"
        const val BROKEN = "broken"
        const val LATER = "later"

        // How long sync.file fetches at a time: every other action waits on it meanwhile.
        private const val FETCH_MS = 30_000L

        private val HASH = Regex("[0-9a-f]{64}")

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        private val SHARE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["server", "nickname", "device"],
                "properties": {"server": {"type": "string"}, "pin": {"type": "string"}, "name": {"type": "string"}, "nickname": {"type": "string"},
                "device": {"type": "string"}, "type": {"enum": ["shared", "collab", "own", "secret"]}}}""",
        )
        private val JOIN_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["server", "device"],
                "properties": {"server": {"type": "string"}, "pin": {"type": "string"}, "invite_code": {"type": "string"}, "transfer_code": {"type": "string"},
                "nickname": {"type": "string"}, "device": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val LAYER_ID_PARAMS = schema("""{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "string"}}}""")
        private val REPIN_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["fingerprint"], "properties": {"fingerprint": {"type": "string", "minLength": 16, "maxLength": 128}}}""",
        )
        private val KEY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["server"], "properties": {"server": {"type": "string"}}}""",
        )
        private val FILE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["file", "type"],
                "properties": {"file": {"type": "string"}, "type": {"type": "string"}}}""",
        )
        private val RESOLVE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["conflict", "choose"],
                "properties": {"conflict": {"type": "string"}, "choose": {"enum": ["kept", "lost"]}}}""",
        )
        private val FIELD_RENAME_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "to"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "to": {"type": "string"}}}""",
        )
        private val FIELD_OPTIONS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "options": {"type": "array", "items": {"type": "string"}}}}""",
        )
        private val FIELD_DELETE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}}}""",
        )
        private val EDITORS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "collected": {"type": "boolean"}}}""",
        )
        private val LAYER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}}}""",
        )
        private val CONFLICTS_PARAMS = schema("""{"type": "object", "additionalProperties": false, "properties": {"srs": {"type": "string"}}}""")
        private val RETRY_PARAMS = schema("""{"type": "object", "additionalProperties": false, "properties": {"change": {"type": "string"}}}""")
        private val DISCARD_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["change"], "properties": {"change": {"type": "string"}}}""",
        )
        private val LEAVE_PARAMS = schema("""{"type": "object", "additionalProperties": false, "properties": {"here_only": {"type": "boolean"}}}""")
        private val TYPE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["type"], "properties": {"type": {"enum": ["shared", "collab", "own", "secret"]}}}""",
        )
        private val LEASE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["days"], "properties": {"days": {"type": "integer", "minimum": 0, "maximum": 365}}}""",
        )
        private val PREVIEW_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["server", "invite_code"], "properties": {"server": {"type": "string"}, "pin": {"type": "string"}, "invite_code": {"type": "string"}}}""",
        )
        private val SERVER_PARAMS = schema("""{"type": "object", "additionalProperties": false, "required": ["server"], "properties": {"server": {"type": "string"}}}""")

        // A server's address as two links to it compare: no slash at the end, the scheme and host in lower case.
        internal fun sameServer(s: String): String {
            val t = s.trim().trimEnd('/')
            val at = t.indexOf("://")
            if (at < 0) return t.lowercase()
            val end = t.indexOf('/', at + 3).let { if (it < 0) t.length else it }
            return t.substring(0, end).lowercase() + t.substring(end)
        }

        private val WEB_LOGIN_PARAMS = schema("""{"type": "object", "additionalProperties": false, "required": ["code"], "properties": {"code": {"type": "string", "minLength": 8, "maxLength": 12}}}""")
        private val TRANSFER_PARAMS = schema("""{"type": "object", "additionalProperties": false, "properties": {"member": {"type": "string"}}}""")
        private val DEVICE_PARAMS = schema("""{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "string", "minLength": 1}}}""")
        private val MEMBER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["member"], "properties": {"member": {"type": "string"}}}""",
        )
        private val TEAM_AI_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["enabled", "base_url", "model"],
                "properties": {"enabled": {"type": "boolean"}, "base_url": {"type": "string"}, "model": {"type": "string"}, "key": {"type": "string"},
                "monthly_tokens": {"type": "integer", "minimum": 0}, "max_tokens": {"type": "integer", "minimum": 1, "maximum": 8192}}}""",
        )
        private val MEMBER_READ_ONLY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["member", "on"],
                "properties": {"member": {"type": "string"}, "on": {"type": "boolean"}, "name": {"type": "string", "maxLength": 32}}}""",
        )
        private val LAYER_READ_ONLY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "on"], "properties": {"layer": {"type": "string"}, "on": {"type": "boolean"}}}""",
        )
        private val TEAM_AI_LOGGING_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["enabled"],
                "properties": {"enabled": {"type": "boolean"}, "days": {"type": "integer", "minimum": 1, "maximum": 30}}}""",
        )
        private val TEAM_AI_LOGS_PARAMS = schema("""{"type": "object", "additionalProperties": false, "properties": {"before": {"type": "string"}}}""")
        private val ON_PARAMS = schema("""{"type": "object", "additionalProperties": false, "required": ["on"], "properties": {"on": {"type": "boolean"}}}""")
        private val NO_PARAMS = schema("""{"type": "object", "additionalProperties": false, "properties": {}}""")
    }
}

/** The team's model's answer through its server (protocol v1 13.2): its status and body, and whether the leader's record kept it (13.3). */
data class TeamAIAnswer(val status: Int, val body: String, val kept: Boolean)

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
