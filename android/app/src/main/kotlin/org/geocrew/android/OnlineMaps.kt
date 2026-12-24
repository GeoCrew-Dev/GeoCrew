package org.geocrew.android

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** How map services are asked for other than tiles; a test puts its own answers here. */
interface MapNet {
    /** Asks [url] and hands [read] the answer's code and body as it comes, blocking; an [IOException] when none comes or it is too long. */
    fun <T> get(url: String, read: (code: Int, body: InputStream) -> T): T

    /** Ends what is being asked, if anything: [get] then fails. */
    fun stop() = Unit
}

/** Asks map services over the internet. Never through MapLibre's client, nor logged: an address may have a key in it. */
class OnlineMaps : MapNet {
    private val client by lazy {
        // A big service's list of layers may take minutes on a weak signal; the user can stop it.
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(5, TimeUnit.MINUTES).build()
    }

    @Volatile private var asking: Call? = null

    override fun <T> get(url: String, read: (code: Int, body: InputStream) -> T): T {
        // An address OkHttp makes nothing of is an answer that did not come, not a crash.
        val request = try {
            Request.Builder().url(url).build()
        } catch (e: IllegalArgumentException) {
            throw IOException("not an address")
        }
        val call = client.newCall(request)
        asking = call
        try {
            return call.execute().use { response -> read(response.code, Limited(response.body?.byteStream() ?: throw IOException("no answer"), MAX_BYTES)) }
        } finally {
            asking = null
        }
    }

    override fun stop() {
        asking?.cancel()
    }

    /** A stream that ends with an error past [left] bytes. */
    internal class Limited(from: InputStream, private var left: Long) : FilterInputStream(from) {
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }

        private fun count(n: Int) {
            left -= n
            if (left < 0) throw IOException("the answer is too long")
        }
    }

    private companion object {
        /** How long an answer may be: the biggest services' lists of layers run to some tens of megabytes. */
        const val MAX_BYTES = 100L * 1024 * 1024
    }
}
