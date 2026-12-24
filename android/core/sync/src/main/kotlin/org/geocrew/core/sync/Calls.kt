package org.geocrew.core.sync

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// Calls for help, roll calls and outings (protocol v1 11.6): messages of the lobby that people answer and someone ends.

/** The kinds of calls; a message with one a newer server adds is an ordinary message here. */
enum class CallKind(val wire: String) {
    HELP("help"), ROLL("rollcall"), OUTING("outing");

    companion object {
        fun of(wire: String?): CallKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** What an answer says: the first three to a call for help, the last to a roll call. */
object CallAnswers {
    const val SEEN = "seen"
    const val COMING = "coming"
    const val CANNOT = "cannot"
    const val HERE = "here"
}

/** Where someone was, in WGS84 longitude and latitude; [accuracy] in metres. */
data class CallPlace(val lon: Double, val lat: Double, val accuracy: Double? = null, val at: Instant? = null) {
    fun json(): JsonObject = buildJsonObject {
        put("lon", lon)
        put("lat", lat)
        accuracy?.let { put("accuracy", it) }
        at?.let { put("at", it.toString()) }
    }

    /**
     * Whether the team should hear of this place after [told]: the first one,
     * a move further than either could be off, or one much surer. Standing
     * still it is told again now and then, so they see it is no old one.
     */
    fun worthTelling(told: CallPlace?): Boolean {
        if (told == null) return true
        val north = Math.toRadians(lat - told.lat) * EARTH
        val east = Math.toRadians(Math.IEEEremainder(lon - told.lon, 360.0)) * cos(Math.toRadians(lat)) * EARTH
        val moved = hypot(north, east) > maxOf(LEAST_MOVE, accuracy ?: 0.0)
        val surer = told.accuracy != null && accuracy != null && accuracy < told.accuracy / 2
        val old = at != null && told.at != null && Duration.between(told.at, at) >= STILL_HERE
        return moved || surer || old
    }

    companion object {
        private const val EARTH = 6_371_000.0
        private const val LEAST_MOVE = 20.0
        private val STILL_HERE = Duration.ofMinutes(5)

        fun of(o: JsonObject?): CallPlace? {
            return CallPlace(o?.number("lon") ?: return null, o.number("lat") ?: return null, o.number("accuracy"), time(o.text("at")))
        }
    }
}

data class CallAnswer(val member: String, val state: String, val at: Instant, val text: String = "", val place: CallPlace? = null)

/** A call as this member sees it. [due] is when to answer or be back by, [late] that the team was told it passed. */
data class TeamCall(
    val id: String,
    val seq: Long,
    val kind: CallKind,
    val by: String,
    val text: String,
    val made: Instant,
    val due: Instant?,
    val late: Instant?,
    val ended: Instant?,
    val endedBy: String?,
    val place: CallPlace?,
    val answers: List<CallAnswer>,
    val waiting: List<String>,
) {
    val open: Boolean get() = ended == null

    fun answerOf(member: String): CallAnswer? = answers.firstOrNull { it.member == member }

    /** Whether someone is out past the time they said, by [now]: as the server told, or as this phone sees itself without signal. */
    fun overdue(now: Instant): Boolean = open && (late != null || due?.isBefore(now) == true)

    companion object {
        /** The call message [o] of the server carries; null for any other message. */
        fun of(o: JsonObject): TeamCall? {
            val c = o["call"] as? JsonObject ?: return null
            return TeamCall(
                id = o.text("id") ?: return null,
                seq = o.long("seq"),
                kind = CallKind.of(c.text("kind")) ?: return null,
                by = o.text("author").orEmpty(),
                text = o.text("text").orEmpty(),
                made = time(c.text("at")) ?: time(o.text("at")) ?: Instant.EPOCH,
                due = time(c.text("due")),
                late = time(c.text("late_at")),
                ended = time(c.text("ended_at")),
                endedBy = c.text("ended_by"),
                place = CallPlace.of(c["place"] as? JsonObject),
                answers = (c["answers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { a ->
                    CallAnswer(a.text("member").orEmpty(), a.text("state").orEmpty(), time(a.text("at")) ?: Instant.EPOCH, a.text("text").orEmpty(), CallPlace.of(a["place"] as? JsonObject))
                },
                waiting = (c["waiting"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            )
        }

        /**
         * [calls] in the order they matter to [member]: open calls for help,
         * people out past their time, roll calls [member] has to answer, the
         * rest that are open, then those over, the newest first in each.
         */
        fun ordered(calls: Collection<TeamCall>, member: String, now: Instant): List<TeamCall> {
            fun rank(c: TeamCall) = when {
                !c.open -> 4
                c.kind == CallKind.HELP -> 0
                c.kind == CallKind.OUTING && c.overdue(now) -> 1
                c.kind == CallKind.ROLL && member in c.waiting -> 2
                else -> 3
            }
            return calls.sortedWith(compareBy<TeamCall> { rank(it) }.thenByDescending { it.seq })
        }

        /** What [told] holds of a call once its alarm was shown: a call for help itself, or that someone is late. */
        fun alarmOf(c: TeamCall): String = if (c.kind == CallKind.OUTING) "late:" + c.id else c.id

        /**
         * The calls that must reach [member] now, over whatever the screen
         * shows: help another calls for, and another out past their time;
         * each until it is over or was shown ([told]).
         */
        fun alarms(calls: Collection<TeamCall>, member: String, told: Set<String>): List<TeamCall> =
            calls.filter { c ->
                c.open && c.by != member && alarmOf(c) !in told &&
                    (c.kind == CallKind.HELP && c.answerOf(member) == null || c.kind == CallKind.OUTING && c.late != null)
            }.sortedWith(compareBy<TeamCall> { it.kind != CallKind.HELP }.thenBy { it.seq })
    }
}

/**
 * One thing about a call that waits on this phone to go. [tried]: it was sent
 * once and no answer came, so the server may have it. [failed]: the server
 * refused it, by this code.
 */
data class CallSend(
    val call: String,
    val op: Op,
    val at: Instant,
    val kind: CallKind? = null,
    val text: String = "",
    val due: Instant? = null,
    val state: String = "",
    val place: CallPlace? = null,
    val tried: Boolean = false,
    val failed: String? = null,
) {
    enum class Op(val wire: String) { START("start"), PLACE("place"), ANSWER("answer"), END("end") }

    fun json(): JsonObject = buildJsonObject {
        put("call", call)
        put("op", op.wire)
        put("at", at.toString())
        kind?.let { put("kind", it.wire) }
        if (text.isNotEmpty()) put("text", text)
        due?.let { put("due", it.toString()) }
        if (state.isNotEmpty()) put("state", state)
        place?.let { put("place", it.json()) }
        if (tried) put("tried", true)
        failed?.let { put("failed", it) }
    }

    companion object {
        fun of(o: JsonObject): CallSend? {
            return CallSend(
                o.text("call") ?: return null,
                Op.entries.firstOrNull { it.wire == o.text("op") } ?: return null,
                time(o.text("at")) ?: return null,
                CallKind.of(o.text("kind")),
                o.text("text").orEmpty(),
                time(o.text("due")),
                o.text("state").orEmpty(),
                CallPlace.of(o["place"] as? JsonObject),
                (o["tried"] as? JsonPrimitive)?.booleanOrNull == true,
                o.text("failed"),
            )
        }
    }
}

/** What waits to go, one entry of each sort per call. Nothing of it is lost by the phone being without signal, or restarted. */
data class CallQueue(val items: List<CallSend> = emptyList()) {
    /** What to send next: a call for help before anything else, then in the order they were made. */
    val next: CallSend? get() = items.filter { it.failed == null }.minByOrNull { if (it.kind == CallKind.HELP) 0 else 1 }

    fun of(call: String, op: CallSend.Op): CallSend? = items.firstOrNull { it.call == call && it.op == op }

    private fun without(call: String, op: CallSend.Op) = items.filterNot { it.call == call && it.op == op }

    fun start(s: CallSend) = CallQueue(items + s)

    /** The one calling for help is at [place] now: with the call if that is still here, else after it. */
    fun move(call: String, place: CallPlace, at: Instant): CallQueue {
        val start = of(call, CallSend.Op.START)
        // One sent already may have arrived as it was: sending it again changes nothing there, so the place goes on its own too.
        if (start != null && !start.tried) return CallQueue(items.map { if (it === start) it.copy(place = place) else it })
        return CallQueue(without(call, CallSend.Op.PLACE) + CallSend(call, CallSend.Op.PLACE, at, place = place))
    }

    /** An answer takes the place of the one before; that it was seen is no news after any other. */
    fun answer(s: CallSend): CallQueue {
        if (s.state == CallAnswers.SEEN && of(s.call, CallSend.Op.ANSWER) != null) return this
        return CallQueue(without(s.call, CallSend.Op.ANSWER) + s)
    }

    /**
     * The call is over. One that never went goes with everything of it: no
     * one need hear of it (11.6). One that may have arrived is ended there;
     * if it turns out it did not, there is nothing to end ([refused]).
     */
    fun end(call: String, at: Instant): CallQueue {
        val start = of(call, CallSend.Op.START)
        val rest = CallQueue(items.filterNot { it.call == call })
        if (start != null && (!start.tried || start.failed != null)) return rest
        return CallQueue(rest.items + CallSend(call, CallSend.Op.END, at))
    }

    /** [s] is about to be sent. */
    fun trying(s: CallSend) = CallQueue(items.map { if (it == s) it.copy(tried = true) else it })

    /** The server has [s]; what was put in its place meanwhile stays. */
    fun sent(s: CallSend) = CallQueue(items.filterNot { it.same(s) })

    /** The server refused [s] by [code]. A call for help is never lost over its place: it goes again without. Another call stays, marked, for the user to see; the rest are dropped. */
    fun refused(s: CallSend, code: String): CallQueue = CallQueue(
        items.mapNotNull {
            when {
                !it.same(s) -> it
                it.op != CallSend.Op.START -> null
                code == "invalid" && it.kind == CallKind.HELP && it.place != null -> it.copy(place = null)
                else -> it.copy(failed = code)
            }
        },
    )

    // The same thing, whether marked as tried or not; one made later is another.
    private fun CallSend.same(o: CallSend) = copy(tried = false) == o.copy(tried = false)

    fun json(): JsonArray = buildJsonArray { items.forEach { add(it.json()) } }

    companion object {
        fun of(a: JsonArray?) = CallQueue(a.orEmpty().mapNotNull { (it as? JsonObject)?.let(CallSend::of) })
    }
}

/** The calls of protocol v1 11.6; the messages come as the server writes them ([TeamCall.of] reads one). */
class CallClient(private val transport: Transport) {
    private fun calls(workspace: String) = "/api/v1/workspaces/${segment(workspace)}/calls"

    /** Those not over, and those over within a day. */
    fun list(workspace: String, token: String): List<JsonObject> =
        (ask("GET", calls(workspace), token, null)["calls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    /** Sends [s]; [now] is this phone's clock, for the server to set its times against its own. The call as it is after. */
    fun send(workspace: String, token: String, s: CallSend, now: Instant = Instant.now()): JsonObject {
        val one = calls(workspace) + "/" + segment(s.call)
        fun body(fill: JsonObjectBuilder.() -> Unit) = buildJsonObject {
            fill()
            put("client_now", now.toString())
        }
        return when (s.op) {
            CallSend.Op.START -> ask("POST", calls(workspace), token, body {
                put("id", s.call)
                put("kind", s.kind!!.wire)
                if (s.text.isNotEmpty()) put("text", s.text)
                s.due?.let { put("due", it.toString()) }
                s.place?.let { put("place", it.json()) }
                put("at", s.at.toString())
            })
            CallSend.Op.PLACE -> ask("PUT", "$one/place", token, body { (s.place ?: throw IllegalArgumentException("no place")).json().forEach { (k, v) -> put(k, v) } })
            CallSend.Op.ANSWER -> ask("PUT", "$one/answer", token, body {
                put("state", s.state)
                if (s.text.isNotEmpty()) put("text", s.text)
                s.place?.let { p -> put("place", p.json()) }
                put("at", s.at.toString())
            })
            CallSend.Op.END -> ask("POST", "$one/end", token, body { put("at", s.at.toString()) })
        }
    }

    private fun ask(method: String, path: String, token: String?, body: JsonObject?): JsonObject =
        transport.ask(method, path, token, body) as? JsonObject ?: throw IOException("the server's answer to $method $path is not a JSON object")
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0
private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
private fun time(s: String?): Instant? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
