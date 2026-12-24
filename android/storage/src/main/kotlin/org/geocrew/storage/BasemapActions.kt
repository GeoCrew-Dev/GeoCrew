package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/** Which maps the open project shows under its layers, and in what order ([Basemaps]); how each shows is basemap.display. */
class BasemapActions(private val workspace: Workspace) {
    val actions: List<Action> = listOf(
        BasemapAction(
            REPLACE, "Change basemap",
            "Has the open project show these maps under its layers, the first on top, in place of those it shows now. $SOURCES",
            """{"type": "object", "additionalProperties": false, "required": ["basemaps"], "properties": {"basemaps": {"type": "array", "items":
                {"type": "object", "additionalProperties": false, "required": ["source"], "properties": {"source": {"type": "string"}, "name": {"type": "string"}}}}}}""",
            """{"basemaps": [{"source": "tianditu:cta"}, {"source": "tianditu:ter"}]}""",
        ) { maps, p ->
            maps.replace((p["basemaps"] as? JsonArray).orEmpty().map { b -> (b as JsonObject).text("source").orEmpty() to b.text("name").orEmpty() })
        },
        BasemapAction(
            ADD, "Add basemap",
            "Puts one more map under the open project's layers, over those there (at: its place, 0 on top): with others under it, make it see-through with basemap.display. $SOURCES",
            """{"type": "object", "additionalProperties": false, "required": ["source"], "properties": {"source": {"type": "string"}, "name": {"type": "string"},
                "at": {"type": "integer", "minimum": 0}}}""",
            """{"source": "own:3f0c", "name": "1:200 000 geology"}""",
        ) { maps, p -> maps.add(p.text("source").orEmpty(), p.text("name").orEmpty(), (p["at"] as? JsonPrimitive)?.intOrNull ?: 0) },
        BasemapAction(
            MOVE, "Move basemap", "Moves a map under the open project's layers, by its id as project.current lists it, to place to among them, 0 on top",
            """{"type": "object", "additionalProperties": false, "required": ["basemap", "to"], "properties": {"basemap": {"type": "string"}, "to": {"type": "integer", "minimum": 0}}}""",
            """{"basemap": "img", "to": 0}""",
        ) { maps, p -> maps.move(p.text("basemap").orEmpty(), (p["to"] as? JsonPrimitive)?.intOrNull ?: -1) },
        BasemapAction(
            REMOVE, "Take basemap off", "Takes a map from under the open project's layers, by its id as project.current lists it; it stays on this phone to be put back",
            """{"type": "object", "additionalProperties": false, "required": ["basemap"], "properties": {"basemap": {"type": "string"}}}""", """{"basemap": "cia"}""",
        ) { maps, p -> maps.remove(p.text("basemap").orEmpty()) },
    )

    private inner class BasemapAction(id: String, name: String, description: String, params: String, example: String, private val body: (Basemaps, JsonObject) -> Unit) : Action {
        override val spec = ActionSpec(
            id, name, "$description. Saved in the project at once, on this phone only, not undone", Json.parseToJsonElement(params).jsonObject, Risk.EDIT, Stability.PREVIEW,
            examples = listOf(Json.parseToJsonElement(example).jsonObject),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
            try {
                body(project.basemaps, params)
            } catch (e: IllegalArgumentException) {
                return ActionResult.Failed("invalid", e.message.orEmpty())
            }
            return ActionResult.Done(workspace.about())
        }
    }

    companion object {
        const val REPLACE = "basemap.replace"
        const val ADD = "basemap.add"
        const val MOVE = "basemap.move"
        const val REMOVE = "basemap.remove"

        private const val SOURCES = "A source is tianditu:img (imagery), tianditu:vec (map) or tianditu:ter (terrain), each with its labels as one more over it (tianditu:cia, tianditu:cva, tianditu:cta); " +
            "or own: and the id of a map basemap.source.list gives, with its name"

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
