package org.geocrew.core.sync

import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A read-only token for QGIS and other desktop GIS, without the token itself (protocol v1 17.1). */
data class DesktopToken(val id: String, val name: String, val member: String, val made: Instant?, val used: Instant?)

/** The tokens, and the layers none of them reads because the server cannot convert their coordinates. */
data class DesktopTokens(val tokens: List<DesktopToken>, val unread: List<String>)

/** What a token reads of a team's layers, by their ids: all of them, only what the member collected, or nothing (protocol v1 17.3). */
data class DesktopReach(val may: Boolean, val own: List<String>, val none: List<String>) {
    companion object {
        /** What the member may take away for good (protocol v1 4.9) is what a token of theirs reads. */
        fun of(access: MyAccess): DesktopReach {
            if (access.leader) return DesktopReach(true, emptyList(), emptyList())
            val kept = access.layers.keys.groupBy { layer ->
                when (access.level(Workspace.KEEP_ROWS, layer)) {
                    Level.NONE -> Level.NONE
                    Level.ALL -> access.level(Workspace.VIEW_ROWS, layer)
                    else -> Level.OWN
                }
            }
            return DesktopReach(access.level(Workspace.EXPORT_DATA) != Level.NONE, kept[Level.OWN].orEmpty(), kept[Level.NONE].orEmpty())
        }
    }
}

/** The calls of protocol v1 section 17.1. */
class DesktopAccessClient(private val transport: Transport) {
    fun list(workspace: String, token: String): DesktopTokens {
        val o = transport.ask("GET", path(workspace), token, null) as? JsonObject ?: throw IOException("the server's answer is not a JSON object")
        return DesktopTokens(
            (o["tokens"] as? JsonArray ?: throw IOException("the server's answer has no tokens")).filterIsInstance<JsonObject>().map(::tokenOf),
            (o["unread"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        )
    }

    /** A new token called [name], with the token itself, which the server gives this once. */
    fun create(workspace: String, token: String, name: String): Pair<DesktopToken, String> {
        val o = transport.ask("POST", path(workspace), token, buildJsonObject { put("name", name) }) as? JsonObject
        val made = o?.text("token") ?: throw IOException("the server's answer has no token")
        return tokenOf(o) to made
    }

    /** Ends a token at once. */
    fun revoke(workspace: String, token: String, id: String) {
        transport.ask("DELETE", path(workspace) + "/" + segment(id), token, null)
    }

    private fun path(workspace: String) = "/api/v1/workspaces/${segment(workspace)}/ogc-tokens"

    companion object {
        /** The address a desktop GIS is given for the teams of the server at [server]. */
        fun address(server: String) = server.trimEnd('/') + "/ogc"
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

private fun JsonObject.time(key: String): Instant? = text(key)?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

private fun tokenOf(o: JsonObject) = DesktopToken(o.text("id").orEmpty(), o.text("name").orEmpty(), o.text("member").orEmpty(), o.time("created_at"), o.time("last_used_at"))
