package org.geocrew.core.ai

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One request with bytes in it, such as a sound: an HTTP connection, or a fake in tests. */
fun interface BytesTransport {
    fun post(url: String, headers: Map<String, String>, body: ByteArray): Pair<Int, String>
}

/** As [BytesTransport], over HTTP(S), with the system's certificate authorities. */
class HttpBytesTransport(private val timeoutMs: Int = 60_000, private val stop: Stop = Stop()) : BytesTransport {
    override fun post(url: String, headers: Map<String, String>, body: ByteArray): Pair<Int, String> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            return stop.during(close = c::disconnect) {
                c.requestMethod = "POST"
                c.connectTimeout = minOf(timeoutMs, 30_000)
                c.readTimeout = timeoutMs
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
                c.outputStream.use { it.write(body) }
                val status = c.responseCode
                status to (if (status in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            }
        } finally {
            c.disconnect()
        }
    }
}

/**
 * Speech to words by the user's own model service (ADR 0011): the audio/transcriptions request that services compatible
 * with OpenAI's take, a form with the sound as a file. For phones that have no recogniser of their own, or a poor one.
 */
class Transcriber(private val baseUrl: String, private val key: String, private val model: String, private val transport: BytesTransport = HttpBytesTransport()) {
    /** What is said in [sound], a file called [name] of [type]; [language] as "zh" helps with short words, and so do [words] that are likely in it. Empty when nothing is. */
    fun words(sound: ByteArray, name: String, type: String, language: String? = null, words: List<String> = emptyList()): String {
        val mark = "geocrew-" + UUID.randomUUID()
        val body = ByteArrayOutputStream()
        fun write(s: String) = body.write(s.toByteArray())
        fun part(key: String, value: String) = write("--$mark\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n")
        part("model", model)
        part("response_format", "json")
        language?.let { part("language", it) }
        if (words.isNotEmpty()) part("prompt", words.joinToString("，").take(MOST_HINT))
        write("--$mark\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: $type\r\n\r\n")
        body.write(sound)
        write("\r\n--$mark--\r\n")
        val (status, text) = transport.post(baseUrl.trimEnd('/') + "/audio/transcriptions", mapOf("Authorization" to "Bearer $key", "Content-Type" to "multipart/form-data; boundary=$mark"), body.toByteArray())
        if (status !in 200..299) throw ModelError(status, "the service refused the sound")
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        // A few services give the words alone, whatever format was asked for.
        return ((o?.get("text") as? JsonPrimitive)?.contentOrNull ?: text.takeIf { o == null && !it.trimStart().startsWith("<") } ?: throw IOException("the service answered without words")).trim()
    }

    private companion object {
        const val MOST_HINT = 400
    }
}
