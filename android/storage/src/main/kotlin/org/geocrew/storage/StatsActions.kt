package org.geocrew.storage

import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException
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
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Templates
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.StatsClient
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted

/**
 * What the open team project's members collected, day by day (protocol v1
 * section 16). Counted by the server, of what this member sees: the phone may
 * not have it all, and nothing of it is kept.
 */
class StatsActions(
    private val workspace: Workspace,
    accountsDir: File,
    private val lock: Aside = Aside.DIRECT,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)

    val actions: List<Action> = listOf(
        object : Action {
            override val spec = ActionSpec(
                READ, "Team statistics",
                "How much the open team project's members collected, as the server counts what the user sees: a cell for each day, member and layer with its rows, and for layers of lines their length in metres (track: it is a layer of recorded tracks). " +
                    "[from], [to]: the first and last day, YYYY-MM-DD, either may be left out. Of one [layer] only, by name, and divided by the values of its [field]. unmeasured: lines left out of the lengths. fields: what the layer can be divided by. Needs signal",
                PARAMS, Risk.VIEW, Stability.PREVIEW,
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                val project = workspace.current ?: return ActionResult.Failed(ChatActions.NO_PROJECT, "no project is open")
                val account = accounts.of(project.id) ?: return ActionResult.Failed(ChatActions.NOT_LINKED, "the project is no team's")
                return try {
                    ActionResult.Done(read(project, account, params))
                } catch (e: ServerError) {
                    // The path itself is not known there: a server from before statistics (protocol 3.3).
                    if (e.code == "http_404" || e.code == "http_405") ActionResult.Failed(OLD_SERVER, "the server has no statistics yet: update it")
                    else ActionResult.Failed(if (e.own) e.code else ChatActions.OFFLINE, e.message ?: "the server refused")
                } catch (e: Untrusted) {
                    ActionResult.Failed(ChatActions.UNTRUSTED, "the server's certificate is not vouched for")
                } catch (e: KeyChanged) {
                    ActionResult.Failed(ChatActions.KEY_CHANGED, "the server's key changed")
                } catch (e: IOException) {
                    ActionResult.Failed(ChatActions.OFFLINE, e.message ?: "the server cannot be reached")
                } catch (e: DateTimeParseException) {
                    ActionResult.Failed(ChatActions.INVALID, "a day is YYYY-MM-DD")
                } catch (e: IllegalArgumentException) {
                    ActionResult.Failed(ChatActions.INVALID, e.message ?: "invalid")
                }
            }
        },
    )

    private fun read(project: Project, account: SyncAccount, p: JsonObject): JsonObject {
        val layers = project.layers.associateBy { it.id }
        val layer = p.text("layer")?.let { name -> project.layers.firstOrNull { it.name == name } ?: throw IllegalArgumentException("there is no layer $name") }
        val field = p.text("field")?.let { f -> project.fieldIds(requireNotNull(layer) { "a field is of a layer" }.name)[f] ?: throw IllegalArgumentException("there is no field $f") }
        val tracks = project.layers.filter { isTrack(project, it) }.map { it.id }.toSet()
        val server = AsideTransport(transport(account.server, account.pin), lock)
        val stats = StatsClient(server)
            .read(account.workspace, account.token, zone().id, p.text("from")?.let(LocalDate::parse), p.text("to")?.let(LocalDate::parse), layer?.id, field)
        var names = accounts.nicknames(project.id)
        // Someone who joined since the last sync is counted already: asked for, so as not to be taken for one who left.
        val stranger = stats.cells.any { it.member !in names }
        val asked = if (stranger) runCatching { SyncClient(server).members(account.workspace, account.token).associate { it.id to it.nickname } }.getOrNull() else null
        if (asked != null) {
            names = asked
            runCatching { if (accounts.of(project.id)?.token == account.token) accounts.putNicknames(project.id, asked) }
        }
        return buildJsonObject {
            putJsonArray("cells") {
                for (c in stats.cells) addJsonObject {
                    put("day", c.day.toString())
                    put("member", c.member)
                    val name = names[c.member]
                    if (name != null) put("name", name) else put(if (asked == null) "unnamed" else "left", true)
                    if (c.member == account.member) put("me", true)
                    put("layer", c.layer)
                    // One the phone has not got yet goes without a name.
                    layers[c.layer]?.let { put("layer_name", it.name) }
                    if (c.layer in tracks) put("track", true)
                    put("rows", c.rows)
                    c.metres?.let { put("metres", it) }
                    if (field != null) put("value", c.value ?: JsonNull)
                    if (c.other) put("other", true)
                }
            }
            put("unmeasured", stats.unmeasured)
            // What the layer can be divided by, and what it is coloured by.
            if (layer != null) {
                putJsonArray("fields") { project.target(layer.name).store.fields.filter { it.type != FieldType.OTHER }.forEach { add(JsonPrimitive(it.name)) } }
                (project.styles[layer.id]?.get("field") as? JsonPrimitive)?.contentOrNull?.let { put("coloured_by", it) }
            }
            stats.values?.let { put("values", it) }
        }
    }

    // A layer made here from the template says so; a teammate's comes without, and is known by the two times each track has.
    private fun isTrack(project: Project, layer: Project.Layer): Boolean {
        if (layer.template == Templates.TRACK.id) return true
        if (!layer.geometry.orEmpty().endsWith("LINESTRING")) return false
        val times = project.target(layer.name).store.fields.filter { it.type == FieldType.DATETIME }.map { it.name }.toSet()
        return listOf(Templates.STARTED, Templates.ENDED).all { key -> Templates.TRACK.fields.first { it.key == key }.names.values.any(times::contains) }
    }

    companion object {
        const val READ = "team.stats"

        /** Failure codes besides the chat's and the server's own. */
        const val OLD_SERVER = "old_server"

        private val PARAMS = Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "properties": {"from": {"type": "string", "format": "date"}, "to": {"type": "string", "format": "date"},
                "layer": {"type": "string"}, "field": {"type": "string"}}}""",
        ).jsonObject
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
