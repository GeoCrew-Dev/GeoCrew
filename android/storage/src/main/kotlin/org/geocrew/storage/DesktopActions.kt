package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.sync.DesktopAccessClient
import org.geocrew.core.sync.DesktopReach
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted

/**
 * Opening the team's data in QGIS (protocol v1 section 17): the read-only
 * tokens it signs in with. Nothing of them is kept on the phone.
 */
class DesktopActions(
    private val workspace: Workspace,
    accountsDir: File,
    private val lock: Aside = Aside.DIRECT,
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)

    val actions: List<Action> = listOf(
        action(
            LIST, "Tokens for QGIS",
            "The read-only tokens QGIS and other desktop GIS read the open team project's data with (OGC API - Features), without the tokens themselves: the user's own, for the leader everyone's; when each was last used. " +
                "[address] is what the desktop GIS is given. What a token reads: may false, nothing, as the user may not export; own, layers of which only what the user collected; none, layers not to be exported; unread, layers whose coordinate system the server cannot convert. Needs signal",
            Risk.VIEW, NO_PARAMS,
        ) { project, account, _ -> list(project, account) },
        action(
            CREATE, "New token for QGIS",
            "A new read-only token called [name], for a desktop GIS to read what the user may export of the open team project. It is given this once; whoever has it can read the data until it is ended, so only the user asks for it, on screen",
            Risk.SEND, CREATE_PARAMS, userOnly = true,
        ) { _, account, p ->
            val (made, token) = client(account).create(account.workspace, account.token, p.text("name")!!.trim())
            buildJsonObject {
                put("id", made.id)
                put("name", made.name)
                put("token", token)
                put("address", DesktopAccessClient.address(account.server))
            }
        },
        action(REVOKE, "End a token for QGIS", "Ends the token [id] of desktop.tokens at once: whatever desktop GIS uses it reads nothing more. The user's own, or as the leader anyone's. It cannot be taken back", Risk.DELETE, REVOKE_PARAMS) { _, account, p ->
            val id = p.text("id")!!
            try {
                client(account).revoke(account.workspace, account.token, id)
            } catch (e: ServerError) {
                // Ended already, on another phone or by an answer that was lost.
                if (e.code != "not_found") throw e
            }
            buildJsonObject { put("ended", id) }
        },
    )

    private fun client(account: SyncAccount) = DesktopAccessClient(AsideTransport(transport(account.server, account.pin), lock))

    private fun list(project: Project, account: SyncAccount): JsonObject {
        val got = client(account).list(account.workspace, account.token)
        val reach = DesktopReach.of(SyncClient(AsideTransport(transport(account.server, account.pin), lock)).access(account.workspace, account.token))
        val names = accounts.nicknames(project.id)
        val layers = project.layers.associate { it.id to it.name }
        return buildJsonObject {
            put("address", DesktopAccessClient.address(account.server))
            put("may", reach.may)
            putJsonArray("tokens") {
                for (t in got.tokens) addJsonObject {
                    put("id", t.id)
                    put("name", t.name)
                    if (t.member == account.member) put("me", true) else names[t.member]?.let { put("member", it) }
                    t.made?.let { put("made", it.toString()) }
                    t.used?.let { put("used", it.toString()) }
                }
            }
            // By their names here; a layer this phone has not got yet has none to say.
            for ((key, ids) in listOf("own" to reach.own, "none" to reach.none, "unread" to got.unread)) putJsonArray(key) { ids.mapNotNull(layers::get).forEach { add(JsonPrimitive(it)) } }
        }
    }

    private fun action(id: String, name: String, description: String, risk: Risk, params: JsonObject, userOnly: Boolean = false, body: (Project, SyncAccount, JsonObject) -> JsonObject) = object : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW)

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            if (userOnly && caller != Caller.USER) return ActionResult.Failed(ChatActions.USER_ONLY, "only the user asks for this, on screen")
            val project = workspace.current ?: return ActionResult.Failed(ChatActions.NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return ActionResult.Failed(ChatActions.NOT_LINKED, "the project is no team's")
            return try {
                ActionResult.Done(body(project, account, params))
            } catch (e: ServerError) {
                // The path itself is not known there: a server from before this (protocol 3.3).
                if (e.code == "http_404" || e.code == "http_405") ActionResult.Failed(StatsActions.OLD_SERVER, "the server cannot be read by desktop GIS yet: update it")
                else ActionResult.Failed(if (e.own) e.code else ChatActions.OFFLINE, e.message ?: "the server refused")
            } catch (e: Untrusted) {
                ActionResult.Failed(ChatActions.UNTRUSTED, "the server's certificate is not vouched for")
            } catch (e: KeyChanged) {
                ActionResult.Failed(ChatActions.KEY_CHANGED, "the server's key changed")
            } catch (e: IOException) {
                ActionResult.Failed(ChatActions.OFFLINE, e.message ?: "the server cannot be reached")
            }
        }
    }

    companion object {
        const val LIST = "desktop.tokens"
        const val CREATE = "desktop.token.create"
        const val REVOKE = "desktop.token.end"

        /** The server's failure code past the most tokens a member may have. */
        const val TOO_MANY = "too_many"

        private val NO_PARAMS = Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "properties": {}}""").jsonObject
        private val CREATE_PARAMS = Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"name": {"type": "string", "minLength": 1, "maxLength": 64}}}""",
        ).jsonObject
        private val REVOKE_PARAMS = Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "string", "minLength": 1}}}""",
        ).jsonObject
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
