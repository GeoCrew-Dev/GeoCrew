package org.geocrew.android.walk

import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.storage.Projects
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace

/**
 * Another phone of the team, for walks where two people change something: its own projects, its own account on the
 * [server], and the app's own actions, but no screen.
 */
class Teammate(private val server: String, private val name: String) {
    private val base = File(Phone.context.noBackupFilesDir, "teammate").apply { deleteRecursively() }
    private val workspace = Workspace(Projects(File(base, "GeoCrew"), File(base, "journals"), File(base, "online")))
    private val registry = ActionRegistry().apply {
        workspace.actions.forEach(::register)
        SyncActions(workspace, File(base, "accounts")).actions.forEach(::register)
    }

    fun act(action: String, params: String = "{}"): JsonObject {
        val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
        check(done is Outcome.Done) { "$name: $action: $done" }
        return done.output as? JsonObject ?: JsonObject(emptyMap())
    }

    /** Makes a project of one layer, [layer], with a point [point] in it, and a team of [type] for it; the invite code. */
    fun starts(project: String, layer: String, point: String, language: String, type: String = "shared"): String {
        act(Workspace.CREATE, """{"name": "$project", "language": "$language"}""")
        act(Workspace.LAYER_CREATE, """{"name": "$layer", "language": "$language"}""")
        act(Editing.START, """{"layer": "$layer"}""")
        val field = if (language == "zh") "点名" else "Name"
        act(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [${Sample.LONGITUDE}, ${Sample.LATITUDE}]}, "properties": {"$field": "$point"}}""")
        act(Editing.SAVE, """{"layer": "$layer"}""")
        return act(SyncActions.SHARE, """{"server": "$server", "nickname": "$name", "device": "Phone 2", "type": "$type"}""").getValue("invite_code").jsonPrimitive.content
    }

    /** Joins the team of [code]. */
    fun joins(code: String, language: String) {
        act(SyncActions.JOIN, """{"server": "$server", "invite_code": "$code", "nickname": "$name", "device": "Phone 2", "language": "$language"}""")
    }

    /** Sets [field] of the feature of [layer] that has [value] in [by], saves it and sends it to the team. */
    fun changes(layer: String, by: String, value: String, field: String, to: String) {
        change(::act, layer, by, value, field, to)
        act(SyncActions.NOW)
    }

    companion object {
        /** Sets and saves one value with [act], on whichever phone that is. */
        fun change(act: (String, String) -> JsonElement, layer: String, by: String, value: String, field: String, to: String) {
            val rows = (act(Workspace.FEATURES, """{"layer": "$layer"}""") as JsonObject).getValue("features") as JsonArray
            val fid = rows.map { it.jsonObject }.first { ((it["properties"] as? JsonObject)?.get(by) as? JsonPrimitive)?.contentOrNull == value }.getValue("id").jsonPrimitive.longOrNull
            act(Editing.START, """{"layer": "$layer"}""")
            act(Editing.VALUES, buildJsonObject { put("layer", layer); put("fid", fid); put("values", buildJsonObject { put(field, to) }) }.toString())
            act(Editing.SAVE, """{"layer": "$layer"}""")
        }

        /** A computer asks the team's [server] to sign in, as its web page does (protocol v1 12.1); the code it shows. */
        fun computerAsks(server: String, computer: String): String {
            val c = URI("$server/api/v1/web/logins").toURL().openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write("""{"device": "$computer"}""".encodeToByteArray()) }
            check(c.responseCode in 200..299) { "web login: ${c.responseCode} ${c.errorStream?.bufferedReader()?.readText()}" }
            return Json.parseToJsonElement(c.inputStream.bufferedReader().use { it.readText() }).jsonObject.getValue("code").jsonPrimitive.content
        }
    }
}
