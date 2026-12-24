package org.geocrew.core.edit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/** The values of one feature as edited, without reading its layer: for the app itself, to put them back later. Not open to the AI. */
class FeatureLook(private val editing: Editing) : Action {
    override val spec = ActionSpec(
        ID, "Look at a feature", "The values of feature fid of a layer being edited, as edited",
        Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": ["layer", "fid"], "properties": {"layer": {"type": "string"}, "fid": {"type": "integer"}}}""").jsonObject,
        Risk.VIEW, Stability.INTERNAL, examples = listOf(Json.parseToJsonElement("""{"layer": "野外点", "fid": 12}""").jsonObject),
    )

    override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
        val layer = params.getValue("layer").jsonPrimitive.content
        val fid = params.getValue("fid").jsonPrimitive.long
        val feature = editing.feature(layer, fid) ?: return ActionResult.Failed("not_found", "there is no feature $fid in $layer, or it is not being edited")
        return ActionResult.Done(buildJsonObject { put("values", feature.properties) })
    }

    companion object {
        const val ID = "feature.look"
    }
}
