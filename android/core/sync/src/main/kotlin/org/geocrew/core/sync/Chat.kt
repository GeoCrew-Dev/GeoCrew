package org.geocrew.core.sync

import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// Chat (protocol v1 section 11): channels, direct messages, messages with
// files, places and features, reactions and read positions.

/** The lobby every workspace has (11.1). */
const val LOBBY = "lobby"

/** The reactions a message may get (11.3). */
val REACTIONS = listOf("👍", "✅", "❓", "❤️")

/** The longest voice message, in milliseconds (11.3). */
const val MAX_VOICE_MS = 120_000L

/** The most text a message holds, in characters (11.3). */
const val MAX_MESSAGE_TEXT = 2000

/**
 * A channel as this member sees it (11.1). [member] is the other side of a
 * direct message; [viewRoles] and [sendRoles] are only told to those who
 * manage channels ([rolesKnown]), null there meaning everyone.
 */
data class Channel(
    val id: String,
    val kind: String,
    val name: String,
    val member: String,
    val canSend: Boolean,
    val lastSeq: Long,
    val readSeq: Long,
    val unread: Int,
    val version: Long,
    val viewRoles: List<String>? = null,
    val sendRoles: List<String>? = null,
    val rolesKnown: Boolean = false,
) {
    val isDirect get() = kind == "dm"
}

/** A file a message carries; a voice message is audio/mp4 with [durationMs]. */
data class MessageFile(val sha256: String, val type: String, val size: Long, val name: String, val thumb: String? = null, val durationMs: Long? = null) {
    val isVoice get() = type == "audio/mp4" && durationMs != null
}

/** The place or feature a message points at; [hidden] when this member cannot see the feature. */
data class MessageRef(val kind: String, val lon: Double? = null, val lat: Double? = null, val layer: String? = null, val row: String? = null, val hidden: Boolean = false) {
    companion object {
        fun place(lon: Double, lat: Double) = MessageRef("place", lon = lon, lat = lat)
        fun feature(layer: String, row: String) = MessageRef("feature", layer = layer, row = row)
    }
}

/** A message (11.3); a deleted one keeps only who and when. */
data class Message(
    val id: String,
    val seq: Long,
    val channel: String,
    val author: String,
    val at: Instant,
    val text: String = "",
    val mentions: List<String> = emptyList(),
    val files: List<MessageFile> = emptyList(),
    val ref: MessageRef? = null,
    val replyTo: String? = null,
    val editedAt: Instant? = null,
    val deleted: Boolean = false,
    val reactions: Map<String, List<String>> = emptyMap(),
    /** What makes it a call for help, a roll call or an outing (11.6). */
    val call: TeamCall? = null,
)

/** What a member sends; [id] is made on the phone so a resend after no signal is the same message. */
data class OutgoingMessage(
    val id: String,
    val text: String = "",
    val mentions: List<String> = emptyList(),
    val files: List<MessageFile> = emptyList(),
    val ref: MessageRef? = null,
    val replyTo: String? = null,
)

/** A page of messages, oldest first; [more] when that way has more. */
data class MessagePage(val messages: List<Message>, val more: Boolean)

/** What the realtime channel says of chat (11.7); null for any other message. */
sealed interface ChatEvent {
    data class New(val message: Message) : ChatEvent
    data class Changed(val message: Message) : ChatEvent
    data object ChannelsChanged : ChatEvent

    companion object {
        fun of(o: JsonObject): ChatEvent? = when ((o["type"] as? JsonPrimitive)?.contentOrNull) {
            "message" -> (o["message"] as? JsonObject)?.let { New(messageOf(it)) }
            "message_changed" -> (o["message"] as? JsonObject)?.let { Changed(messageOf(it)) }
            "channels_changed" -> ChannelsChanged
            else -> null
        }
    }
}

/** The chat calls of protocol v1 section 11. */
class ChatClient(private val transport: Transport) {
    private fun ws(workspace: String) = "/api/v1/workspaces/${segment(workspace)}"

    /** The channels and direct messages this member sees, the lobby first (11.1). */
    fun channels(workspace: String, token: String): List<Channel> {
        val a = request("GET", ws(workspace) + "/channels", token, null) as? JsonArray ?: throw IOException("the channel list is not a JSON array")
        return a.mapNotNull { it as? JsonObject }.map(::channelOf)
    }

    /** Makes a channel (manage_channels); null lists for everyone, an empty [sendRoles] for the leader alone. */
    fun createChannel(workspace: String, token: String, id: String, name: String, viewRoles: List<String>? = null, sendRoles: List<String>? = null): Channel =
        channelOf(call("POST", ws(workspace) + "/channels", token, buildJsonObject {
            put("id", id)
            put("name", name)
            put("view_roles", roles(viewRoles))
            put("send_roles", roles(sendRoles))
        }))

    /** Renames a channel from [baseVersion]; a stale version is a [ServerError] stale with the channel in its body. */
    fun renameChannel(workspace: String, token: String, id: String, name: String, baseVersion: Long): Channel =
        channelOf(call("PATCH", ws(workspace) + "/channels/${segment(id)}", token, buildJsonObject {
            put("name", name)
            put("base_version", baseVersion)
        }))

    fun deleteChannel(workspace: String, token: String, id: String) {
        request("DELETE", ws(workspace) + "/channels/${segment(id)}", token, null)
    }

    /** This member's direct messages with [member], made the first time (11.2). */
    fun directMessages(workspace: String, token: String, member: String): Channel =
        channelOf(call("POST", ws(workspace) + "/dms", token, buildJsonObject { put("member", member) }))

    /** A page of [channel]: the newest, the one before [before], or what came after [after] (11.3). */
    fun messages(workspace: String, token: String, channel: String, before: Long? = null, after: Long? = null, limit: Int = 50): MessagePage {
        val q = buildList {
            before?.let { add("before=$it") }
            after?.let { add("after=$it") }
            add("limit=$limit")
        }.joinToString("&")
        val o = call("GET", ws(workspace) + "/channels/${segment(channel)}/messages?$q", token, null)
        return MessagePage((o["messages"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map(::messageOf), (o["more"] as? JsonPrimitive)?.booleanOrNull == true)
    }

    /**
     * Sends [m] to [channel]; sending it again gives the message sent before.
     * A file not yet up is a [ServerError] not_uploaded naming it in the body's sha256.
     */
    fun send(workspace: String, token: String, channel: String, m: OutgoingMessage): Message =
        messageOf(call("POST", ws(workspace) + "/channels/${segment(channel)}/messages", token, buildJsonObject {
            put("id", m.id)
            if (m.text.isNotEmpty()) put("text", m.text)
            if (m.mentions.isNotEmpty()) putJsonArray("mentions") { m.mentions.forEach { add(JsonPrimitive(it)) } }
            if (m.files.isNotEmpty()) putJsonArray("files") { m.files.forEach { f -> addJsonObject { fileJson(f) } } }
            m.ref?.let { r -> putJsonObject("ref") { refJson(r) } }
            m.replyTo?.let { put("reply_to", it) }
        }))

    /** Changes the text of this member's own message, within five minutes (409 too_late after). */
    fun edit(workspace: String, token: String, channel: String, message: String, text: String): Message =
        messageOf(call("PATCH", ws(workspace) + "/channels/${segment(channel)}/messages/${segment(message)}", token, buildJsonObject { put("text", text) }))

    fun delete(workspace: String, token: String, channel: String, message: String) {
        request("DELETE", ws(workspace) + "/channels/${segment(channel)}/messages/${segment(message)}", token, null)
    }

    /** Adds ([on]) or takes back this member's [emoji] on a message. */
    fun react(workspace: String, token: String, channel: String, message: String, emoji: String, on: Boolean): Message =
        messageOf(call(if (on) "PUT" else "DELETE", ws(workspace) + "/channels/${segment(channel)}/messages/${segment(message)}/reactions/${segment(emoji)}", token, null))

    /** This member has read [channel] up to [seq]; it only moves forward (11.5). */
    fun markRead(workspace: String, token: String, channel: String, seq: Long) {
        request("PUT", ws(workspace) + "/channels/${segment(channel)}/read", token, buildJsonObject { put("seq", seq) })
    }

    private fun call(method: String, path: String, token: String?, body: JsonObject?): JsonObject =
        request(method, path, token, body) as? JsonObject ?: throw IOException("the server's answer to $method $path is not a JSON object")

    private fun request(method: String, path: String, token: String?, body: JsonObject?): JsonElement? = transport.ask(method, path, token, body)

    companion object {
        /** The channel a stale rename's refusal carries: the channel as it is now. */
        fun channelIn(error: ServerError): Channel? = (error.body?.get("channel") as? JsonObject)?.let(::channelOf)

        /** The file a not_uploaded refusal names. */
        fun missingFile(error: ServerError): String? = error.body?.text("sha256")
    }
}

private val json = Json { ignoreUnknownKeys = true }

/** Sends a request and reads the answer's JSON; one refused is a [ServerError] with the server's code. */
internal fun Transport.ask(method: String, path: String, token: String?, body: JsonObject?): JsonElement? {
    val reply = send(method, path, token, body?.toString())
    val parsed = runCatching { json.parseToJsonElement(reply.body) }.getOrNull()
    if (reply.status !in 200..299) {
        val o = parsed as? JsonObject
        throw ServerError(reply.status, o?.text("error") ?: "http_${reply.status}", o?.text("message") ?: reply.body.take(200), o)
    }
    return parsed
}

internal fun segment(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0
private fun JsonObject.strings(key: String): List<String>? =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

private fun roles(l: List<String>?): JsonElement = l?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull

private fun time(s: String?): Instant? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

internal fun channelOf(o: JsonObject) = Channel(
    id = o.text("id").orEmpty(),
    kind = o.text("kind") ?: "channel",
    name = o.text("name").orEmpty(),
    member = o.text("member").orEmpty(),
    canSend = (o["can_send"] as? JsonPrimitive)?.booleanOrNull == true,
    lastSeq = o.long("last_seq"),
    readSeq = o.long("read_seq"),
    unread = (o["unread"] as? JsonPrimitive)?.intOrNull ?: 0,
    version = o.long("version"),
    viewRoles = o.strings("view_roles"),
    sendRoles = o.strings("send_roles"),
    rolesKnown = "view_roles" in o,
)

internal fun messageOf(o: JsonObject) = Message(
    id = o.text("id").orEmpty(),
    seq = o.long("seq"),
    channel = o.text("channel").orEmpty(),
    author = o.text("author").orEmpty(),
    at = time(o.text("at")) ?: Instant.EPOCH,
    text = o.text("text").orEmpty(),
    mentions = o.strings("mentions").orEmpty(),
    files = messageFilesOf(o["files"]),
    ref = messageRefOf(o["ref"]),
    replyTo = o.text("reply_to"),
    editedAt = time(o.text("edited_at")),
    deleted = (o["deleted"] as? JsonPrimitive)?.booleanOrNull == true,
    reactions = (o["reactions"] as? JsonObject)?.mapValues { (_, v) -> (v as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.orEmpty(),
    call = TeamCall.of(o),
)

internal fun messageFilesOf(e: JsonElement?): List<MessageFile> = (e as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { f ->
    MessageFile(f.text("sha256").orEmpty(), f.text("type").orEmpty(), f.long("size"), f.text("name").orEmpty(), f.text("thumb"),
        (f["duration_ms"] as? JsonPrimitive)?.longOrNull)
}

internal fun messageRefOf(e: JsonElement?): MessageRef? = (e as? JsonObject)?.let { r ->
    MessageRef(r.text("kind").orEmpty(), (r["lon"] as? JsonPrimitive)?.doubleOrNull, (r["lat"] as? JsonPrimitive)?.doubleOrNull,
        r.text("layer"), r.text("row"), (r["hidden"] as? JsonPrimitive)?.booleanOrNull == true)
}

internal fun JsonObjectBuilder.fileJson(f: MessageFile) {
    put("sha256", f.sha256)
    put("type", f.type)
    put("size", f.size)
    put("name", f.name)
    f.thumb?.let { put("thumb", it) }
    f.durationMs?.let { put("duration_ms", it) }
}

internal fun JsonObjectBuilder.refJson(r: MessageRef) {
    put("kind", r.kind)
    r.lon?.let { put("lon", it) }
    r.lat?.let { put("lat", it) }
    r.layer?.let { put("layer", it) }
    r.row?.let { put("row", it) }
}
