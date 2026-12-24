package org.geocrew.android

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/** What map services are asked other than tiles. Never through MapLibre's client, nor logged: an address may have a key in it. */
object OnlineMaps {
    /** How long an answer may be, in bytes: a big service's list of layers runs to a few million. */
    const val MAX_BYTES = 32L * 1024 * 1024

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
    }

    /** The answer at [url], blocking; an [IOException] without one, or with one longer than [MAX_BYTES]. */
    fun fetch(url: String): MapSourceActions.Fetched {
        // An address OkHttp makes nothing of is an answer that did not come, not a crash.
        val request = try {
            Request.Builder().url(url).build()
        } catch (e: IllegalArgumentException) {
            throw IOException("not an address")
        }
        return client.newCall(request).execute().use { response ->
            val body = response.body ?: throw IOException("no answer")
            val source = body.source()
            if (source.request(MAX_BYTES + 1)) throw IOException("the answer is too long")
            MapSourceActions.Fetched(response.code, body.string())
        }
    }
}
