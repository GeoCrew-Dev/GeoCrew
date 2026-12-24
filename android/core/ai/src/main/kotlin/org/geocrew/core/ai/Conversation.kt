package org.geocrew.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Something looked up on the phone for the user, by [action] with [params]; [output] stays on the phone (ADR 0028). */
data class Answered(val action: String, val params: JsonObject, val output: JsonObject)

/** What became of a step the user said yes to: done, or not and why, [said] in the user's words. [fid] is the feature it made. */
data class Ran(val done: Boolean, val said: String? = null, val code: String? = null, val fid: Long? = null)

/** One thing the user said to the assistant, [at] a time in milliseconds, and all that came of it. */
data class Turn(
    val said: String,
    val at: Long,
    val state: State = State.ASKING,
    /** The model's words, as far as they came. */
    val text: String? = null,
    val answers: List<Answered> = emptyList(),
    val steps: List<Step> = emptyList(),
    val ran: List<Ran> = emptyList(),
    /** What went wrong, for the user. */
    val failure: String? = null,
    /** The steps were done without asking first ([Trust]); [back] puts things as they were, and [undone] says that it has. */
    val alone: Boolean = false,
    val back: List<Step> = emptyList(),
    val undone: Boolean = false,
) {
    enum class State {
        /** The model is being asked. */
        ASKING,

        /** Its steps wait for the user's yes. */
        WAITING,

        /** Its steps are being done. */
        RUNNING, DONE,

        /** The user did not want the steps done, or went on without. */
        DECLINED,

        /** The user stopped the model. */
        STOPPED,

        /** It did not go: the same can be asked again. */
        FAILED,
    }

    /**
     * What the model is told of it in later requests: what was said, its own words, the steps it asked for and whether they
     * were done. Not what was found on the phone, only that it was answered. A turn that came to nothing is left out.
     */
    fun told(number: Int): List<ChatMessage> {
        // One the app ended in the middle of has steps that may be done: the model must not ask for them again as if they were not.
        if ((state == State.FAILED && steps.isEmpty()) || state == State.ASKING || (text.isNullOrBlank() && answers.isEmpty() && steps.isEmpty())) return emptyList()
        val words = text?.takeIf { it.isNotBlank() }?.let { if (it.length > MOST_WORDS) it.take(MOST_WORDS) + "…" else it }
        val calls = answers.map { it.action to it.params } + steps.map { it.action to it.params }
        val asked = calls.mapIndexed { i, (action, params) -> ToolCall("t${number}c$i", Planner.toolName(action), params, params.toString()) }
        val results = answers.map { Planner.ANSWERED } + steps.indices.map { i ->
            val r = ran.getOrNull(i)
            when {
                state == State.DECLINED -> "Not done: the user did not want it."
                r == null && state == State.FAILED -> "Not known whether it was done: the app was closed. Look before doing it again."
                r == null -> "Not done."
                r.done && undone -> "Done, then undone by the user."
                r.done -> "Done." + (r.fid?.let { " The feature's fid is $it." } ?: "")
                else -> "Failed" + (r.code?.let { ": $it" } ?: "") + "."
            }
        }
        return listOf(ChatMessage.User(said), ChatMessage.Assistant(words, asked)) + asked.zip(results) { c, r -> ChatMessage.Tool(c.id, r) }
    }

    private companion object {
        const val MOST_WORDS = 1_500
    }
}

/** A project's conversation with the assistant as it is kept on the phone, and how much of it goes to the model again. */
object Conversation {
    /** The most turns kept: older ones go. */
    const val MOST_TURNS = 100

    /** The most the model is told of what was said before, in tokens: enough to know what "that one" is. */
    const val MOST_TOLD = 4_000

    /** The latest of [turns], in the order they came, as many whole ones as [most] tokens hold. */
    fun told(turns: List<Turn>, most: Int): List<ChatMessage> {
        var left = minOf(most, MOST_TOLD)
        val out = ArrayDeque<List<ChatMessage>>()
        for (i in turns.indices.reversed()) {
            val m = turns[i].told(i)
            val size = m.sumOf(Tokens::of)
            if (size > left) break
            left -= size
            out.addFirst(m)
        }
        return out.flatten()
    }

    fun write(turns: List<Turn>): String = buildJsonObject {
        put("version", 1)
        putJsonArray("turns") {
            for (t in turns.takeLast(MOST_TURNS)) addJsonObject {
                put("said", t.said)
                put("at", t.at)
                put("state", t.state.name.lowercase())
                t.text?.let { put("text", it) }
                t.failure?.let { put("failure", it) }
                if (t.alone) put("alone", true)
                steps("back", t.back)
                if (t.undone) put("undone", true)
                if (t.answers.isNotEmpty()) putJsonArray("answers") { for (a in t.answers) addJsonObject { put("action", a.action); put("params", a.params); put("output", a.output) } }
                steps("steps", t.steps)
                if (t.ran.isNotEmpty()) putJsonArray("ran") { for (r in t.ran) addJsonObject { put("done", r.done); r.said?.let { put("said", it) }; r.code?.let { put("code", it) }; r.fid?.let { put("fid", it) } } }
            }
        }
    }.toString()

    /**
     * What [write] wrote. What was going on when the app ended is over: a question on its way failed, and steps that waited
     * for a yes are not done any more, as the project may be another by now. What cannot be read is left out.
     */
    fun read(text: String): List<Turn> {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return emptyList()
        return objects(root, "turns").mapNotNull { t ->
            val state = Turn.State.entries.firstOrNull { it.name.lowercase() == t.words("state") } ?: return@mapNotNull null
            Turn(
                t.words("said") ?: return@mapNotNull null, (t["at"] as? JsonPrimitive)?.longOrNull ?: 0,
                when (state) {
                    Turn.State.ASKING, Turn.State.RUNNING -> Turn.State.FAILED
                    Turn.State.WAITING -> Turn.State.DECLINED
                    else -> state
                },
                t.words("text"),
                objects(t, "answers").mapNotNull { a -> Answered(a.words("action") ?: return@mapNotNull null, a["params"] as? JsonObject ?: return@mapNotNull null, a["output"] as? JsonObject ?: return@mapNotNull null) },
                t.steps("steps"),
                objects(t, "ran").map { r -> Ran((r["done"] as? JsonPrimitive)?.booleanOrNull == true, r.words("said"), r.words("code"), (r["fid"] as? JsonPrimitive)?.longOrNull) },
                t.words("failure"), t.words("alone") == "true", t.steps("back"), t.words("undone") == "true",
            )
        }.takeLast(MOST_TURNS)
    }

    private fun objects(o: JsonObject, key: String): List<JsonObject> = (o[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    private fun JsonObject.words(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}

/** How many tokens something takes, on the high side: each service counts in its own way. */
object Tokens {
    /** A Chinese character about one, of other writing about three letters to one. */
    fun of(text: String): Int {
        val wide = text.count { it.code >= 0x2E80 }
        return wide + (text.length - wide + 2) / 3
    }

    // What a message takes beside its words.
    private const val EACH = 6

    fun of(m: ChatMessage): Int = EACH + when (m) {
        is ChatMessage.System -> of(m.text)
        is ChatMessage.User -> of(m.text)
        is ChatMessage.Tool -> of(m.result) + of(m.callId)
        is ChatMessage.Assistant -> of(m.text.orEmpty()) + m.calls.sumOf { of(it.name) + of(it.raw) + EACH }
    }

    fun of(t: Tool): Int = EACH + of(t.name) + of(t.description) + of(t.parameters.toString())
}
