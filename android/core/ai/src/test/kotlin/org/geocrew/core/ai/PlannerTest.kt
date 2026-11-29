package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

// The model client speaks OpenAI-compatible chat completions; the planner turns tool calls into steps, and nothing else.
class PlannerTest {
    private class Fake(private val status: Int, private val reply: String) : ModelTransport {
        var url = ""
        var headers = emptyMap<String, String>()
        var body: JsonObject? = null

        override fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String> {
            this.url = url
            this.headers = headers
            this.body = Json.parseToJsonElement(body).jsonObject
            return status to reply
        }
    }

    private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

    private val specs = listOf(
        ActionSpec("layer.create", "Create layer", "Makes a layer named [name]", schema("""{"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}"""), Risk.EDIT, Stability.PREVIEW),
        ActionSpec("map.zoom", "Zoom", "Zooms the map", schema("""{"type": "object", "properties": {}}"""), Risk.VIEW, Stability.STABLE),
        ActionSpec("app.secret", "Internal", "Not for the AI", schema("""{"type": "object", "properties": {}}"""), Risk.SETTINGS, Stability.INTERNAL),
    )

    private val config = ModelConfig("https://models.example/v1/", "sk-test", "test-model", extra = schema("""{"reasoning_effort": "low"}"""))

    @Test
    fun toolCallsBecomeStepsToConfirm() {
        val fake = Fake(
            200,
            """{"choices": [{"message": {"role": "assistant", "content": "好的", "tool_calls": [
                {"id": "c1", "type": "function", "function": {"name": "layer__create", "arguments": "{\"name\": \"采样点\"}"}}]}}],
                "usage": {"prompt_tokens": 120, "completion_tokens": 9}}""",
        )
        val planner = Planner(ModelClient(config, fake))
        val plan = planner.plan("新建一个采样点图层", specs, "Project: 秋季填图")
        assertEquals(120 to 9, planner.usage, "what the service said it took")
        assertEquals("https://models.example/v1/chat/completions", fake.url)
        assertEquals("Bearer sk-test", fake.headers["Authorization"])
        val body = fake.body!!
        assertEquals("test-model", body["model"]!!.jsonPrimitive.content)
        assertEquals("low", body["reasoning_effort"]!!.jsonPrimitive.content)
        val tools = body["tools"]!!.jsonArray.map { it.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("layer__create", "map__zoom"), tools, "internal actions are not the AI's")
        assertTrue(body["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonPrimitive.content == "新建一个采样点图层")
        plan as Plan.Do
        assertEquals("layer.create", plan.steps.single().action)
        assertEquals("采样点", plan.steps.single().params["name"]!!.jsonPrimitive.content)
        assertEquals("好的", plan.note)
    }

    @Test
    fun offlineCommandsNeedNoModel() {
        val withUndo = specs + ActionSpec("app.undo", "Undo", "Takes back", schema("""{"type": "object", "properties": {"scope": {"type": "string"}}}"""), Risk.EDIT, Stability.PREVIEW)
        val undo = OfflineCommands.match(" 撤销。", withUndo)!!
        assertEquals("app.undo", undo.steps.single().action)
        assertEquals("project", undo.steps.single().params["scope"]!!.jsonPrimitive.content)
        assertEquals("app.undo", OfflineCommands.match("Undo!", withUndo)!!.steps.single().action)
        assertEquals(null, OfflineCommands.match("撤销那个点", withUndo), "only the phrases themselves")
        assertEquals(null, OfflineCommands.match("同步", withUndo), "an action that is not there")
    }

    @Test
    fun wordsUnknownToolsAndRefusals() {
        assertEquals(Plan.Say("哪个图层？"), Planner(ModelClient(config, Fake(200, """{"choices": [{"message": {"content": "哪个图层？"}}]}"""))).plan("删掉它", specs, ""))
        val unknown = Fake(200, """{"choices": [{"message": {"tool_calls": [{"id": "c", "function": {"name": "app__secret", "arguments": "{}"}}]}}]}""")
        assertEquals(Plan.Unclear("app__secret"), Planner(ModelClient(config, unknown)).plan("x", specs, ""))
        val broken = Fake(200, """{"choices": [{"message": {"tool_calls": [{"id": "c", "function": {"name": "map__zoom", "arguments": "{oops"}}]}}]}""")
        assertEquals(Plan.Unclear("map.zoom"), Planner(ModelClient(config, broken)).plan("x", specs, ""))
        val refused = assertFailsWith<ModelError> { ModelClient(config, Fake(401, """{"error": {"message": "invalid api key"}}""")).chat(listOf(ChatMessage.User("x"))) }
        assertEquals(401 to "invalid api key", refused.status to refused.message)
    }
}
