package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/** What was said before: how it is kept on the phone, and what of it the model is told again. */
class ConversationTest {
    private fun o(s: String) = Json.parseToJsonElement(s).jsonObject

    private val looked = Turn(
        "离我最近的泉点在哪", 1_000, Turn.State.DONE, answers = listOf(Answered("data.query", o("""{"layer": "泉点", "near_me": true}"""), o("""{"count": 7, "rows": [{"name": "龙王泉", "metres": 85}]}"""))),
    )
    private val made = Turn(
        "在这里加个点，叫老井", 2_000, Turn.State.DONE, text = "好的",
        steps = listOf(Step("feature.add", o("""{"layer": "井"}"""), "Add", Risk.EDIT), Step("sync.now", o("{}"), "Sync", Risk.SEND)),
        ran = listOf(Ran(true, fid = 25), Ran(false, "连不上服务器 10.0.0.1", "offline")),
    )

    @Test
    fun whatWasFoundIsNotToldWhatWasDoneIs() {
        val m = Conversation.told(listOf(looked, made), 10_000)
        assertEquals(listOf("User", "Assistant", "Tool", "User", "Assistant", "Tool", "Tool"), m.map { it::class.simpleName })
        val all = m.toString()
        assertTrue("龙王泉" !in all && "85" !in all, "the answer stays on the phone: $all")
        assertTrue("near_me" in all, "what was asked is told")
        assertEquals(listOf("Done. The feature's fid is 25.", "Failed: offline."), m.takeLast(2).map { (it as ChatMessage.Tool).result })
        assertTrue("10.0.0.1" !in all, "why it failed in the user's words may hold anything")
        // Every call has its result, by the same name, or a service refuses the lot.
        val calls = m.filterIsInstance<ChatMessage.Assistant>().flatMap { a -> a.calls.map { it.id } }
        assertEquals(calls, m.filterIsInstance<ChatMessage.Tool>().map { it.callId })
        assertEquals(calls.size, calls.toSet().size)
    }

    @Test
    fun whatCameToNothingIsLeftOut() {
        val declined = made.copy(state = Turn.State.DECLINED, ran = emptyList())
        assertTrue(Conversation.told(listOf(declined), 10_000).filterIsInstance<ChatMessage.Tool>().all { it.result.startsWith("Not done: the user") })
        assertEquals(emptyList(), Conversation.told(listOf(Turn("z", 1, Turn.State.FAILED, text = "half"), Turn("x", 1), Turn("y", 1, Turn.State.STOPPED)), 10_000))
    }

    @Test
    fun onlyTheLatestThatFitWhole() {
        val turns = List(300) { Turn("第 $it 句", it.toLong(), Turn.State.DONE, text = "好".repeat(200)) }
        val m = Conversation.told(turns, 1_000)
        assertTrue(m.sumOf(Tokens::of) <= 1_000)
        assertEquals("第 299 句", (m[m.size - 2] as ChatMessage.User).text)
        assertEquals(0, m.size % 2, "no half of a turn")
        assertTrue(Conversation.told(turns, 1_000_000).sumOf(Tokens::of) <= Conversation.MOST_TOLD, "however much the model takes")
        assertEquals(emptyList(), Conversation.told(turns, -50))
    }

    @Test
    fun keptAndReadAgain() {
        val kept = listOf(looked, made, Turn("停", 3, Turn.State.STOPPED, text = "说到一半"), Turn("断", 4, Turn.State.FAILED, failure = "连不上"))
        assertEquals(kept, Conversation.read(Conversation.write(kept)))
        // What was going on when the app ended is not still going on.
        val open = listOf(Turn("问", 1), made.copy(state = Turn.State.WAITING, ran = emptyList()), made.copy(state = Turn.State.RUNNING))
        assertEquals(listOf(Turn.State.FAILED, Turn.State.DECLINED, Turn.State.FAILED), Conversation.read(Conversation.write(open)).map { it.state })
        assertEquals(Conversation.MOST_TURNS, Conversation.read(Conversation.write(List(130) { Turn("$it", 0, Turn.State.DONE, text = "a") })).also { assertEquals("30", it.first().said) }.size)
        for (bad in listOf("", "{", "[]", """{"turns": 3}""", """{"turns": [1, {"said": "a"}, {"said": "b", "state": "later"}]}""")) assertEquals(emptyList(), Conversation.read(bad), bad)
    }

    private val specs = List(400) { ActionSpec("some.action$it", "Name $it", "Does the thing number $it", JsonObject(emptyMap()), Risk.EDIT, Stability.PREVIEW) }

    @Test
    fun aRequestIsKeptWithinWhatTheModelTakes() {
        val bodies = ArrayList<JsonObject>()
        fun ask(context: Int): Plan = Planner(
            ModelClient(ModelConfig("https://m.example/v1", "k", "m", maxTokens = 500, contextTokens = context)) { _, _, body -> bodies += o(body); 200 to """{"choices": [{"message": {"content": "好"}}]}""" },
        ).plan("再来一个", specs, "Open project: 秋季填图", before = List(100) { Turn("第 $it 句", 0, Turn.State.DONE, text = "好".repeat(200)) })

        fun messages(b: JsonObject) = b["messages"]!!.jsonArray.map { it.jsonObject["content"]!!.jsonPrimitive.content }
        ask(32_000)
        val roomy = messages(bodies.last())
        assertTrue(roomy.size > 20 && "action399" in roomy[1], "the names of all actions, and what was said before")
        assertEquals("再来一个", roomy.last())
        ask(8_000)
        assertTrue(messages(bodies.last()).size < roomy.size, "less of what was said before")
        ask(2_500)
        assertTrue(messages(bodies.last()).none { "action399" in it } && bodies.last().toString().length < 5_000, "no names of actions it was not given")
        val sent = bodies.size
        assertTrue(ask(900) is Plan.TooLong)
        assertEquals(sent, bodies.size, "nothing is sent that cannot be taken")
    }

    @Test
    fun stepsTheAppEndedInTheMiddleOfAreToldAsNotKnown() {
        val two = made.steps.first().let { listOf(it, it) }
        val broken = Conversation.read(Conversation.write(listOf(made.copy(state = Turn.State.RUNNING, steps = two, ran = listOf(Ran(true, fid = 9)))))).single()
        assertEquals(Turn.State.FAILED, broken.state)
        val results = Conversation.told(listOf(broken), 10_000).filterIsInstance<ChatMessage.Tool>().map { it.result }.takeLast(2)
        assertTrue(results[0].startsWith("Done.") && "9" in results[0], results[0])
        assertTrue(results[1].startsWith("Not known"), results[1])
    }

    @Test
    fun whatWasDoneWithoutAskingIsKeptWithWhatUndoesIt() {
        val alone = made.copy(alone = true, back = made.steps, undone = true)
        assertEquals(listOf(alone), Conversation.read(Conversation.write(listOf(alone))))
        assertTrue(Conversation.told(listOf(alone), 10_000).filterIsInstance<ChatMessage.Tool>().any { "undone by the user" in it.result })
    }
}
