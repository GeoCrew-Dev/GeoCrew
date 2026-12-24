package org.geocrew.core.sync

import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A device signed in as this phone's member (protocol v1 10.2), since [at];
 * [via] a transfer code or a browser's login, null when the server only says
 * that it is there.
 */
data class NewDevice(val id: String, val name: String, val at: Instant, val via: String? = null) {
    companion object {
        const val TRANSFER_CODE = "transfer_code"
        const val WEB_LOGIN = "web_login"

        /** The device message [m] of the realtime channel tells of: one just added, or, in a hello, the last there is besides this one. */
        fun of(m: JsonObject): NewDevice? {
            val d = when (m.text("type")) {
                "device_added" -> m["device"]
                "hello" -> m["last_device"]
                else -> null
            } as? JsonObject ?: return null
            return NewDevice(d.text("id") ?: return null, d.text("device").orEmpty(), time(d.text("created_at")) ?: return null, m.text("via"))
        }

        /** Whether [m] is a hello of a server that says which device came last; an older one does not. */
        fun toldIn(m: JsonObject): Boolean = m.text("type") == "hello" && "last_device" in m

        private fun time(s: String?): Instant? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    }
}

/** A code that signs whoever has it in as this phone's member was made (protocol v1 5.3), by member [by], good until [until]. */
data class NewCode(val by: String, val until: Instant) {
    companion object {
        fun of(m: JsonObject): NewCode? {
            fun text(key: String) = (m[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
            if (text("type") != "transfer_code") return null
            return NewCode(text("by").orEmpty(), text("expires_at")?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() } ?: return null)
        }
    }
}
