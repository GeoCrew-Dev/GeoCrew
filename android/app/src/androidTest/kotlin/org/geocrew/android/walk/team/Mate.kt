package org.geocrew.android.walk.team

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.sync.CallClient
import org.geocrew.core.sync.CallKind
import org.geocrew.core.sync.CallPlace
import org.geocrew.core.sync.CallSend
import org.geocrew.core.sync.ChatClient
import org.geocrew.core.sync.FieldEdit
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.Joined
import org.geocrew.core.sync.OutgoingMessage
import org.geocrew.core.sync.PushChange
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.TaskClient

/** The other one in the user's team, on a phone of their own: what they do goes to the server as that phone would send it. */
class Mate(server: String, inviteCode: String, val name: String) {
    private val transport = HttpTransport(server)
    private val joined: Joined = SyncClient(transport).join(inviteCode, name, "phone 2")
    private val calls = CallClient(transport)

    /** The user, as this one knows them: who leads the team. */
    val leader: String get() = joined.leader

    fun callForHelp(text: String, longitude: Double, latitude: Double): String {
        val id = UUID.randomUUID().toString()
        calls.send(joined.workspace, joined.token, CallSend(id, CallSend.Op.START, Instant.now(), CallKind.HELP, text, place = CallPlace(longitude, latitude, 8.0, Instant.now())))
        return id
    }

    /** A point of theirs called [name] in [layer], its name in the field called [field]. */
    fun place(layer: String, field: String, name: String, longitude: Double, latitude: Double) {
        val client = SyncClient(transport)
        val into = client.pull(joined.workspace, joined.token, 0).layers.first { it.name == layer }
        val at = kotlinx.serialization.json.Json.parseToJsonElement("""{"type": "Point", "coordinates": [$longitude, $latitude]}""")
        val set = mapOf(into.fields.first { it.name == field }.id to FieldEdit(JsonPrimitive(name), Instant.now()), "geom" to FieldEdit(at, Instant.now()))
        client.push(joined.workspace, joined.token, Instant.now(), listOf(PushChange(UUID.randomUUID().toString(), into.id, UUID.randomUUID().toString(), 0, set)))
    }

    fun end(call: String) {
        calls.send(joined.workspace, joined.token, CallSend(call, CallSend.Op.END, Instant.now()))
    }

    fun giveTask(text: String, longitude: Double, latitude: Double) {
        val place = kotlinx.serialization.json.Json.parseToJsonElement("""{"type": "Point", "coordinates": [$longitude, $latitude]}""").jsonObject
        TaskClient(transport).create(joined.workspace, joined.token, UUID.randomUUID().toString(), text, null, place, null, listOf(leader))
    }

    fun write(text: String) {
        val chat = ChatClient(transport)
        val direct = chat.directMessages(joined.workspace, joined.token, leader)
        chat.send(joined.workspace, joined.token, direct.id, OutgoingMessage(UUID.randomUUID().toString(), text))
    }

    companion object {
        /** [sample]'s project made a team's, the user its leader, and someone else in it; the project is closed again. */
        fun inTeamOf(walk: Walk, sample: Sample): Mate {
            val server = walk.server
            sample.make(walk)
            walk.act("project.open", buildJsonObject { put("name", sample.project) }.toString())
            val shared: JsonObject = walk.act(
                "sync.share",
                buildJsonObject { put("server", server); put("nickname", if (sample.chinese) "老周" else "Zhou"); put("device", "phone 1") }.toString(),
            ).jsonObject
            val mate = Mate(server, shared.getValue("invite_code").jsonPrimitive.content, if (sample.chinese) "小李" else "Li")
            // Their name comes with the next sync.
            walk.act("sync.now")
            walk.act("project.close")
            return mate
        }
    }
}
