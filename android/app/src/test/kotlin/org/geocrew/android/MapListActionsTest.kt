package org.geocrew.android

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.Credit
import org.geocrew.core.project.maps.MapSource

class MapListActionsTest {
    private val dir = createTempDirectory("maps").toFile()

    @AfterTest
    fun clear() {
        dir.deleteRecursively()
    }

    private fun phone(name: String) = OwnMaps(File(dir, "$name/keys")).let { maps -> maps to ActionRegistry().also { r -> MapListActions(maps, { File(dir, name) }) { maps.allKeys() + TIANDITU }.actions.forEach(r::register) } }
    private fun ActionRegistry.run(action: String, params: String = "{}"): Outcome = runBlocking { invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
    private fun done(outcome: Outcome): JsonObject = assertIs<Outcome.Done>(outcome, "$outcome").output.jsonObject
    private fun code(outcome: Outcome) = assertIs<Outcome.Failed>(outcome).code
    private fun map(id: String, url: String) = MapSource(id, "图$id", url, 16, listOf(Credit("© 某某")))

    @Test
    fun aTeammateGetsTheMapsAndNotTheKeys() {
        val (mine, sender) = phone("mine")
        assertEquals("not_found", code(sender.run("basemap.source.export")))
        mine.offer("1", listOf("sEcReT-1"))
        mine.add(map("1", "https://a.example.org/{z}/{x}/{y}?tk={key}"))
        mine.add(map("2", "https://b.example.org/{z}/{x}/{y}"))
        mine.add(map("3", "https://c.example.org/$TIANDITU/{z}/{x}/{y}"))
        mine.add(MapSource("4", "文件", "", 16, emptyList(), file = "maps/a.mbtiles"))
        val out = done(sender.run("basemap.source.export", """{"name": "底图"}"""))
        assertEquals("2", out["written"].toString())
        assertEquals(listOf("图3" to "key", "文件" to "file"), out["left_out"]!!.jsonArray.map { o -> (o.jsonObject["name"] as JsonPrimitive).content to (o.jsonObject["why"] as JsonPrimitive).content })
        val file = File((out["path"] as JsonPrimitive).content)
        val bytes = file.readBytes().toString(Charsets.ISO_8859_1)
        for (s in listOf("sEcReT", TIANDITU, "mbtiles")) assertFalse(s in bytes, s)
        assertEquals("none_to_hand_on", code(sender.run("basemap.source.export", """{"ids": ["3", "4"]}""")))

        val (theirs, teammate) = phone("theirs")
        theirs.add(map("x", "https://b.example.org/{z}/{x}/{y}"))
        val path = JsonPrimitive(file.path)
        val got = done(teammate.run("basemap.source.import", """{"path": $path}"""))
        assertEquals("""{"added":["图1"],"already":1,"broken":0,"need_key":["图1"]}""", got.toString())
        assertEquals(listOf("图x", "图1"), OwnMaps(File(dir, "theirs/keys")).list.map { it.name })
        // Again: nothing twice.
        assertEquals("""{"added":[],"already":2,"broken":0,"need_key":[]}""", done(teammate.run("basemap.source.import", """{"path": $path}""")).toString())
    }

    @Test
    fun anAddressThatMayHoldAKeyIsLookedAtFirst() {
        val (mine, sender) = phone("mine")
        mine.add(map("1", "https://a.example.org/{z}/{x}/{y}"))
        mine.add(map("2", "https://b.example.org/v1/9f8e7d6c5b4a39281706f5e4d3c2b1a0/{z}/{x}/{y}"))
        // Nobody named it: left out, and said.
        val out = done(sender.run("basemap.source.export"))
        assertEquals("""[{"name":"图2","why":"may_have_key"}]""", out["left_out"].toString())
        assertFalse("9f8e7d6c" in File((out["path"] as JsonPrimitive).content).readText())
        // Ticked by the user, who saw the address.
        assertEquals("""{"written":2,"left_out":[]}""", JsonObject(done(sender.run("basemap.source.export", """{"ids": ["1", "2"]}""")) - "path").toString())
    }

    @Test
    fun whatIsNoListLeavesTheMapsAsTheyAre() {
        val (maps, phone) = phone("p")
        maps.add(map("1", "https://a.example.org/{z}/{x}/{y}"))
        assertEquals("file_gone", code(phone.run("basemap.source.import", """{"path": "导入/没有.json"}""")))
        File(dir, "p/a.json").writeText("""{"type": "FeatureCollection", "features": []}""")
        assertEquals("not_a_list", code(phone.run("basemap.source.import", """{"path": "a.json"}""")))
        File(dir, "p/big.json").outputStream().use { out -> repeat(80) { out.write(ByteArray(64 * 1024) { 'x'.code.toByte() }) } }
        assertEquals("not_a_list", code(phone.run("basemap.source.import", """{"path": "big.json"}""")))
        assertEquals(1, maps.list.size)
        // Where it cannot be written, none are added.
        File(dir, "p/one.json").writeText("""{"format":"geocrew-basemaps","version":1,"maps":[{"name":"a","url":"https://z.example.org/{z}/{x}/{y}"}]}""")
        File(dir, "p/keys/maps.json").delete()
        File(dir, "p/keys/maps.json/x").mkdirs()
        assertEquals("not_kept", code(phone.run("basemap.source.import", """{"path": "one.json"}""")))
        assertEquals(1, maps.list.size)
    }

    private companion object {
        const val TIANDITU = "0123456789abcdef0123456789abcdef"
    }
}
