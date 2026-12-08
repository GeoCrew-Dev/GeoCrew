package org.geocrew.core.sync

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/** The server would not open the realtime channel: HTTP [status] (401 for a token it does not take). */
class LiveRefused(val status: Int) : IOException("the server refused the realtime channel: $status")

/**
 * The realtime channel (protocol v1 section 10) as a WebSocket (RFC 6455),
 * on the JDK's own sockets: no library, as [HttpTransport]. Text messages
 * only; pings are answered here. [receive] blocks; [send] may be called from
 * another thread.
 */
class LiveSocket internal constructor(private val socket: Socket?, input: InputStream, private val output: OutputStream) : Closeable {
    private val input = if (input is BufferedInputStream) input else BufferedInputStream(input)
    private val random = SecureRandom()

    /** The close code the server gave, once it closed: 4401 means this device or member is no longer in (10.1). */
    @Volatile
    var closeCode: Int? = null
        private set

    /** The next text message, or null once the channel closed ([closeCode] says how). Pings are answered on the way. */
    fun receive(): String? {
        val message = ByteArrayOutputStream()
        var text = false
        while (true) {
            val first = input.read()
            if (first < 0) return null
            val fin = first and 0x80 != 0
            val op = first and 0x0f
            val second = read()
            val masked = second and 0x80 != 0
            var length = (second and 0x7f).toLong()
            if (length == 126L) length = ((read() shl 8) or read()).toLong()
            if (length == 127L) length = (0 until 8).fold(0L) { n, _ -> (n shl 8) or read().toLong() }
            // A 64-bit length must have its top bit clear (RFC 6455 5.2); one that is set reads as negative here.
            if (length < 0 || length > MAX_MESSAGE) throw IOException("a message of $length bytes")
            val mask = if (masked) ByteArray(4) { read().toByte() } else null
            val payload = ByteArray(length.toInt())
            readFully(payload)
            mask?.let { m -> for (i in payload.indices) payload[i] = (payload[i].toInt() xor m[i % 4].toInt()).toByte() }
            when (op) {
                OP_TEXT, OP_CONTINUATION -> {
                    if (op == OP_TEXT) {
                        text = true
                        message.reset()
                    }
                    if (!text) continue // the rest of a binary message
                    message.write(payload)
                    if (message.size() > MAX_MESSAGE) throw IOException("a message over $MAX_MESSAGE bytes")
                    if (fin && text) return message.toString(Charsets.UTF_8.name())
                }
                OP_BINARY -> {
                    // None in the protocol: skipped, with its continuations.
                    text = false
                    message.reset()
                }
                OP_PING -> frame(OP_PONG, payload)
                OP_PONG -> {}
                OP_CLOSE -> {
                    closeCode = if (payload.size >= 2) ((payload[0].toInt() and 0xff) shl 8) or (payload[1].toInt() and 0xff) else 1005
                    runCatching { frame(OP_CLOSE, payload.copyOf(minOf(payload.size, 2))) }
                    return null
                }
            }
        }
    }

    /** Sends [text] as one message. */
    fun send(text: String) = frame(OP_TEXT, text.toByteArray(Charsets.UTF_8))

    // One frame from the client, masked as the RFC asks.
    @Synchronized
    private fun frame(op: Int, payload: ByteArray) {
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write(0x80 or op)
        when {
            payload.size < 126 -> out.write(0x80 or payload.size)
            payload.size <= 0xffff -> {
                out.write(0x80 or 126)
                out.write(payload.size shr 8)
                out.write(payload.size and 0xff)
            }
            else -> {
                out.write(0x80 or 127)
                for (shift in 56 downTo 0 step 8) out.write(((payload.size.toLong() shr shift) and 0xff).toInt())
            }
        }
        val mask = ByteArray(4).also(random::nextBytes)
        out.write(mask)
        for (i in payload.indices) out.write(payload[i].toInt() xor mask[i % 4].toInt())
        output.write(out.toByteArray())
        output.flush()
    }

    private fun read(): Int = input.read().also { if (it < 0) throw EOFException("the channel ended mid-frame") }

    private fun readFully(into: ByteArray) {
        var at = 0
        while (at < into.size) {
            val n = input.read(into, at, into.size - at)
            if (n < 0) throw EOFException("the channel ended mid-frame")
            at += n
        }
    }

    /** Closes the channel; a [receive] waiting on it ends. */
    override fun close() {
        runCatching { frame(OP_CLOSE, byteArrayOf(0x03, 0xe8.toByte())) } // 1000, normal
        runCatching { socket?.close() }
        runCatching { input.close() }
    }

    companion object {
        private const val OP_CONTINUATION = 0
        private const val OP_TEXT = 1
        private const val OP_BINARY = 2
        private const val OP_CLOSE = 8
        private const val OP_PING = 9
        private const val OP_PONG = 10
        private const val MAX_MESSAGE = 1L shl 20
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /** The close code for a device revoked or a member removed (10.1): not to reconnect. */
        const val GONE = 4401

        /** Reads give up after this long without a byte: the server pings every 30 seconds (10.1). */
        const val SILENCE_MS = 75_000

        /**
         * Opens the realtime channel of [workspace] on the server at [base] with
         * [token]; with [pin], over https, taking only that key (ADR 0014), as
         * [HttpTransport] does. A server that will not upgrade is [LiveRefused].
         */
        fun open(base: String, workspace: String, token: String, pin: String? = null, timeoutMs: Int = 15_000): LiveSocket {
            val uri = URI(base.trimEnd('/') + "/api/v1/workspaces/" + java.net.URLEncoder.encode(workspace, "UTF-8").replace("+", "%20") + "/ws")
            val secure = uri.scheme.equals("https", ignoreCase = true)
            require(secure || pin == null) { "a pinned key needs https" }
            val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
            val raw = Socket()
            try {
                raw.connect(InetSocketAddress(uri.host, port), timeoutMs)
                raw.soTimeout = timeoutMs
                val socket = if (secure) {
                    val context = pin?.let(Pins::pinned) ?: SSLContext.getDefault()
                    (context.socketFactory.createSocket(raw, uri.host, port, true) as SSLSocket).apply {
                        // Without a pin the name must match, as for any https; with one the key alone counts.
                        if (pin == null) sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                        startHandshake()
                    }
                } else {
                    raw
                }
                val key = Base64.getEncoder().encodeToString(ByteArray(16).also(SecureRandom()::nextBytes))
                val host = if (uri.port > 0) "${uri.host}:${uri.port}" else uri.host
                val request = "GET ${uri.rawPath} HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\nAuthorization: Bearer $token\r\n\r\n"
                val output = socket.getOutputStream()
                output.write(request.toByteArray(Charsets.US_ASCII))
                output.flush()
                val input = BufferedInputStream(socket.getInputStream())
                val status = line(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("not an HTTP answer")
                val headers = generateSequence { line(input).takeIf { it.isNotEmpty() } }
                    .mapNotNull { h -> h.indexOf(':').takeIf { it > 0 }?.let { h.substring(0, it).trim().lowercase() to h.substring(it + 1).trim() } }.toMap()
                if (status != 101) throw LiveRefused(status)
                val expected = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(Charsets.US_ASCII)))
                if (headers["sec-websocket-accept"] != expected) throw IOException("the server's upgrade answer does not match")
                socket.soTimeout = SILENCE_MS
                return LiveSocket(socket, input, output)
            } catch (e: Exception) {
                runCatching { raw.close() }
                throw e
            }
        }

        // One line of the HTTP head, without its CRLF.
        private fun line(input: InputStream): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) throw EOFException("the answer ended")
                if (b == '\n'.code) break
                if (b != '\r'.code) out.write(b)
                if (out.size() > 8192) throw IOException("an answer line too long")
            }
            return out.toString(Charsets.ISO_8859_1.name())
        }
    }
}
