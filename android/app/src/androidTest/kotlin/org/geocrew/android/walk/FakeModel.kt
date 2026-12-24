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
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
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
    private val answers = LinkedBlockingQueue<JsonObject>()

    /** The address to set as the model service's. */
    val address = "http://127.0.0.1:${socket.localPort}/v1"

    /** The requests so far, as they came. */
    val asked = CopyOnWriteArrayList<JsonObject>()

    init {
        thread(isDaemon = true, name = "fake model") {
            while (!socket.isClosed) runCatching { socket.accept() }.onSuccess { s -> thread(isDaemon = true) { s.use { runCatching { serve(it) } } } }
        }
    }

    /** The next answer is in words. */
    fun says(text: String) = answers.put(message { put("content", text) })

    /** The next answer asks for [calls]: actions by id, with their parameters. */
    fun calls(vararg calls: Pair<String, String>) = answers.put(
        message {
            put("content", JsonNull)
            putJsonArray("tool_calls") {
                calls.forEachIndexed { i, (action, params) ->
                    addJsonObject {
                        put("id", "call$i")
                        put("type", "function")
                        putJsonObject("function") { put("name", action.replace(".", "__")); put("arguments", params) }
                    }
                }
            }
        },
    )

    private fun message(what: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject {
        putJsonArray("choices") {
            add(buildJsonObject { putJsonObject("message") { put("role", "assistant"); what() } })
        }
        putJsonObject("usage") { put("prompt_tokens", 900); put("completion_tokens", 40) }
    }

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
        asked += Json.parseToJsonElement(body.decodeToString()).jsonObject
        val answer = answers.take().toString().encodeToByteArray()
        client.getOutputStream().run {
            write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${answer.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
            write(answer)
            flush()
        }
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
