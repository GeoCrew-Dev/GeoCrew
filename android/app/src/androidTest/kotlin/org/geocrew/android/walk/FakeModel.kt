package org.geocrew.android.walk

import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A model service on the phone itself, which answers with what a walk gave it, in turn, and keeps what it was asked: the
 * assistant's pages can be walked through with no model, no key and nothing sent anywhere.
 */
class FakeModel : AutoCloseable {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private class Answer(val message: JsonObject, val slowly: Boolean = false, val breaksOff: Boolean = false)

    private val answers = LinkedBlockingQueue<Answer>()

    /** The address to set as the model service's. */
    val address = "http://127.0.0.1:${socket.localPort}/v1"

    /** The requests so far, as they came. */
    val asked = CopyOnWriteArrayList<JsonObject>()

    init {
        thread(isDaemon = true, name = "fake model") {
            while (!socket.isClosed) runCatching { socket.accept() }.onSuccess { s -> thread(isDaemon = true) { s.use { runCatching { serve(it) } } } }
        }
    }

    /** The next answer is in words; [slowly], a few letters a second, to be seen coming and stopped; or it [breaksOff] half way. */
    fun says(text: String, slowly: Boolean = false, breaksOff: Boolean = false) = answers.put(Answer(buildJsonObject { put("content", text) }, slowly, breaksOff))

    /** The next answer asks for [calls]: actions by id, with their parameters. */
    fun calls(vararg calls: Pair<String, String>) = answers.put(
        Answer(
            buildJsonObject {
                put("content", JsonNull)
                putJsonArray("tool_calls") {
                    calls.forEachIndexed { i, (action, params) ->
                        addJsonObject {
                            put("index", i)
                            put("id", "call$i")
                            put("type", "function")
                            putJsonObject("function") { put("name", action.replace(".", "__")); put("arguments", params) }
                        }
                    }
                }
            },
        ),
    )

    private fun serve(client: Socket) {
        val from = client.getInputStream()
        var length = 0
        while (true) {
            val line = line(from)
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
        }
        val body = ByteArray(length)
        var at = 0
        while (at < length) at += from.read(body, at, length - at).also { if (it < 0) return }
        val request = Json.parseToJsonElement(body.decodeToString()).jsonObject
        asked += request
        val answer = answers.take()
        val to = client.getOutputStream()
        fun send(text: String) {
            to.write(text.encodeToByteArray())
            to.flush()
        }
        if (request["stream"] != JsonPrimitive(true)) {
            val whole = buildJsonObject {
                putJsonArray("choices") { addJsonObject { put("message", answer.message); put("finish_reason", "stop") } }
                putJsonObject("usage") { put("prompt_tokens", 900); put("completion_tokens", 40) }
            }.toString()
            return send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${whole.encodeToByteArray().size}\r\nConnection: close\r\n\r\n$whole")
        }
        // As the services do: the words a few letters at a time, then what it took, then the end.
        fun chunk(delta: JsonObject, end: String?) = send("data: " + buildJsonObject { putJsonArray("choices") { addJsonObject { put("index", 0); put("delta", delta); put("finish_reason", end) } } } + "\n\n")
        send("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
        val words = (answer.message["content"] as? JsonPrimitive)?.contentOrNull
        if (words == null) {
            chunk(answer.message, null)
        } else {
            val pieces = words.chunked(3)
            for (piece in if (answer.breaksOff) pieces.take(pieces.size / 2) else pieces) {
                chunk(buildJsonObject { put("content", piece) }, null)
                if (answer.slowly) Thread.sleep(400)
            }
            if (answer.breaksOff) return
        }
        chunk(JsonObject(emptyMap()), if (words == null) "tool_calls" else "stop")
        send("data: {\"choices\": [], \"usage\": {\"prompt_tokens\": 900, \"completion_tokens\": 40}}\n\ndata: [DONE]\n\n")
    }

    private fun line(from: InputStream): String {
        val text = StringBuilder()
        while (true) {
            val b = from.read()
            if (b < 0 || b == '\n'.code) return text.toString().trimEnd('\r')
            text.append(b.toChar())
        }
    }

    override fun close() = socket.close()
}
