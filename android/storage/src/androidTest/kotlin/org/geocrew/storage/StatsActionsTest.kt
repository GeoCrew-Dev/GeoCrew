package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.FieldType
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The team's statistics (protocol v1 section 16) with the names this phone has for members and layers.
@RunWith(AndroidJUnit4::class)
class StatsActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-stats")
    private val accountsDir = File(context.noBackupFilesDir, "stats-test")
    private val asked = mutableListOf<String>()
    private var answer: () -> Reply = { throw IOException("no signal") }
    private var members: () -> Reply = { throw IOException("no signal") }
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        accountsDir.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-stats").apply { deleteRecursively() }))
        val server = object : Transport {
            override fun send(method: String, path: String, token: String?, body: String?): Reply {
                asked += path.substringAfter("/w1/")
                return if (path.endsWith("/members")) members() else answer()
            }
        }
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            StatsActions(workspace, accountsDir, lock = this, zone = { ZoneId.of("Asia/Shanghai") }) { _, _ -> server }.actions.forEach(::register)
        }
        output(run(Workspace.CREATE, """{"name": "统计", "language": "zh"}"""))
        output(run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}"""))
        val project = workspace.current!!
        val accounts = SyncAccounts(accountsDir)
        accounts.put(project.id, SyncAccount("https://fake", "w1", "m1", "t1"))
        accounts.putNicknames(project.id, mapOf("m1" to "甲", "m2" to "乙"))
    }

    private fun run(action: String, params: String = "{}"): Outcome = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(outcome: Outcome): JsonObject {
        assertTrue(outcome is Outcome.Done, outcome.toString())
        return outcome.output as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun code(outcome: Outcome) = (outcome as Outcome.Failed).code
    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.contentOrNull

    @Test
    fun cellsComeWithTheNamesHereAndTracksAreTold() {
        val project = workspace.current!!
        val points = project.layers.single { it.name == "野外点" }.id
        // As a teammate made it, from the template in English: here it is a line layer with its two times. A road is none.
        project.createSharedLayer("tr", "Walks", "LINESTRING", "EPSG:4490", listOf(Triple("a", "Started", FieldType.DATETIME), Triple("b", "Ended", FieldType.DATETIME)))
        project.createSharedLayer("rd", "路", "LINESTRING", "EPSG:4490", listOf(Triple("c", "名称", FieldType.STRING)))
        answer = {
            Reply(200, """{"tz": "Asia/Shanghai", "unmeasured": 1, "cells": [
                {"day": "2026-12-24", "member": "m1", "layer": "$points", "rows": 3}, {"day": "2026-12-24", "member": "m2", "layer": "tr", "rows": 1, "metres": 8421.7},
                {"day": "2026-12-24", "member": "m9", "layer": "rd", "rows": 1, "metres": 10}, {"day": "2026-12-24", "member": "m2", "layer": "new", "rows": 7}]}""")
        }
        val o = output(run(StatsActions.READ, """{"from": "2026-12-18", "to": "2026-12-24"}"""))
        assertEquals("stats?tz=Asia%2FShanghai&from=2026-12-18&to=2026-12-24", asked.first())
        val cells = o.getValue("cells").jsonArray.map { it.jsonObject }
        assertEquals(listOf("甲" to "true", "乙" to null, null to null, "乙" to null), cells.map { it.str("name") to it.str("me") })
        assertEquals(listOf(null, null, "true", null), cells.map { it.str("left") ?: it.str("unnamed") })
        assertEquals(listOf("野外点", "Walks", "路", null), cells.map { it.str("layer_name") })
        assertEquals(listOf(null, "true", null, null), cells.map { it.str("track") })
        assertEquals("8421.7" to "1", cells[1].str("metres") to o.str("unmeasured"))
        // m9 is nobody this phone knows, and the server could not be asked: not said to have left.
        assertEquals("true" to null, cells[2].str("unnamed") to cells[2].str("left"))

        // Joined since the last sync: the server says who, and the phone keeps it.
        fun ninth() = output(run(StatsActions.READ)).getValue("cells").jsonArray[2].jsonObject
        fun member(id: String, name: String) = """{"id": "$id", "nickname": "$name", "leader": false, "roles": [], "joined_at": "2026-12-24T01:00:00Z"}"""
        members = { Reply(200, """[${member("m1", "甲")}, ${member("m2", "乙")}, ${member("m9", "新来的")}]""") }
        assertEquals("新来的", ninth().str("name"))
        assertEquals("新来的", SyncAccounts(accountsDir).nicknames(project.id)["m9"])
        // No longer in the team.
        SyncAccounts(accountsDir).putNicknames(project.id, mapOf("m1" to "甲", "m2" to "乙"))
        members = { Reply(200, """[${member("m1", "甲")}, ${member("m2", "乙")}]""") }
        assertEquals("true" to null, ninth().let { it.str("left") to it.str("unnamed") })
    }

    @Test
    fun aFieldIsAskedForByItsIdAndWhatCannotBeSaysWhy() {
        val project = workspace.current!!
        val rock = project.fieldIds("野外点").keys.first()
        answer = { Reply(200, """{"tz": "Asia/Shanghai", "unmeasured": 0, "values": 1, "cells": [{"day": "2026-12-24", "member": "m1", "layer": "x", "rows": 3, "value": null}]}""") }
        val o = output(run(StatsActions.READ, """{"layer": "野外点", "field": "$rock"}"""))
        assertTrue(asked.single().endsWith("&layer=${project.layers.single().id}&field=${project.fieldIds("野外点")[rock]}"), asked.single())
        assertTrue(rock in o.getValue("fields").jsonArray.map { it.jsonPrimitive.content })
        assertTrue("value" in o.getValue("cells").jsonArray.single().jsonObject && o.str("values") == "1")
        assertEquals(ChatActions.INVALID, code(run(StatsActions.READ, """{"layer": "没有"}""")))
        assertEquals(ChatActions.INVALID, code(run(StatsActions.READ, """{"layer": "野外点", "field": "没有"}""")))
        assertEquals(ChatActions.INVALID, code(run(StatsActions.READ, """{"from": "昨天"}""")))
        assertEquals(1, asked.size)
        answer = { throw IOException("no signal") }
        assertEquals(ChatActions.OFFLINE, code(run(StatsActions.READ)))
        // A Wi-Fi's sign-in page is no answer; an older server's is.
        answer = { Reply(403, "<html>login</html>") }
        assertEquals(ChatActions.OFFLINE, code(run(StatsActions.READ)))
        answer = { Reply(404, "404 page not found") }
        assertEquals(StatsActions.OLD_SERVER, code(run(StatsActions.READ)))
    }
}
