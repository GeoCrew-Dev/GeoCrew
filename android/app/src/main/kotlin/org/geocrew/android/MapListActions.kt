package org.geocrew.android

import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.maps.MapList
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.readUpTo
import org.geocrew.storage.Projects

/**
 * The user's own maps handed to teammates as a file, and taken from one (ADR
 * 0015, [MapList]): never with a key. [secrets] are all the keys on this
 * phone, which none of what is written may hold; [root] the GeoCrew folder.
 */
class MapListActions(private val maps: OwnMaps, private val root: () -> File, private val secrets: () -> Collection<String>) {
    val actions: List<Action> = listOf(
        MapListAction(
            ActionSpec(
                EXPORT, "Export basemap sources",
                "Writes the maps the user added on this phone, or only those of [ids], to a file in the export folder for teammates to add on theirs: never with a key. " +
                    "Maps from files on this phone, and any with a key written in its address or name, are left out and listed. So is one whose address only looks as if it had a key in it " +
                    "(may_have_key), unless [ids] names it: ask the user first, who can see the address",
                Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "properties": {"ids": {"type": "array", "items": {"type": "string"}}, "name": {"type": "string"}}}""").jsonObject,
                Risk.SEND, Stability.PREVIEW, examples = listOf(buildJsonObject {}),
            ),
            ::export,
        ),
        MapListAction(
            ActionSpec(
                IMPORT, "Add basemap sources from a file",
                "Adds the maps in [path], a file $EXPORT wrote on this phone or a teammate's, to those on this phone. Those there already are not added again; the user fills in keys himself",
                Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": ["path"], "properties": {"path": {"type": "string"}}}""").jsonObject,
                Risk.SETTINGS, Stability.PREVIEW, examples = listOf(buildJsonObject { put("path", "导入/底图.json") }),
            ),
            ::import,
        ),
    )

    private fun export(p: JsonObject): ActionResult {
        val ids = (p["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
        val named = maps.list.filter { ids == null || it.id in ids }
        if (named.isEmpty()) return ActionResult.Failed("not_found", "there is no such map")
        // Named one by one, it was looked at; all of them at once were not.
        val all = MapList.write(named, secrets())
        val doubtful = if (ids != null) emptyList() else named.filter { m -> MapList.suspicious(m) && all.left.none { it.first == m } }
        val written = if (doubtful.isEmpty()) all else MapList.write(named - doubtful, secrets())
        if (written.count == 0) return ActionResult.Failed(NONE_TO_HAND_ON, "none of them may be handed on")
        val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null } ?: "basemaps"
        val file = try {
            writeExport(File(root(), Projects.EXPORTS), name, "json") { it.write(written.text.toByteArray()) }
        } catch (e: IOException) {
            null
        } ?: return ActionResult.Failed(MapSourceActions.NOT_KEPT, "the file could not be written")
        return ActionResult.Done(
            buildJsonObject {
                put("path", file.path)
                put("written", written.count)
                putJsonArray("left_out") {
                    for ((m, why) in written.left) add(buildJsonObject { put("name", m.name); put("why", why.name.lowercase()) })
                    for (m in doubtful) add(buildJsonObject { put("name", m.name); put("why", "may_have_key") })
                }
            },
        )
    }

    private fun import(p: JsonObject): ActionResult {
        val file = BaseFiles.at(root(), (p.getValue("path") as JsonPrimitive).content)
        val text = try {
            file.inputStream().use { String(it.readUpTo(MOST_BYTES + 1), Charsets.UTF_8) }.takeIf { it.length <= MOST_BYTES }
        } catch (e: IOException) {
            return ActionResult.Failed(MapSourceActions.FILE_GONE, "the file is not there, or cannot be read")
        }
        val read = text?.let { MapList.read(it) { UUID.randomUUID().toString() } } ?: return ActionResult.Failed(NOT_A_LIST, "the file holds no list of maps")
        // The same tiles, whatever they are called there.
        fun same(m: MapSource) = listOf(m.url, m.grid, m.crs, m.tileSize)
        val had = maps.list.map(::same).toMutableSet()
        val new = read.maps.filter { had.add(same(it)) }
        try {
            maps.addAll(new)
        } catch (e: IOException) {
            return ActionResult.Failed(MapSourceActions.NOT_KEPT, "the list of maps could not be written")
        }
        return ActionResult.Done(
            buildJsonObject {
                putJsonArray("added") { for (m in new) add(m.name) }
                put("already", read.maps.size - new.size)
                put("broken", read.broken)
                putJsonArray("need_key") { for (m in new) if (m.keyed && !maps.hasKey(m.keyName)) add(m.name) }
            },
        )
    }

    private class MapListAction(override val spec: ActionSpec, private val body: (JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        const val EXPORT = "basemap.source.export"
        const val IMPORT = "basemap.source.import"

        /** Failure codes: every map asked for is a file here or has a key in it; the file is something else. */
        const val NONE_TO_HAND_ON = "none_to_hand_on"
        const val NOT_A_LIST = "not_a_list"

        private const val MOST_BYTES = 4 * 1024 * 1024
    }
}
