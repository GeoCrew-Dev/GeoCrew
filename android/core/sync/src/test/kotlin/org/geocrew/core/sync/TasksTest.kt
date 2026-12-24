package org.geocrew.core.sync

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Tasks (protocol v1 section 14): the calls, reading a task, the tasks a phone keeps, and which are told and shown first.
class TasksTest {
    private class Fake(private val replies: List<Reply>) : Transport {
        val sent = mutableListOf<Triple<String, String, JsonObject?>>()

        override fun send(method: String, path: String, token: String?, body: String?): Reply {
            sent += Triple(method, path, body?.let { Json.parseToJsonElement(it).jsonObject })
            return replies[sent.size - 1]
        }
    }

    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    // A task as the server writes it: [assignees] as "member:state".
    private fun task(id: String, seq: Int = 1, version: Int = 1, by: String = "lead", due: String? = null, cancelled: Boolean = false, at: String = "2026-12-24T01:00:00Z", vararg assignees: String = arrayOf("me:sent")) = json(
        """{"id": "$id", "seq": $seq, "version": $version, "by": "$by", "at": "$at", "edited_at": null, "text": "$id",
            "due": ${due?.let { "\"$it\"" }}, "geometry": {"type": "Point", "coordinates": [116.391, 39.907]}, "ref": null,
            "cancelled_at": ${if (cancelled) "\"2026-12-24T02:00:00Z\"" else "null"}, "can_edit": false,
            "assignees": [${assignees.joinToString { a -> a.split(":").let { """{"member": "${it[0]}", "state": "${it[1]}", "at": null}""" } }}]}""",
    )

    private fun read(o: JsonObject) = TeamTask.of(o)!!

    @Test
    fun theCallsAndWhatComesBack() {
        val done = json(
            """{"id": "t1", "seq": 9, "version": 2, "by": "lead", "at": "2026-12-24T01:00:00Z", "edited_at": "2026-12-24T02:00:00Z", "text": "追到沟口", "due": "2026-12-24T17:00:00+08:00",
                "geometry": null, "ref": {"kind": "feature", "hidden": true}, "cancelled_at": null, "can_edit": true,
                "assignees": [{"member": "a", "state": "done", "at": "2026-12-24T05:12:00Z", "note": "桥边", "files": [{"sha256": "9f86", "type": "image/jpeg", "size": 3, "name": "1.jpg", "thumb": "2c26"}]},
                    {"member": "b", "state": "paused", "at": null}]}""",
        )
        val fake = Fake(
            listOf(
                Reply(200, """{"tasks": [$done], "gone": ["t0"], "seq": 9, "more": true}"""),
                Reply(201, done.toString()),
                Reply(200, done.toString()),
                Reply(200, done.toString()),
                Reply(409, """{"error": "stale", "message": "", "task": $done}"""),
                Reply(409, """{"error": "cannot_see", "message": "", "members": ["b"]}"""),
            ),
        )
        val client = TaskClient(fake)
        val page = client.changes("w 1", "t", 3)
        assertEquals("/api/v1/workspaces/w%201/tasks?after=3", fake.sent[0].second)
        assertEquals(TaskPage(listOf(done), listOf("t0"), 9, true), page)
        val t = read(page.tasks.single())
        assertEquals(Instant.parse("2026-12-24T09:00:00Z"), t.due)
        assertTrue(t.geometry == null && t.ref!!.hidden && t.canEdit && !t.cancelled)
        assertEquals("2c26", t.of("a")!!.files.single().thumb)
        assertEquals(TaskStep.SEEN, t.of("b")!!.step, "a state a newer server adds is under way, not done")
        assertFalse(t.closed)

        client.create("w", "t", "t1", "追到沟口", Instant.parse("2026-12-24T09:00:00Z"), json("""{"type": "Point", "coordinates": [116, 39]}"""), MessageRef.feature("l", "r"), listOf("a", "b"))
        fake.sent[1].third!!.let { o ->
            assertEquals("feature", o["ref"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
            assertEquals(2, o["assignees"]!!.jsonArray.size)
            assertEquals("2026-12-24T09:00:00Z", o["due"]!!.jsonPrimitive.content)
        }
        // Only what changes goes; no due time is said as null, not left out.
        client.update("w", "t", "t1", 2, setDue = true)
        assertEquals("PATCH" to setOf("base_version", "due"), fake.sent[2].first to fake.sent[2].third!!.keys)
        assertEquals(JsonNull, fake.sent[2].third!!["due"])
        client.report("w", "t", "t1", TaskReport(TaskStep.DONE, "桥边", at = Instant.parse("2026-12-24T05:00:00Z")), now = Instant.parse("2026-12-24T07:00:00Z"))
        assertEquals("PUT" to "/api/v1/workspaces/w/tasks/t1/report", fake.sent[3].first to fake.sent[3].second)
        assertEquals("""{"state":"done","note":"桥边","at":"2026-12-24T05:00:00Z","client_now":"2026-12-24T07:00:00Z"}""", fake.sent[3].third.toString())

        val stale = assertFailsWith<ServerError> { client.update("w", "t", "t1", 1, text = "x") }
        assertEquals(done, TaskClient.taskIn(stale))
        assertEquals(listOf("b"), TaskClient.blindIn(assertFailsWith<ServerError> { client.update("w", "t", "t1", 2, assignees = listOf("b")) }))
    }

    @Test
    fun theBookKeepsUpAndLosesNothingStillToReport() {
        val first = TaskBook().with(TaskPage(listOf(task("t1", 1), task("t2", 2), task("t3", 3)), emptyList(), 3, false))
        // t1 changed; t2 and t3 are no longer mine, and a report on t3 still waits on this phone.
        val then = first.with(TaskPage(listOf(task("t1", 5, version = 2)), listOf("t2", "t3", "never here"), 5, false), keep = setOf("t3"))
        assertEquals(setOf("t1", "t3"), then.tasks.keys)
        assertTrue(TaskBook.GONE in then.tasks.getValue("t3") && TaskBook.GONE !in then.tasks.getValue("t1"))
        assertEquals(5, then.seq)
        // An answer that comes in after a newer read does not put the task back to before.
        assertEquals(then, then.with(task("t1", 4)))
        assertEquals(6L, read(then.with(task("t1", 6)).tasks.getValue("t1")).seq)
        assertEquals(5, then.with(task("t1", 6)).seq, "one task answered with is not everything up to it")
        // Read from the start after the access changed: what is not there goes, but for the one still to report on.
        val again = then.again(listOf(TaskPage(listOf(task("t4", 2)), emptyList(), 4, true), TaskPage(emptyList(), emptyList(), 7, false)), keep = setOf("t3"))
        assertEquals(setOf("t4", "t3"), again.tasks.keys)
        assertEquals(7, again.seq)
    }

    @Test
    fun whatToTell() {
        val tasks = listOf(
            read(task("old", 1)),
            read(task("changed", 5, version = 2)),
            read(task("seen", 3, assignees = arrayOf("me:seen"))),
            read(task("others", 4, assignees = arrayOf("b:sent"))),
            read(task("my own", 6, by = "me")),
            read(task("cancelled", 7, cancelled = true)),
            read(task("new", 2, assignees = arrayOf("b:done", "me:sent"))),
        )
        assertEquals(listOf("new", "changed"), TaskBook.news(tasks, "me", mapOf("old" to 1L, "changed" to 1L)).map { it.id })
        assertEquals(emptyList(), TaskBook.news(tasks, "me", mapOf("old" to 1L, "changed" to 2L, "new" to 1L)).map { it.id })
    }

    @Test
    fun whatComesFirst() {
        val tasks = listOf(
            read(task("done long ago", at = "2026-12-20T01:00:00Z", assignees = arrayOf("me:done"))),
            read(task("mine, no due")),
            read(task("cancelled", at = "2026-12-23T01:00:00Z", cancelled = true)),
            read(task("b's, due soon", due = "2026-12-24T02:00:00Z", assignees = arrayOf("b:doing"))),
            read(task("mine, tomorrow", due = "2026-12-25T02:00:00Z", assignees = arrayOf("me:doing"))),
            read(task("mine, overdue", due = "2026-12-23T02:00:00Z")),
            // I am done, b is not: nothing more for me to do on it.
            read(task("my part done", at = "2026-12-24T01:00:00Z", assignees = arrayOf("me:done", "b:sent"))),
        )
        assertEquals(
            listOf("mine, overdue", "mine, tomorrow", "mine, no due", "b's, due soon", "my part done", "cancelled", "done long ago"),
            TaskBook.ordered(tasks, "me").map { it.id },
        )
        assertTrue(read(task("x", assignees = arrayOf("a:done", "b:done"))).closed)
        assertNull(TeamTask.of(json("""{"text": "no id"}""")))
    }
}
