package org.geocrew.core.sync

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class LiveSocketTest {
    // A server of one connection: answers the upgrade with [status], then runs [then] on the socket's streams.
    private fun server(status: Int = 101, then: (InputStream, java.io.OutputStream) -> Unit = { _, _ -> }): Pair<String, Thread> {
        val listening = ServerSocket(0)
        val t = thread {
            listening.use { l ->
                l.accept().use { s ->
                    val input = s.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                    val key = head.lines().first { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(':').trim()
                    check("Authorization: Bearer t1" in head) { "no token" }
                    val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
                    val out = s.getOutputStream()
                    if (status == 101) {
                        out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                        out.flush()
                        then(input, out)
                    } else {
                        out.write("HTTP/1.1 $status Unauthorized\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        out.flush()
                    }
                }
            }
        }
        return "http://127.0.0.1:${listening.localPort}" to t
    }

    private fun frame(op: Int, payload: ByteArray, fin: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0) or op)
        if (payload.size < 126) {
            out.write(payload.size)
        } else {
            out.write(126)
            out.write(payload.size shr 8)
            out.write(payload.size and 0xff)
        }
        out.write(payload)
        return out.toByteArray()
    }

    // A frame from the client, unmasked: its opcode and payload.
    private fun clientFrame(input: InputStream): Pair<Int, ByteArray> {
        val op = input.read() and 0x0f
        val second = input.read()
        assertTrue(second and 0x80 != 0, "a client frame is masked")
        val length = second and 0x7f
        val mask = ByteArray(4) { input.read().toByte() }
        return op to ByteArray(length) { (input.read() xor mask[it % 4].toInt()).toByte() }
    }

    @Test
    fun messagesComeInWholePingsAreAnsweredAndTheCloseCodeIsKept() {
        var pong: Pair<Int, ByteArray>? = null
        var sent: Pair<Int, ByteArray>? = null
        val long = "x".repeat(300)
        val (base, t) = server { input, out ->
            out.write(frame(1, """{"type":"hello","member":"m1"}""".toByteArray()))
            out.write(frame(9, "hi".toByteArray()))
            out.flush()
            pong = clientFrame(input)
            // One message in two frames, the second long enough for a 16-bit length.
            out.write(frame(1, """{"type":"changes","x":"""".toByteArray(), fin = false))
            out.write(frame(0, "$long\"}".toByteArray()))
            out.flush()
            sent = clientFrame(input)
            out.write(frame(8, byteArrayOf(0x11, 0x31))) // 4401
            out.flush()
            clientFrame(input)
        }
        LiveSocket.open(base, "w1", "t1").use { s ->
            assertEquals("m1", Json.parseToJsonElement(s.receive()!!).jsonObject.getValue("member").jsonPrimitive.content)
            val changes = Json.parseToJsonElement(s.receive()!!).jsonObject
            assertEquals(long, changes.getValue("x").jsonPrimitive.content)
            s.send("""{"type":"ping"}""")
            assertNull(s.receive())
            assertEquals(4401, s.closeCode)
        }
        t.join(5000)
        assertEquals(10, pong!!.first)
        assertEquals("hi", String(pong!!.second))
        assertEquals("""{"type":"ping"}""", String(sent!!.second))
    }

    @Test
    fun aLengthWithItsTopBitSetIsABrokenChannelNotACrash() {
        // 0x81 text, 127: an 8-byte length follows, here 0xFF... (negative as a Long).
        val frame = byteArrayOf(0x81.toByte(), 127) + ByteArray(8) { 0xFF.toByte() }
        val socket = LiveSocket(null, frame.inputStream(), ByteArrayOutputStream())
        assertFailsWith<java.io.IOException> { socket.receive() }
        // 2^31 as the length: positive, but past Int; refused as too large too.
        val big = byteArrayOf(0x81.toByte(), 127, 0, 0, 0, 0, 0x80.toByte(), 0, 0, 0)
        assertFailsWith<java.io.IOException> { LiveSocket(null, big.inputStream(), ByteArrayOutputStream()).receive() }
    }

    @Test
    fun aRefusedUpgradeSaysItsStatus() {
        val (base, t) = server(status = 401)
        assertEquals(401, assertFailsWith<LiveRefused> { LiveSocket.open(base, "w1", "t1") }.status)
        t.join(5000)
    }

    // Against a real server (GEOCREW_TEST_SERVER): hello first, then a reminder once a layer is made.
    @Test
    fun theRealServerSaysHelloAndChanges() {
        val base = System.getenv("GEOCREW_TEST_SERVER")?.takeIf { it.isNotBlank() } ?: return
        val client = SyncClient(HttpTransport(base))
        val leader = client.create("实时联调", "组长", "JVM")
        LiveSocket.open(base, leader.workspace, leader.token).use { s ->
            val hello = Json.parseToJsonElement(s.receive()!!).jsonObject
            assertEquals("hello", hello.getValue("type").jsonPrimitive.content)
            assertEquals(leader.member, hello.getValue("member").jsonPrimitive.content)
            client.createLayer(leader.workspace, leader.token, LayerSpec(java.util.UUID.randomUUID().toString(), "野外点", "Point", "EPSG:4490", emptyList()))
            val next = Json.parseToJsonElement(s.receive()!!).jsonObject
            assertEquals("changes", next.getValue("type").jsonPrimitive.content)
        }
        assertEquals(401, assertFailsWith<LiveRefused> { LiveSocket.open(base, leader.workspace, "wrong") }.status)
    }
}
