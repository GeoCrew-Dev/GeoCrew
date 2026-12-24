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

    // Answers each request with the next reply, keeping every body it was sent.
    private class Replies(private vararg val replies: String) : ModelTransport {
        val bodies = mutableListOf<JsonObject>()

        override fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String> {
            bodies += Json.parseToJsonElement(body).jsonObject
            return 200 to replies[minOf(bodies.size, replies.size) - 1]
        }
    }

    private fun call(name: String, arguments: String, id: String = "c") =
        """{"choices": [{"message": {"tool_calls": [{"id": "$id", "type": "function", "function": {"name": "$name", "arguments": ${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(arguments))}}}]}}],
            "usage": {"prompt_tokens": 100, "completion_tokens": 5}}"""

    private fun toolsOf(body: JsonObject) = body["tools"]!!.jsonArray.map { it.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content }

    private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

    private val specs = listOf(
        ActionSpec("layer.create", "Create layer", "Makes a layer named [name]", schema("""{"type": "object", "required": ["name"], "properties": {"name": {"type": "string"}}}"""), Risk.EDIT, Stability.PREVIEW),
        ActionSpec("map.zoom", "Zoom", "Zooms the map", schema("""{"type": "object", "properties": {"zoomLevel": {"type": "number"}}}"""), Risk.VIEW, Stability.STABLE, aliases = listOf("map.scale")),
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
        assertEquals(listOf("layer__create", "describe"), tools, "a common action and describe; internal actions are not the AI's")
        val manual = body["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content
        assertTrue("- `map` (1): zoom" in manual, "the overview names every group's actions: $manual")
        assertTrue("secret" !in manual)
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
        val broken = Fake(200, """{"choices": [{"message": {"tool_calls": [{"id": "c", "function": {"name": "layer__create", "arguments": "{oops"}}]}}]}""")
        assertEquals(Plan.Unclear("layer.create"), Planner(ModelClient(config, broken)).plan("x", specs, ""))
        val refused = assertFailsWith<ModelError> { ModelClient(config, Fake(401, """{"error": {"message": "invalid api key"}}""")).chat(listOf(ChatMessage.User("x"))) }
        assertEquals(401 to "invalid api key", refused.status to refused.message)
    }

    @Test
    fun theFirstRequestCarriesNoUncommonSchema() {
        val fake = Replies("""{"choices": [{"message": {"content": "哪个图层？"}}]}""")
        Planner(ModelClient(config, fake)).plan("放大", specs, "")
        assertEquals(1, fake.bodies.size)
        val first = fake.bodies.single()
        assertTrue("map__zoom" !in toolsOf(first), "an uncommon action is no tool yet")
        assertTrue("zoomLevel" !in first.toString(), "nor are its parameters anywhere in the request")
        assertTrue("\"name\"" in first["tools"].toString(), "a common action's parameters are")
    }

    @Test
    fun aDescribedActionIsDefinedAndOfferedInTheNextRequest() {
        val fake = Replies(
            call("describe", """{"actions": ["map.scale", "nothing.here", "app.secret"]}""", id = "d1"),
            call("map__zoom", """{"zoomLevel": 12}""", id = "z1"),
        )
        val planner = Planner(ModelClient(config, fake))
        val plan = planner.plan("放大到 12 级", specs, "")
        assertEquals(2, fake.bodies.size)
        assertTrue("map__zoom" in toolsOf(fake.bodies[1]), "the action read is a tool now")
        val answer = fake.bodies[1]["messages"]!!.jsonArray.last().jsonObject
        assertEquals("tool", answer["role"]!!.jsonPrimitive.content)
        assertEquals("d1", answer["tool_call_id"]!!.jsonPrimitive.content)
        val text = answer["content"]!!.jsonPrimitive.content
        assertTrue("### `map.zoom`" in text && "zoomLevel" in text, "found by its alias, in full: $text")
        assertTrue("There is no action `nothing.here`." in text && "There is no action `app.secret`." in text, "an unknown or internal name is said to be missing: $text")
        plan as Plan.Do
        assertEquals("map.zoom", plan.steps.single().action)
        assertEquals(200 to 10, planner.usage, "both requests counted")
    }

    @Test
    fun anActionCalledUnreadRunsOnlyAfterItsDefinition() {
        val fake = Replies(call("map__zoom", """{"zoom": 3}"""), call("map__zoom", """{"zoomLevel": 3}"""))
        val plan = Planner(ModelClient(config, fake)).plan("放大", specs, "")
        val answer = fake.bodies[1]["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonPrimitive.content
        assertTrue(answer.startsWith("Not run") && "zoomLevel" in answer, answer)
        assertEquals("""{"zoomLevel":3}""", (plan as Plan.Do).steps.single().params.toString(), "the second call, made with the schema")
    }

    @Test
    fun threeRoundsWithoutAPlanAreNotUnderstood() {
        val fake = Replies(call("describe", """{"actions": []}"""), call("describe", """{}"""), call("describe", """{"actions": ["map.zoom"]}"""), call("map__zoom", "{}"))
        assertEquals(Plan.Unclear(Planner.DESCRIBE), Planner(ModelClient(config, fake)).plan("嗯", specs, ""))
        assertEquals(Planner.MAX_ROUNDS, fake.bodies.size, "no fourth request")
        assertTrue("Give the ids" in fake.bodies[1]["messages"].toString(), "an empty ask is told what to give")
    }

    private val withSums = specs + org.geocrew.core.ai.tools.ToolActions().actions.map { it.spec }

    @Test
    fun aSumIsWorkedOutAtOnceAndTheModelGoesOnWithIt() {
        val replies = Replies(
            call("tool__calculate", """{"sum": "120 * sin(35)"}""", "s1"),
            call("layer__create", """{"name": "68.8"}""", "c1"),
        )
        val asked = mutableListOf<Pair<String, JsonObject>>()
        val planner = Planner(ModelClient(config, replies), look = { a, p -> asked += a to p; """{"result":"68.8291723621"}""" })
        val plan = planner.plan("……", withSums, "")
        assertEquals(listOf("layer.create"), (plan as Plan.Do).steps.map { it.action }, "the sum is no step for the user to agree to")
        assertEquals(listOf("tool.calculate"), asked.map { it.first })
        val back = replies.bodies[1]["messages"]!!.jsonArray.last().jsonObject
        assertEquals("tool" to "s1", back["role"]!!.jsonPrimitive.content to back["tool_call_id"]!!.jsonPrimitive.content)
        assertTrue("68.8291723621" in back["content"]!!.jsonPrimitive.content)
        assertEquals(200 to 10, planner.usage)
    }

    @Test
    fun sumsWithoutEndGiveUp() {
        val replies = Replies(call("tool__date", "{}"))
        assertEquals(Plan.Unclear(Planner.DESCRIBE), Planner(ModelClient(config, replies), look = { _, _ -> "{}" }).plan("几号", withSums, ""))
        assertEquals(Planner.MAX_ROUNDS + Planner.MAX_LOOKS, replies.bodies.size)
    }

    @Test
    fun aQuestionIsAnsweredOnThePhoneAndTheModelIsNotTold() {
        val query = ActionSpec("data.query", "Look up", "Answers", schema("""{"type": "object", "properties": {"layer": {"type": "string"}}}"""), Risk.VIEW, Stability.PREVIEW)
        val asked = ArrayList<String>()
        val replies = Replies(call("data__query", """{"layer": "露头点"}"""), call("data__query", """{"layer": "露头"}"""), """{"choices": [{"message": {"content": "?"}}]}""")
        val plan = Planner(ModelClient(config, replies), ask = { action, params ->
            asked += "$action $params"
            if ("露头点" in params.toString()) "there is no layer 露头点; the layers are 露头" else null
        }).plan("有几个露头", specs + query, "")
        assertEquals(Plan.Shown(null), plan)
        assertEquals(listOf("""data.query {"layer":"露头点"}""", """data.query {"layer":"露头"}"""), asked)
        // What was wrong went back; the answer did not.
        assertEquals(2, replies.bodies.size)
        assertEquals("there is no layer 露头点; the layers are 露头", replies.bodies[1]["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonPrimitive.content)
        // With something to do as well, that is still asked for.
        val both = Fake(200, """{"choices": [{"message": {"tool_calls": [{"id": "1", "function": {"name": "data__query", "arguments": "{}"}}, {"id": "2", "function": {"name": "layer__create", "arguments": "{\"name\": \"a\"}"}}]}}]}""")
        assertEquals(listOf("layer.create"), (Planner(ModelClient(config, both), ask = { _, _ -> null }).plan("x", specs + query, "") as Plan.Do).steps.map { it.action })
        // Where nothing answers, it is a step like any other.
        assertTrue(Planner(ModelClient(config, Fake(200, call("data__query", "{}")))).plan("x", specs + query, "") is Plan.Do)
    }
}
