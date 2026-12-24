package org.geocrew.core.sync

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.sync.CallSend.Op

// Calls for help, roll calls and outings (protocol v1 11.6): reading them, which ring, and what waits without signal.
class CallsTest {
    private val t0 = Instant.parse("2026-12-24T08:00:00Z")
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    private fun call(id: String, kind: String, by: String = "a", seq: Int = 1, late: Boolean = false, ended: Boolean = false, answers: String = "", waiting: String = "", due: String? = null) = TeamCall.of(
        json(
            """{"id": "$id", "seq": $seq, "channel": "lobby", "author": "$by", "at": "2026-12-24T08:00:05Z", "text": "", "edited_at": null, "reactions": {},
                "call": {"kind": "$kind", "at": "2026-12-24T07:41:30Z", "due": ${due?.let { "\"$it\"" }}, "late_at": ${if (late) "\"2026-12-24T08:00:00Z\"" else "null"},
                "ended_at": ${if (ended) "\"2026-12-24T08:10:00Z\"" else "null"}, "ended_by": null, "place": null, "answers": [$answers], "waiting": [$waiting]}}""",
        ),
    )!!

    private fun help(place: CallPlace? = null) = CallSend("h", Op.START, t0, CallKind.HELP, place = place)
    private val spot = CallPlace(116.391, 39.907, 8.0, t0)

    @Test
    fun aCallAsTheServerWritesIt() {
        val c = TeamCall.of(
            json(
                """{"id": "77", "seq": 131, "channel": "lobby", "author": "m2", "at": "2026-12-24T08:00:05Z", "text": "脚崴了", "ref": {"kind": "place", "lon": 116.3912, "lat": 39.9071},
                    "edited_at": null, "reactions": {}, "call": {"kind": "help", "at": "2026-12-24T15:41:30+08:00", "due": null, "late_at": null, "ended_at": null, "ended_by": null,
                    "place": {"lon": 116.3912, "lat": 39.9071, "accuracy": 8, "at": "2026-12-24T07:41:28Z"},
                    "answers": [{"member": "m1", "state": "coming", "at": "2026-12-24T08:01:10Z", "text": "二十分钟到"}, {"member": "m3", "state": "seen", "at": "2026-12-24T08:00:20Z"}]}}""",
            ),
        )!!
        assertEquals(Instant.parse("2026-12-24T07:41:30Z"), c.made)
        assertTrue(c.open)
        assertEquals(8.0, c.place!!.accuracy)
        assertEquals("二十分钟到", c.answerOf("m1")!!.text)
        assertNull(c.answerOf("m2"))
        // An ordinary message, and one of a kind to come, are none.
        assertNull(TeamCall.of(json("""{"id": "1", "seq": 1, "author": "a", "at": "2026-12-24T08:00:05Z", "text": "x"}""")))
        assertNull(TeamCall.of(json("""{"id": "1", "seq": 1, "author": "a", "at": "2026-12-24T08:00:05Z", "call": {"kind": "assembly"}}""")))
    }

    @Test
    fun whatRingsAndWhatIsFirst() {
        val seen = """{"member": "me", "state": "seen", "at": "2026-12-24T08:00:20Z"}"""
        val others = """{"member": "b", "state": "coming", "at": "2026-12-24T08:00:20Z"}"""
        val calls = listOf(
            call("mine", "help", by = "me", seq = 1),
            call("old", "help", seq = 2, ended = true),
            call("late", "outing", seq = 3, late = true, due = "2026-12-24T07:00:00Z"),
            call("out", "outing", seq = 4, due = "2026-12-24T18:00:00Z"),
            call("help", "help", seq = 5, answers = others),
            call("known", "help", seq = 6, answers = seen), // seen on another phone of mine
            call("roll", "rollcall", seq = 7, waiting = "\"b\", \"me\""),
            call("rolled", "rollcall", seq = 8, waiting = "\"b\""),
        )
        assertEquals(listOf("help", "late"), TeamCall.alarms(calls, "me", emptySet()).map { it.id })
        assertEquals(listOf("late"), TeamCall.alarms(calls, "me", setOf("help")).map { it.id })
        assertEquals(emptyList(), TeamCall.alarms(calls, "me", setOf("help", "late:late")))
        // An outing told of as late is still a call of its own: the plain id does not silence it.
        assertEquals(listOf("late"), TeamCall.alarms(calls, "me", setOf("help", "late")).map { it.id })
        assertEquals(listOf("known", "help", "mine", "late", "roll", "rolled", "out", "old"), TeamCall.ordered(calls, "me", t0).map { it.id })
        // Without signal the phone sees by itself that the time has passed.
        assertFalse(calls[3].overdue(t0))
        assertTrue(calls[3].overdue(Instant.parse("2026-12-24T18:00:01Z")))
    }

    @Test
    fun helpGoesFirstAndIsNeverLostOverItsPlace() {
        var q = CallQueue().start(CallSend("o", Op.START, t0, CallKind.OUTING, "北坡", due = t0.plusSeconds(3600))).answer(CallSend("r", Op.ANSWER, t0, state = "here")).start(help(spot))
        assertEquals("h", q.next!!.call)
        q = q.refused(q.next!!, "invalid")
        assertEquals("h" to null, q.next!!.let { it.call to it.place })
        // Refused again, it stays and says so: it must not look sent.
        q = q.refused(q.next!!, "archived")
        assertEquals("archived", q.of("h", Op.START)!!.failed)
        assertEquals("o", q.next!!.call)
        // An outing refused stays marked too, an answer refused goes.
        q = q.refused(q.next!!, "invalid")
        assertEquals("invalid", q.of("o", Op.START)!!.failed)
        assertEquals(listOf("o", "h"), q.refused(q.next!!, "not_found").items.map { it.call })
        // It is the same after the phone was restarted.
        assertEquals(q, CallQueue.of(Json.parseToJsonElement(q.json().toString()).jsonArray))
    }

    @Test
    fun overBeforeItWentIsNotHeardOf() {
        val q = CallQueue().start(help()).answer(CallSend("r", Op.ANSWER, t0, state = "here"))
        assertEquals(listOf("r"), q.end("h", t0).items.map { it.call })
        // Sent with no answer back, the team may have it: it is ended there, and an unknown one is nothing.
        val tried = q.trying(q.next!!).move("h", spot, t0)
        val over = tried.end("h", t0)
        assertEquals(listOf("r" to Op.ANSWER, "h" to Op.END), over.items.map { it.call to it.op })
        assertEquals(listOf("r"), over.refused(over.of("h", Op.END)!!, "not_found").items.map { it.call })
        // One the server refused, it does not have.
        assertEquals(listOf("r"), q.trying(q.next!!).let { it.refused(it.next!!, "archived") }.end("h", t0).items.map { it.call })
        // One that arrived is ended.
        assertEquals(Op.END, CallQueue().end("h", t0).next!!.op)
    }

    @Test
    fun whereTheyAreGoesWithTheCallOrAfterIt() {
        val fresh = CallQueue().start(help())
        assertEquals(listOf(spot), fresh.move("h", spot, t0).items.map { it.place })
        val sending = fresh.next!!
        val tried = fresh.trying(sending)
        val moved = tried.move("h", spot, t0).move("h", spot.copy(lat = 40.0), t0)
        assertEquals(listOf(Op.START, Op.PLACE), moved.items.map { it.op })
        assertEquals(40.0, moved.of("h", Op.PLACE)!!.place!!.lat)
        // The call went while the place was put in: only the call is done.
        assertEquals(listOf(Op.PLACE), moved.sent(sending).items.map { it.op })
        val place = moved.of("h", Op.PLACE)!!
        assertEquals(41.0, moved.move("h", spot.copy(lat = 41.0), t0).sent(place).of("h", Op.PLACE)!!.place!!.lat)
    }

    @Test
    fun seenIsNoNewsAfterAnAnswer() {
        fun answer(state: String) = CallSend("x", Op.ANSWER, t0, state = state)
        assertEquals(listOf("coming"), CallQueue().answer(answer("seen")).answer(answer("coming")).answer(answer("seen")).items.map { it.state })
        assertEquals(listOf("cannot"), CallQueue().answer(answer("coming")).answer(answer("cannot")).items.map { it.state })
    }

    @Test
    fun whichPlacesTheTeamHears() {
        assertTrue(spot.worthTelling(null))
        assertFalse(spot.copy(at = t0.plusSeconds(60)).worthTelling(spot))
        assertTrue(spot.copy(at = t0.plusSeconds(300)).worthTelling(spot)) // still there, five minutes on
        // 0.0003° of latitude is 33 m, of longitude at 39.9° 26 m; 0.0002° of longitude 17 m.
        assertTrue(spot.copy(lat = spot.lat + 0.0003).worthTelling(spot))
        assertTrue(spot.copy(lon = spot.lon + 0.0003).worthTelling(spot))
        assertFalse(spot.copy(lon = spot.lon + 0.0002).worthTelling(spot))
        // Within how far off it may be, a move is no move.
        assertFalse(spot.copy(lat = spot.lat + 0.0003, accuracy = 50.0).worthTelling(spot))
        assertTrue(spot.copy(accuracy = 3.0).worthTelling(spot))
        // Across the 180° line, 0.0002° apart is not round the earth: 22 m at the equator.
        assertTrue(CallPlace(-179.9999, 0.0).worthTelling(CallPlace(179.9999, 0.0)))
        assertFalse(CallPlace(-179.99995, 0.0).worthTelling(CallPlace(179.99995, 0.0)))
    }

    @Test
    fun whatGoesToTheServer() {
        val sent = mutableListOf<Triple<String, String, JsonObject>>()
        val client = CallClient(object : Transport {
            override fun send(method: String, path: String, token: String?, body: String?): Reply {
                sent += Triple(method, path, body?.let(::json) ?: json("{}"))
                return Reply(200, """{"id": "h", "calls": []}""")
            }
        })
        val now = t0.plusSeconds(5)
        client.send("w", "t", help(spot), now)
        client.send("w", "t", CallSend("h", Op.PLACE, t0, place = spot), now)
        client.send("w", "t", CallSend("h", Op.ANSWER, t0, state = "coming", text = "马上"), now)
        client.send("w", "t", CallSend("h", Op.END, t0), now)
        client.list("w", "t")
        assertEquals(
            listOf("POST /calls", "PUT /calls/h/place", "PUT /calls/h/answer", "POST /calls/h/end", "GET /calls"),
            sent.map { it.first + " " + it.second.removePrefix("/api/v1/workspaces/w") },
        )
        assertEquals(json("""{"id": "h", "kind": "help", "place": {"lon": 116.391, "lat": 39.907, "accuracy": 8.0, "at": "$t0"}, "at": "$t0", "client_now": "$now"}"""), sent[0].third)
        assertEquals(json("""{"lon": 116.391, "lat": 39.907, "accuracy": 8.0, "at": "$t0", "client_now": "$now"}"""), sent[1].third)
        assertEquals(json("""{"state": "coming", "text": "马上", "at": "$t0", "client_now": "$now"}"""), sent[2].third)
        assertEquals(json("""{"at": "$t0", "client_now": "$now"}"""), sent[3].third)
        assertEquals("h", sent[0].third.getValue("id").jsonPrimitive.content)
    }
}
