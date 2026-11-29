package org.geocrew.core.ai

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A model service the user brings (ADR 0011): an OpenAI-compatible API at
 * [baseUrl] (up to and with `/v1`, say), the user's [apiKey] and the [model]
 * to ask. [maxTokens] bounds a reply; [extra] goes into every request as it
 * is, for a service's own settings such as a reasoning effort.
 */
data class ModelConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val maxTokens: Int = 1024,
    val extra: JsonObject = JsonObject(emptyMap()),
)

/** One message of a conversation with the model. */
sealed interface ChatMessage {
    data class System(val text: String) : ChatMessage
    data class User(val text: String) : ChatMessage
    data class Assistant(val text: String?, val calls: List<ToolCall> = emptyList()) : ChatMessage
    data class Tool(val callId: String, val result: String) : ChatMessage
}

/** A tool the model may call: an action, by a name the API takes, its description and its parameters' JSON Schema. */
data class Tool(val name: String, val description: String, val parameters: JsonObject)

/** The model asking for a tool: [arguments] as it wrote them, parsed when they are a JSON object. */
data class ToolCall(val id: String, val name: String, val arguments: JsonObject?, val raw: String)

/** What the model answered: text for the user, tool calls, or both; and what it cost. */
data class ModelReply(val text: String?, val calls: List<ToolCall>, val promptTokens: Int?, val replyTokens: Int?)

/** A refusal of the model service: its HTTP status and what it said. */
class ModelError(val status: Int, message: String) : IOException(message)

/** One HTTP request to the model service (an HTTP connection, or a fake in tests). */
fun interface ModelTransport {
    fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String>
}

/** The model service over HTTP(S), with the system's certificate authorities. */
class HttpModelTransport(private val timeoutMs: Int = 60_000) : ModelTransport {
    override fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.doOutput = true
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(body.toByteArray()) }
            val status = c.responseCode
            val text = (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return status to text
        } finally {
            c.disconnect()
        }
    }
}

/**
 * The one model client (ADR 0011): OpenAI-compatible chat completions with
 * tool calling, for the phone's own key now and the server's proxy later.
 */
class ModelClient(private val config: ModelConfig, private val transport: ModelTransport = HttpModelTransport()) {
    private val json = Json { ignoreUnknownKeys = true }

    fun chat(messages: List<ChatMessage>, tools: List<Tool> = emptyList()): ModelReply {
        val body = buildJsonObject {
            put("model", config.model)
            put("max_tokens", config.maxTokens)
            putJsonArray("messages") { messages.forEach { add(messageJson(it)) } }
            if (tools.isNotEmpty()) {
                putJsonArray("tools") {
                    for (t in tools) addJsonObject {
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", t.name)
                            put("description", t.description)
                            put("parameters", t.parameters)
                        }
                    }
                }
                put("tool_choice", "auto")
            }
            for ((k, v) in config.extra) put(k, v)
        }
        val url = config.baseUrl.trimEnd('/') + "/chat/completions"
        val (status, text) = transport.post(url, mapOf("Authorization" to "Bearer ${config.apiKey}", "Content-Type" to "application/json"), body.toString())
        val parsed = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (status !in 200..299) {
            val said = ((parsed?.get("error") as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull ?: text.take(200)
            throw ModelError(status, said)
        }
        val message = ((parsed?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
            ?: throw IOException("the model service answered without a message")
        val calls = (message["tool_calls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { c ->
            val f = c["function"] as? JsonObject ?: return@mapNotNull null
            val raw = (f["arguments"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            ToolCall(
                id = (c["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                name = (f["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                arguments = runCatching { json.parseToJsonElement(raw.ifBlank { "{}" }) as? JsonObject }.getOrNull(),
                raw = raw,
            )
        }
        val usage = parsed["usage"] as? JsonObject
        return ModelReply(
            text = (message["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
            calls = calls,
            promptTokens = (usage?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull,
            replyTokens = (usage?.get("completion_tokens") as? JsonPrimitive)?.intOrNull,
        )
    }

    private fun messageJson(m: ChatMessage): JsonElement = when (m) {
        is ChatMessage.System -> buildJsonObject { put("role", "system"); put("content", m.text) }
        is ChatMessage.User -> buildJsonObject { put("role", "user"); put("content", m.text) }
        is ChatMessage.Tool -> buildJsonObject { put("role", "tool"); put("tool_call_id", m.callId); put("content", m.result) }
        is ChatMessage.Assistant -> buildJsonObject {
            put("role", "assistant")
            put("content", m.text?.let(::JsonPrimitive) ?: JsonNull)
            if (m.calls.isNotEmpty()) {
                put("tool_calls", buildJsonArray {
                    for (c in m.calls) addJsonObject {
                        put("id", c.id)
                        put("type", "function")
                        putJsonObject("function") { put("name", c.name); put("arguments", c.raw) }
                    }
                })
            }
        }
    }
}
