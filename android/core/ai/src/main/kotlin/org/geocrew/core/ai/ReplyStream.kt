package org.geocrew.core.ai

import java.io.IOException
import java.util.TreeMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * A reply put together from the lines a service sends while the model writes
 * (server-sent events of chat completion chunks): words, handed to [onText]
 * so far as they have come, and tool calls, whose arguments come in pieces.
 * A service that sends the whole reply at once all the same is read too.
 */
internal class ReplyStream(private val onText: (String) -> Unit) {
    private class Part(var id: String = "", var name: String = "", val arguments: StringBuilder = StringBuilder())

    private val text = StringBuilder()
    private val calls = TreeMap<Int, Part>()
    private val other = StringBuilder()
    private var usage: JsonObject? = null
    private var ended = false
    private var cut = false

    fun line(line: String) {
        if (line.isBlank() || line.startsWith(":") || line.startsWith("event:") || line.startsWith("id:") || line.startsWith("retry:")) return
        if (!line.startsWith("data:")) {
            other.append(line).append('\n')
            return
        }
        val data = line.substring("data:".length).trim()
        if (data == "[DONE]") {
            ended = true
            return
        }
        val chunk = runCatching { Json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return
        (chunk["error"] as? JsonObject)?.let { throw ModelError(((it["code"] ?: it["status"]) as? JsonPrimitive)?.intOrNull ?: 400, (it["message"] as? JsonPrimitive)?.contentOrNull ?: it.toString().take(200)) }
        (chunk["usage"] as? JsonObject)?.let { usage = it }
        val choice = (chunk["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
        val delta = (choice["delta"] ?: choice["message"]) as? JsonObject
        (delta?.get("content") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
            text.append(it)
            onText(text.toString())
        }
        for (c in (delta?.get("tool_calls") as? JsonArray).orEmpty()) call(c as? JsonObject ?: continue)
        (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let {
            ended = true
            cut = it == "length"
        }
    }

    // Some services leave out which call a piece is of: a new id begins the next one, anything else goes on with the last.
    private fun call(c: JsonObject) {
        val id = (c["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
        val last = if (calls.isEmpty()) -1 else calls.lastKey()
        val at = (c["index"] as? JsonPrimitive)?.intOrNull ?: if (last < 0 || (id != null && id != calls.getValue(last).id)) last + 1 else last
        val part = calls.getOrPut(at) { Part() }
        id?.let { part.id = it }
        val f = c["function"] as? JsonObject ?: return
        (f["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { part.name = it }
        part.arguments.append(arguments(f))
    }

    /** The reply, all of it; [CutOff] when it stopped in the middle. */
    fun end(): ModelReply {
        if (!ended && text.isEmpty() && calls.isEmpty() && other.isNotBlank()) return whole(other.toString())
        if (!ended) throw CutOff()
        return ModelReply(
            text.toString().takeIf { it.isNotBlank() },
            calls.values.mapIndexed { i, p -> called(p.id.ifEmpty { "call$i" }, p.name, p.arguments.toString()) },
            count("prompt_tokens"), count("completion_tokens"), cut,
        )
    }

    private fun count(key: String) = (usage?.get(key) as? JsonPrimitive)?.intOrNull

    companion object {
        /** A reply sent all at once, as chat completions gives it. */
        fun whole(answer: String): ModelReply {
            val parsed = runCatching { Json.parseToJsonElement(answer) as? JsonObject }.getOrNull()
            val choice = (parsed?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject
            val message = choice?.get("message") as? JsonObject ?: throw IOException("the model service answered without a message")
            val calls = (message["tool_calls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { c ->
                val f = c["function"] as? JsonObject ?: return@mapNotNull null
                called((c["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (f["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(), arguments(f))
            }
            val usage = parsed["usage"] as? JsonObject
            fun count(key: String) = (usage?.get(key) as? JsonPrimitive)?.intOrNull
            return ModelReply(
                (message["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }, calls, count("prompt_tokens"), count("completion_tokens"),
                cut = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull == "length",
            )
        }

        // As text, which is what they should be; a few services give the object itself.
        private fun arguments(f: JsonObject): String = when (val a = f["arguments"]) {
            null, JsonNull -> ""
            is JsonPrimitive -> a.contentOrNull.orEmpty()
            else -> a.toString()
        }

        private fun called(id: String, name: String, raw: String) =
            ToolCall(id, name, runCatching { Json.parseToJsonElement(raw.ifBlank { "{}" }) as? JsonObject }.getOrNull(), raw)
    }
}
