package org.geocrew.core.project.gnss

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocketFactory

/** Where corrections come from: a caster's [host] and [port], one of its streams ([mount]), and who asks; [tls] for one that speaks it. The password is no part of what is shown or logged. */
data class NtripAccount(val host: String, val port: Int, val mount: String, val user: String, val password: String, val tls: Boolean = false) {
    override fun toString() = "$host:$port/$mount"

    companion object {
        const val PORT = 2101

        /** [typed] as a host: people paste an address with http:// before it and a port or path behind. Null when it is none. */
        fun host(typed: String): Pair<String, Int?>? {
            val bare = typed.trim().substringAfter("://").substringBefore('/').substringAfterLast('@')
            val host = bare.substringBefore(':').trim()
            val port = bare.substringAfter(':', "").trim()
            if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it in ".-_" }) return null
            if (port.isNotEmpty() && port.toIntOrNull() !in 1..65535) return null
            return host to port.toIntOrNull()
        }
    }
}

/** A stream a caster offers: its name, the place it is from in words, its format, and whether the caster wants to know where the receiver is ([asksPlace], for a base made up near it). */
data class NtripStream(val mount: String, val place: String, val format: String, val systems: String, val latitude: Double?, val longitude: Double?, val asksPlace: Boolean)

/**
 * A client of NTRIP, by which correction data come over the internet: version
 * 2, and version 1 of casters that know no other. Blocking; [close] from
 * another thread ends it.
 */
class Ntrip(private val account: NtripAccount, private val connect: (NtripAccount) -> Socket = ::socketOf) : Closeable {
    /** Why nothing comes, each with one thing to do about it. */
    enum class Why {
        /** The host cannot be reached, or does not answer. */
        NO_ANSWER,

        /** The user or the password is not right. */
        REFUSED,

        /** The caster has no such stream. */
        NO_STREAM,

        /** What answers is no caster. */
        NOT_A_CASTER,

        /** The caster said something else than yes: often that the account is in use, or run out. */
        TURNED_DOWN,
    }

    class Failed(val why: Why, message: String) : IOException(message)

    @Volatile private var socket: Socket? = null
    @Volatile private var closed = false

    /** What the caster offers. */
    fun streams(): List<NtripStream> {
        val (_, body) = ask("")
        val out = ArrayList<NtripStream>()
        val lines = Lines(body)
        while (true) {
            val line = lines.next() ?: break
            if (line.startsWith("ENDSOURCETABLE")) break
            val f = line.split(';')
            if (f[0] != "STR" || f.size < 5 || f[1].isBlank() || out.size >= MOST_STREAMS) continue
            out += NtripStream(f[1], f[2], f[3], f.getOrNull(6).orEmpty(), f.getOrNull(9)?.toDoubleOrNull(), f.getOrNull(10)?.toDoubleOrNull(), f.getOrNull(11)?.trim() == "1")
        }
        return out
    }

    /**
     * Has the corrections of the account's stream given to [onData] as they come, until the caster ends or [close]. The
     * place [gga] gives is told the caster at first and then every [everyMs]; nothing while it is null.
     */
    fun run(everyMs: Long = 10_000, gga: () -> String?, onData: (ByteArray, Int) -> Unit) {
        val (s, body) = ask(account.mount)
        val buffer = ByteArray(4096)
        var told = 0L
        // Nothing for a second is common; the place goes on being told in between.
        s.soTimeout = 1_000
        var silent = 0L
        while (!closed) {
            val now = System.nanoTime() / 1_000_000
            if (told == 0L || now - told >= everyMs) gga()?.let {
                s.getOutputStream().apply { write((it.trim() + "\r\n").toByteArray(Charsets.US_ASCII)); flush() }
                told = now
            }
            val n = try {
                body.read(buffer)
            } catch (e: SocketTimeoutException) {
                silent++
                // A line that is dead says nothing either: the caller connects anew.
                if (silent >= SILENCE_S) throw Failed(Why.NO_ANSWER, "nothing came for $SILENCE_S s")
                continue
            }
            if (n < 0) break
            silent = 0
            if (n > 0) onData(buffer, n)
        }
    }

    override fun close() {
        closed = true
        runCatching { socket?.close() }
    }

    // Asks for [mount], or for what there is when it is empty; the stream of what comes after the caster's yes.
    private fun ask(mount: String): Pair<Socket, InputStream> = try {
        ask(mount, two = true)
    } catch (e: Failed) {
        // An old caster hangs up at words it does not know.
        if (e.why != Why.NOT_A_CASTER || closed) throw e
        ask(mount, two = false)
    }

    private fun ask(mount: String, two: Boolean): Pair<Socket, InputStream> {
        runCatching { socket?.close() }
        val s = try {
            connect(account)
        } catch (e: IOException) {
            throw Failed(Why.NO_ANSWER, "cannot reach the caster")
        }
        socket = s
        if (closed) {
            s.close()
            throw Failed(Why.NO_ANSWER, "stopped")
        }
        try {
            s.soTimeout = 15_000
            val who = if (account.user.isEmpty()) "" else "Authorization: Basic " + Base64.getEncoder().encodeToString("${account.user}:${account.password}".toByteArray()) + "\r\n"
            val name = mount.trim().trimStart('/').map { if (it.isLetterOrDigit() && it.code < 128 || it in "-_.~") "$it" else it.toString().toByteArray().joinToString("") { b -> "%%%02X".format(b) } }.joinToString("")
            val request = if (two) {
                "GET /$name HTTP/1.1\r\nHost: ${account.host}:${account.port}\r\nNtrip-Version: Ntrip/2.0\r\nUser-Agent: NTRIP GeoCrew/1.0\r\n${who}Connection: close\r\n\r\n"
            } else {
                "GET /$name HTTP/1.0\r\nUser-Agent: NTRIP GeoCrew/1.0\r\n$who\r\n"
            }
            s.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
            val lines = Lines(s.getInputStream())
            val first = lines.next()?.trim() ?: throw Failed(Why.NOT_A_CASTER, "it hung up")
            val code = Regex("""^(ICY|HTTP/\d\.\d|SOURCETABLE)\s+(\d{3})""").find(first)?.groupValues
            // Version 1 says yes in a line of its own, with the data right behind; some casters put an empty line or a few words between.
            val headers = HashMap<String, String>()
            if (code != null && (code[1].startsWith("HTTP") || code[1] == "SOURCETABLE")) {
                while (true) {
                    val line = lines.next() ?: break
                    if (line.isEmpty()) break
                    if (headers.size < 100) headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
                }
            }
            when {
                code == null -> throw Failed(if (first.startsWith("ERROR", ignoreCase = true)) if ("password" in first.lowercase() || "auth" in first.lowercase()) Why.REFUSED else Why.TURNED_DOWN else Why.NOT_A_CASTER, "it is no caster")
                code[2] == "401" || code[2] == "403" -> throw Failed(Why.REFUSED, "the account was refused")
                code[2] == "404" -> throw Failed(if (mount.isEmpty()) Why.NOT_A_CASTER else Why.NO_STREAM, "there is no such stream")
                code[2] == "400" || code[2] == "505" || code[2] == "501" -> throw Failed(Why.NOT_A_CASTER, "it does not know the words")
                code[2] != "200" -> throw Failed(Why.TURNED_DOWN, "it answered ${code[2]}")
            }
            val table = code!![1] == "SOURCETABLE" || headers["content-type"]?.lowercase()?.startsWith("gnss/sourcetable") == true
            // Asked for a stream it has not, version 1 gives the list of those it has.
            if (mount.isNotEmpty() && table) throw Failed(Why.NO_STREAM, "there is no such stream")
            if (mount.isNotEmpty() && headers["content-type"]?.lowercase()?.startsWith("text/html") == true) throw Failed(Why.NOT_A_CASTER, "a web page answered")
            if (mount.isEmpty() && !table && headers["content-type"]?.lowercase()?.startsWith("text/plain") != true) throw Failed(Why.NOT_A_CASTER, "it lists no streams")
            return s to if (headers["transfer-encoding"]?.lowercase() == "chunked") Chunks(lines.rest) else lines.rest
        } catch (e: Failed) {
            s.close()
            throw e
        } catch (e: IOException) {
            s.close()
            throw Failed(Why.NO_ANSWER, "it broke off")
        }
    }

    /** Lines of an answer, each with an end to its length; [rest] is what follows them. */
    private class Lines(val rest: InputStream) {
        fun next(): String? {
            val line = StringBuilder()
            var any = false
            while (true) {
                val c = rest.read()
                if (c < 0) return if (any) line.toString() else null
                any = true
                if (c == 10) return line.toString().trimEnd('\r')
                if (line.length < LONGEST_LINE) line.append(c.toChar()) else throw Failed(Why.NOT_A_CASTER, "a line without end")
            }
        }
    }

    /** The data in an answer that comes in chunks, each after its length. */
    private class Chunks(private val source: InputStream) : InputStream() {
        // How much of the chunk is left; -1 before the first and after each; and the length being read, as a wait may cut it in two.
        private var left = -1L
        private var ended = false
        private val length = StringBuilder()

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (left <= 0 && !ended) {
                val c = source.read()
                if (c < 0) return -1
                if (c != 10) {
                    if (length.length > 100) throw IOException("a chunk says no length")
                    length.append(c.toChar())
                    continue
                }
                val line = length.toString().trim()
                length.setLength(0)
                // The end of the chunk before.
                if (line.isEmpty()) continue
                left = line.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw IOException("a chunk says no length")
                if (left == 0L) ended = true
            }
            if (ended) return -1
            val n = source.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }

    companion object {
        private const val SILENCE_S = 60
        private const val MOST_STREAMS = 5_000
        private const val LONGEST_LINE = 4_000

        private fun socketOf(a: NtripAccount): Socket {
            val plain = Socket()
            plain.connect(InetSocketAddress(a.host, a.port), 15_000)
            if (!a.tls) return plain
            // Its certificate has to be good, and for this host.
            return ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, a.host, a.port, true) as javax.net.ssl.SSLSocket).apply {
                soTimeout = 15_000
                sslParameters = SSLParameters().also { p -> p.cipherSuites = sslParameters.cipherSuites; p.protocols = sslParameters.protocols; p.endpointIdentificationAlgorithm = "HTTPS" }
                startHandshake()
            }
        }
    }
}
