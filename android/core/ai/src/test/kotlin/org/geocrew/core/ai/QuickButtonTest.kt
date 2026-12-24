package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Risk

class QuickButtonTest {
    private fun step(risk: Risk) = Step("a.b", JsonObject(mapOf("layer" to JsonPrimitive("泉点"))), "Do", risk)

    @Test
    fun keptAndReadAgain() {
        val buttons = listOf(QuickButton("1", "今天几个", said = "今天采了几个点"), QuickButton("2", "清场", steps = listOf(step(Risk.EDIT), step(Risk.DELETE))))
        assertEquals(buttons, QuickButton.read(QuickButton.write(buttons)))
        assertEquals(emptyList(), QuickButton.read("""{"buttons": [{"id": "1", "name": "空的"}, {"name": "x", "said": "y"}, 3]}"""))
        assertEquals(emptyList(), QuickButton.read(""))
    }

    @Test
    fun onlyWhatCanBeUndoneIsDoneAtAPress() {
        val now = mapOf(
            "map.show_all" to Risk.VIEW, "feature.values" to Risk.EDIT, "feature.add" to Risk.EDIT, "layer.display" to Risk.EDIT, "edits.save" to Risk.EDIT, "layer.style" to Risk.EDIT, "analysis.buffer" to Risk.EDIT,
            "feature.delete" to Risk.DELETE, "chat.send" to Risk.SEND,
        )
        fun atOnce(vararg actions: String) = QuickButton("1", "x", steps = actions.map { Step(it, JsonObject(emptyMap()), it, Risk.VIEW) }).atOnce(now::get)
        assertEquals(listOf(true, true, true), listOf(atOnce("map.show_all"), atOnce("feature.values", "map.show_all"), atOnce("layer.display")))
        for (a in listOf("edits.save", "layer.style", "analysis.buffer", "feature.delete", "chat.send")) assertEquals(false, atOnce("map.show_all", a), "$a cannot be undone in a step, whatever it said when the button was made")
        assertEquals(false, atOnce("gone.action"), "one there is no more")
        assertEquals(false, QuickButton("1", "x", said = "y").atOnce(now::get))
    }

    @Test
    fun stepsForOneFeatureOrOneProjectAreNotForAnother() {
        fun step(action: String, params: String) = Step(action, Json.parseToJsonElement(params).jsonObject, action, Risk.EDIT)
        assertEquals(false, QuickButton.repeats(listOf(step("feature.values", """{"layer": "野外点", "fid": 3, "values": {}}"""))))
        assertEquals(false, QuickButton.repeats(listOf(step("map.show_all", "{}"), step("feature.delete", """{"layer": "野外点", "fids": [3]}"""))))
        assertEquals(true, QuickButton.repeats(listOf(step("layer.display", """{"layer": "野外点", "visible": false}"""))))
        assertEquals(listOf(true, false, true), listOf(step("layer.display", "{}"), step("map.show_all", "{}"), step("layer.create", "{}")).map { QuickButton.ties(listOf(it)) })
        val tied = QuickButton("1", "x", steps = listOf(step("layer.display", """{"layer": "野外点", "visible": false}""")), project = "p1")
        assertEquals(listOf(tied), QuickButton.read(QuickButton.write(listOf(tied))))
    }
}
