package org.geocrew.android

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.project.Shapes

// Which calls (protocol v1 11.6) the strip and the map tell of, and the times a form starts with.
class CallWordsTest {
    private fun call(id: String, kind: String, more: String = "", open: Boolean = true) =
        Json.parseToJsonElement("""{"id": "$id", "kind": "$kind", "open": $open $more}""").jsonObject

    private fun List<JsonObject>.ids() = map { it.getValue("id").jsonPrimitive.contentOrNull }

    private val mine = """, "by_me": true"""
    private val late = """, "late": true"""
    private val here = """, "place": {"lon": 116.391, "lat": 39.907}"""

    @Test
    fun theStripTellsWhatMattersNowTheUsersOwnHelpFirst() {
        val calls = listOf(
            call("theirs", "help"),
            call("mine", "help", mine),
            call("over", "help", open = false),
            call("late", "outing", late),
            call("out", "outing"),
            call("asked", "rollcall", """, "waiting": [{"member": "b"}, {"member": "a", "me": true}]"""),
            call("answered", "rollcall", """, "waiting": [{"member": "b"}]"""),
            call("called", "rollcall", """$mine, "waiting": [{"member": "b"}]"""),
            call("timeUp", "rollcall", """$mine$late, "waiting": [{"member": "b"}]"""),
            call("allHere", "rollcall", """$mine$late, "waiting": []"""),
        )
        assertEquals(listOf("mine", "theirs", "late", "asked", "timeUp"), callsOnStrip(calls).ids())
    }

    @Test
    fun theMapMarksThoseToGoTo() {
        val calls = listOf(
            call("help", "help", here), call("mine", "help", mine + here), call("nowhere", "help"), call("over", "help", here, open = false),
            call("late", "outing", late + here), call("out", "outing", here), call("roll", "rollcall", late + here),
        )
        assertEquals(listOf("help", "late"), callsOnMap(calls).ids())
        assertEquals(Shapes.Xy(116.391, 39.907), placeOf(calls[0]))
        assertNull(metresToCall(calls[2], Shapes.Xy(116.0, 39.0)))
    }

    @Test
    fun theTimeAFormStartsWith() {
        val zone = ZoneId.of("Asia/Shanghai")
        fun due(outing: Boolean, at: String) = usualDue(outing, Instant.parse(at), zone).toString()
        assertEquals("2026-12-24T10:00:00Z", due(true, "2026-12-24T01:12:00Z")) // 09:12 there: six in the evening
        assertEquals("2026-12-24T11:35:00Z", due(true, "2026-12-24T09:31:00Z")) // 17:31: 19:31 and on to the five minutes
        assertEquals("2026-12-24T01:45:00Z", due(false, "2026-12-24T01:12:00Z"))
        assertEquals("2026-12-24T01:45:00Z", due(false, "2026-12-24T01:15:00Z"))
    }

    @Test
    fun aMomentAsTheClockSaysIt() {
        val zone = ZoneId.of("Asia/Shanghai")
        assertEquals("18:00", clock("2026-12-24T10:00:00Z", Instant.parse("2026-12-24T01:00:00Z"), zone))
        assertEquals("12-25 00:30", clock("2026-12-24T16:30:00Z", Instant.parse("2026-12-24T01:00:00Z"), zone))
        assertEquals("", clock(null, Instant.EPOCH, zone))
    }
}
