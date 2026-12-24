package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted

/**
 * The team's server at another address (ADR 0014): moved to another machine,
 * or its network gave it another. The phone stays the member it is.
 */
class ServerMove(
    private val workspace: Workspace,
    accountsDir: File,
    private val lock: Aside = Aside.DIRECT,
    // The projects now sync somewhere else: whoever is connected to the old address looks again.
    private val moved: () -> Unit = {},
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)

    val action = object : Action {
        override val spec = ActionSpec(
            MOVE, "The team's server has a new address",
            "The server of the open project's team is at [server] now: this project, and the others of this phone on the same server, sync there from now on, " +
                "signed in as before. Nothing changes unless that server knows the team, and shows the key this phone knows it by; or [pin], a new key the user has " +
                "checked with the leader. Only the user does this, on screen: it says whom the phone trusts",
            PARAMS, Risk.SETTINGS, Stability.PREVIEW,
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            if (caller != Caller.USER) return ActionResult.Failed(SyncActions.USER_ONLY, "only the user asks for this, on screen")
            val project = workspace.current ?: return ActionResult.Failed(SyncActions.NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return ActionResult.Failed(SyncActions.NOT_LINKED, "the project is no team's")
            val server = params.text("server")!!.trim()
            val pin = params.text("pin")?.trim()?.ifEmpty { null } ?: account.pin
            return try {
                check(server, pin, account)
                // Left, or dissolved, while the server was waited on.
                if (accounts.of(project.id) != account) return ActionResult.Failed(SyncActions.NOT_LINKED, "the project is no team's any more")
                accounts.put(project.id, account.copy(server = server, pin = pin))
                var projects = 1
                for ((id, other) in accounts.all()) {
                    if (id == project.id || SyncActions.sameServer(other.server) != SyncActions.sameServer(account.server) || other.pin != account.pin) continue
                    // One it does not know stays where it is: another server may have been behind the old address.
                    if (runCatching { check(server, pin, other) }.isFailure) continue
                    val now = accounts.of(id) ?: continue
                    accounts.put(id, now.copy(server = server, pin = pin))
                    projects++
                }
                moved()
                ActionResult.Done(buildJsonObject { put("server", server); put("projects", projects) })
            } catch (e: ServerError) {
                // It answered as this team's server would not: another server, or no GeoCrew at all.
                if (e.status >= 500) ActionResult.Failed(SyncActions.OFFLINE, "the server cannot answer now")
                else ActionResult.Failed(if (e.own) NOT_THE_TEAM else NO_GEOCREW, "the server at that address does not know this team")
            } catch (e: Untrusted) {
                ActionResult.Failed(SyncActions.UNTRUSTED, "the server's certificate is not vouched for: check its key (sync.key) with the leader, then give it as the pin")
            } catch (e: KeyChanged) {
                ActionResult.Failed(SyncActions.KEY_CHANGED, "the server at that address shows another key: ${e.seen}")
            } catch (e: IOException) {
                ActionResult.Failed(SyncActions.OFFLINE, e.message ?: "the server cannot be reached")
            }
        }
    }

    /** Asks the server at [server] for [account]'s team, as its member; throws when it has none such. */
    private fun check(server: String, pin: String?, account: SyncAccount) {
        val to = AsideTransport(transport(server, pin), lock)
        val client = SyncClient(to)
        // What it is comes first, without the token: that goes to no other kind of server.
        if ("sync" !in client.info().capabilities) throw ServerError(404, "unsupported", "no GeoCrew server", null)
        client.workspace(account.workspace, account.token)
    }

    companion object {
        const val MOVE = "sync.move_server"

        /** A GeoCrew server, but not this team's: it was set up anew, or is someone else's. */
        const val NOT_THE_TEAM = "not_the_team"

        /** Something else answers there. */
        const val NO_GEOCREW = "no_geocrew"

        private val PARAMS = Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "required": ["server"], "properties": {"server": {"type": "string", "minLength": 8}, "pin": {"type": "string", "maxLength": 128}}}""",
        ).jsonObject
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
