package org.geocrew.core.ai

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A model service the user brings (ADR 0011): an OpenAI-compatible API at
 * [baseUrl] (up to and with `/v1`, say), the user's [apiKey] and the [model]
 * to ask. [maxTokens] bounds a reply; [extra] goes into every request as it
 * is, for a service's own settings such as a reasoning effort. What is sent
 * and the reply together are kept within [contextTokens]. With [stream] a
 * reply comes as the model writes it.
 */
data class ModelConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val maxTokens: Int = 1024,
    val extra: JsonObject = JsonObject(emptyMap()),
    val contextTokens: Int = 32_000,
    val stream: Boolean = false,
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

/** What the model answered: text for the user, tool calls, or both; and what it cost. It is [cut] when it reached the longest reply allowed. */
data class ModelReply(val text: String?, val calls: List<ToolCall>, val promptTokens: Int?, val replyTokens: Int?, val cut: Boolean = false)

/** A refusal of the model service: its HTTP status and what it said. */
class ModelError(val status: Int, message: String) : IOException(message)

/** The reply stopped coming before its end: the network went, or the service gave up. */
class CutOff : IOException("the reply ended in the middle")

/** The user stopped the request. */
class Stopped : IOException("stopped")

/** Stops, from another thread, what waits for the model: the connection is closed, and the request ends as [Stopped]. */
class Stop {
    @Volatile
    var stopped = false
        private set
    private var close: (() -> Unit)? = null

    /** Closing a connection may touch the network: not on the app's main thread. */
    fun stop() {
        val open = synchronized(this) {
            stopped = true
            close
        }
        runCatching { open?.invoke() }
    }

    fun check() {
        if (stopped) throw Stopped()
    }

    internal fun <T> during(close: () -> Unit, block: () -> T): T {
        synchronized(this) {
            check()
            this.close = close
        }
        try {
            return block()
        } catch (e: IOException) {
            throw if (stopped) Stopped() else e
        } finally {
            synchronized(this) { this.close = null }
        }
    }
}

/** One HTTP request to the model service (an HTTP connection, or a fake in tests). */
fun interface ModelTransport {
    fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String>

    /** The same, with each line of an answer given to [onLine] as it comes; of a refusal, the text. By default they come all at once. */
    fun lines(url: String, headers: Map<String, String>, body: String, onLine: (String) -> Unit): Pair<Int, String> {
        val (status, text) = post(url, headers, body)
        if (status in 200..299) text.lineSequence().forEach(onLine)
        return status to text
    }
}

/** The model service over HTTP(S), with the system's certificate authorities. */
class HttpModelTransport(private val timeoutMs: Int = 120_000, private val stop: Stop = Stop()) : ModelTransport {
    override fun post(url: String, headers: Map<String, String>, body: String): Pair<Int, String> =
        opened(url, headers, body) { c, status -> status to (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty() }

    override fun lines(url: String, headers: Map<String, String>, body: String, onLine: (String) -> Unit): Pair<Int, String> =
        opened(url, headers, body) { c, status ->
            if (status !in 200..299) return@opened status to c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            c.inputStream.bufferedReader().use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    stop.check()
                    onLine(line)
                }
            }
            status to ""
        }

    private fun opened(url: String, headers: Map<String, String>, body: String, read: (HttpURLConnection, Int) -> Pair<Int, String>): Pair<Int, String> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            return stop.during(close = c::disconnect) {
                c.requestMethod = "POST"
                c.connectTimeout = minOf(timeoutMs, 30_000)
                c.readTimeout = timeoutMs
                c.doOutput = true
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                c.outputStream.use { it.write(body.toByteArray()) }
                read(c, c.responseCode)
            }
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
    /** Whether replies come as they are written: not from a service that refused to send them so. */
    var streams = config.stream
        private set

    val contextTokens get() = config.contextTokens
    val maxTokens get() = config.maxTokens

    /** Asks the model; [onText] gets its words so far each time more of them come. */
    fun chat(messages: List<ChatMessage>, tools: List<Tool> = emptyList(), onText: ((String) -> Unit)? = null): ModelReply {
        val url = config.baseUrl.trimEnd('/') + "/chat/completions"
        val headers = mapOf("Authorization" to "Bearer ${config.apiKey}", "Content-Type" to "application/json")
        if (streams) {
            val reader = ReplyStream(onText ?: {})
            val (status, text) = transport.lines(url, headers, body(messages, tools, stream = true).toString(), reader::line)
            if (status in 200..299) return reader.end()
            // Not every service can: then asked for the whole reply at once.
            if (status !in NO_STREAM) throw refusal(status, text)
            streams = false
        }
        val (status, text) = transport.post(url, headers, body(messages, tools, stream = false).toString())
        if (status !in 200..299) throw refusal(status, text)
        return ReplyStream.whole(text).also { r -> r.text?.let { onText?.invoke(it) } }
    }

    private fun refusal(status: Int, text: String): ModelError {
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        return ModelError(status, ((parsed?.get("error") as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull ?: text.take(200))
    }

    private fun body(messages: List<ChatMessage>, tools: List<Tool>, stream: Boolean): JsonObject = buildJsonObject {
        put("model", config.model)
        // Newer services have a name of their own for it, given among the extras.
        if ("max_completion_tokens" !in config.extra) put("max_tokens", config.maxTokens)
        if (stream) {
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
        }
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

    private companion object {
        // What services answer that do not know "stream" or its options.
        val NO_STREAM = setOf(400, 404, 405, 406, 415, 422, 501)
    }
}
