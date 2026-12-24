package org.geocrew.core.ai

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/** Replies that come as the model writes them, over a real connection: put together, cut off in the middle, and stopped by the user. */
class StreamTest {
    private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val bodies = ArrayList<String>()

    @AfterTest
    fun away() = socket.close()

    // Answers each request in turn with [answers]: the client's socket and what it was sent.
    private fun serve(vararg answers: (Socket, String) -> Unit): ModelConfig {
        thread(isDaemon = true) {
            for (answer in answers) runCatching {
                socket.accept().use { s ->
                    val from = s.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(from.read().toChar())
                    val body = ByteArray(Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt())
                    var at = 0
                    while (at < body.size) at += from.read(body, at, body.size - at)
                    synchronized(bodies) { bodies += body.decodeToString() }
                    answer(s, body.decodeToString())
                }
            }
        }
        return ModelConfig("http://127.0.0.1:${socket.localPort}/v1", "k", "m", stream = true)
    }

    private fun Socket.say(text: String) = getOutputStream().run { write(text.encodeToByteArray()); flush() }

    private val head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n"
    private fun chunk(delta: String, finish: String = "null") = "data: {\"choices\": [{\"index\": 0, \"delta\": $delta, \"finish_reason\": $finish}]}\n\n"

    @Test
    fun wordsAndCallsComeInPieces() {
        val config = serve({ s, _ ->
            s.say(head + ": keep-alive\n\n" + chunk("""{"role": "assistant", "content": ""}""") + chunk("""{"reasoning_content": "想一想"}"""))
            // A character of several bytes split between two packets.
            val word = chunk("""{"content": "好的"}""").encodeToByteArray()
            s.getOutputStream().run { write(word, 0, word.size - 20); flush(); Thread.sleep(50); write(word, word.size - 20, 20); flush() }
            s.say(chunk("""{"content": "，建两个"}"""))
            s.say(chunk("""{"tool_calls": [{"index": 0, "id": "a", "type": "function", "function": {"name": "layer__create", "arguments": ""}}]}"""))
            s.say(chunk("""{"tool_calls": [{"index": 0, "function": {"arguments": "{\"name\": \"泉"}}]}""") + chunk("""{"tool_calls": [{"index": 0, "function": {"arguments": "点\"}"}}]}"""))
            s.say(chunk("""{"tool_calls": [{"index": 1, "id": "b", "function": {"name": "layer__create", "arguments": "{\"name\": \"井\"}"}}]}"""))
            s.say(chunk("{}", "\"tool_calls\"") + "data: {\"choices\": [], \"usage\": {\"prompt_tokens\": 70, \"completion_tokens\": 8}}\n\ndata: [DONE]\n\n")
        })
        val seen = ArrayList<String>()
        val reply = ModelClient(config).chat(listOf(ChatMessage.User("x")), onText = seen::add)
        assertEquals("好的，建两个", reply.text)
        assertEquals(listOf("好的", "好的，建两个"), seen, "the words so far, each time")
        assertEquals(listOf("a layer__create {\"name\":\"泉点\"}", "b layer__create {\"name\":\"井\"}"), reply.calls.map { "${it.id} ${it.name} ${it.arguments}" })
        assertEquals(70 to 8, reply.promptTokens to reply.replyTokens)
        assertTrue("\"stream\":true" in bodies.single())
    }

    @Test
    fun aReplyThatEndsInTheMiddleIsNoReply() {
        val config = serve({ s, _ -> s.say(head + chunk("""{"content": "先把"}""")) })
        val seen = ArrayList<String>()
        assertFailsWith<CutOff> { ModelClient(config).chat(listOf(ChatMessage.User("x")), onText = seen::add) }
        assertEquals(listOf("先把"), seen, "what came is kept by whoever listens")
    }

    @Test
    fun anErrorInTheMiddleIsARefusal() {
        val config = serve({ s, _ -> s.say(head + "data: {\"error\": {\"message\": \"overloaded\", \"code\": 529}}\n\n") })
        val e = assertFailsWith<ModelError> { ModelClient(config).chat(listOf(ChatMessage.User("x"))) }
        assertEquals(529 to "overloaded", e.status to e.message)
    }

    @Test
    fun aServiceThatCannotStreamIsAskedForAllOfIt() {
        val whole = """{"choices": [{"message": {"content": "行"}, "finish_reason": "stop"}]}"""
        val config = serve(
            { s, _ -> s.say("HTTP/1.1 400 Bad Request\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}") },
            { s, _ -> s.say("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$whole") },
            { s, _ -> s.say("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n$whole") },
        )
        val client = ModelClient(config)
        val seen = ArrayList<String>()
        assertEquals("行", client.chat(listOf(ChatMessage.User("x")), onText = seen::add).text)
        assertEquals(listOf("行"), seen)
        client.chat(listOf(ChatMessage.User("y")))
        assertEquals(listOf(true, false, false), bodies.map { "\"stream\":true" in it }, "refused once, it is not tried again")
    }

    @Test
    fun aWholeReplyWhereAStreamWasAskedForIsReadToo() {
        val config = serve({ s, _ -> s.say("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n{\n \"choices\": [{\"message\": {\"content\": \"行\"}}]\n}\n") })
        assertEquals("行", ModelClient(config).chat(listOf(ChatMessage.User("x"))).text)
    }

    @Test
    fun aLongestReplyReachedIsSaidAndNothingOfItRuns() {
        val config = serve({ s, _ -> s.say(head + chunk("""{"content": "第一"}""") + chunk("{}", "\"length\"") + "data: [DONE]\n\n") })
        assertEquals(Plan.Cut("第一"), Planner(ModelClient(config)).plan("x", emptyList(), ""))
    }

    @Test
    fun stoppedWhileItWrites() {
        val config = serve({ s, _ ->
            s.say(head + chunk("""{"content": "说到"}"""))
            Thread.sleep(20_000)
        })
        val stop = Stop()
        val began = System.nanoTime()
        assertFailsWith<Stopped> {
            ModelClient(config, HttpModelTransport(stop = stop)).chat(listOf(ChatMessage.User("x"))) { thread { Thread.sleep(100); stop.stop() } }
        }
        assertTrue(System.nanoTime() - began < 5_000_000_000, "not after the service ended")
        // Stopped before it began, nothing is sent.
        assertFailsWith<Stopped> { ModelClient(config, HttpModelTransport(stop = stop)).chat(listOf(ChatMessage.User("y"))) }
        assertEquals(1, bodies.size)
        assertFailsWith<Stopped> { Planner(ModelClient(config) { _, _, _ -> error("asked") }).plan("x", emptyList(), "", stop = stop) }
    }

    @Test
    fun piecesThatDoNotSayWhichCallTheyAreOf() {
        val r = ReplyStream {}
        fun piece(call: String) = r.line("data: {\"choices\": [{\"delta\": {\"tool_calls\": [$call]}}]}")
        piece("""{"id": "a", "function": {"name": "x", "arguments": "{\"n\""}}""")
        piece("""{"function": {"arguments": ": 1}"}}""")
        piece("""{"id": "b", "function": {"name": "y", "arguments": {"n": 2}}}""")
        r.line("data: [DONE]")
        val reply = r.end()
        assertEquals(listOf("""x {"n":1}""", """y {"n":2}"""), reply.calls.map { "${it.name} ${it.arguments}" })
        assertNull(reply.text)
        assertEquals(JsonObject(emptyMap()), ReplyStream.whole("""{"choices": [{"message": {"tool_calls": [{"id": "c", "function": {"name": "z"}}]}}]}""").calls.single().arguments)
    }
}
