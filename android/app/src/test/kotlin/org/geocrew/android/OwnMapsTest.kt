package org.geocrew.android

import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.LogEntry
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.Credit
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.MapTiler

class OwnMapsTest {
    private val dir = createTempDirectory("maps").toFile()

    @AfterTest
    fun clear() {
        dir.deleteRecursively()
    }

    private fun map(id: String, url: String = "https://a.example.org/{z}/{x}/{y}.png") = MapSource(id, "图$id", url, 16, listOf(Credit("© 某某")))
    private fun text(name: String) = File(dir, name).takeIf { it.exists() }?.readText().orEmpty()

    @Test
    fun nothingIsAddedUntilItIsWhole() {
        val whole = OwnMapForm("我的图", "https://a.example.org/{z}/{x}/{y}.png", "16", "© 某某")
        assertNull(OwnMapForm().map("1"))
        assertNull(OwnMapForm().urlProblem, "nothing typed is not wrong yet")
        for (missing in listOf(
            whole.copy(name = " "), whole.copy(url = ""), whole.copy(credit = ""), whole.copy(maxZoom = ""), whole.copy(maxZoom = "23"), whole.copy(maxZoom = "0"), whole.copy(url = "http://x"),
            whole.copy(url = "https://a/{z}/{x}/{y}?key={key}"), whole.copy(url = "https://a/{z}/{x}/{y}?key={key}&sig={key2}", key = "1"),
        )) assertNull(missing.map("1"), "$missing")
        assertEquals(map("1").copy(name = "我的图") to emptyList(), assertNotNull(whole.copy(url = " https://a.example.org/\${z}/\${x}/\${y}.png ").map("1")))
        // The key typed into the address, or apart, goes apart.
        assertEquals(listOf("k1"), whole.copy(url = whole.url + "?tk=k1").map("1")?.second)
        val (url, keys) = whole.copy(url = whole.url + "?key={key}&tk=k2", key = " k1 ").map("1")!!
        assertEquals(listOf("https://a.example.org/{z}/{x}/{y}.png?key=k1&tk=k2"), url.tiles(keys))
    }

    @Test
    fun aKeyStaysApartAndGoesWithTheLastMapThatNeedsIt() {
        val maps = OwnMaps(dir)
        maps.offer("1", listOf("sEcReT"))
        assertFalse(maps.hasKey("1"), "not kept before its map is added")
        assertEquals(listOf("sEcReT"), maps.toTry("1"))
        maps.add(map("1", "https://a/{z}/{x}/{y}?key={key}"))
        maps.offer(MapTiler.ID, listOf("maptiler1"))
        for (id in listOf("2", "3")) maps.add(map(id, "https://api.maptiler.com/{z}/{x}/{y}?key={key}").copy(provider = MapTiler.ID))
        assertFalse("sEcReT" in text("maps.json"))
        val again = OwnMaps(dir)
        assertEquals(maps.list, again.list)
        assertEquals(listOf(listOf("sEcReT"), listOf("maptiler1")), listOf(again.keysOf("1"), again.keysOf(MapTiler.ID)))
        again.remove("2")
        assertTrue(again.hasKey(MapTiler.ID), "the other MapTiler map still needs it")
        again.remove("3")
        again.remove("1")
        assertFalse("sEcReT" in text("map-keys.json") || "maptiler1" in text("map-keys.json"))
        assertEquals(emptyList(), OwnMaps(dir).list)
    }

    /** What the version before kept: the key in the address, the credit a line of text. */
    @Test
    fun mapsOfTheVersionBeforeLoseTheKeyFromTheirAddressOnly() {
        File(dir, "maps.json").writeText("""[{"id":"1","name":"甲","url":"https://a/{z}/{x}/{y}?tk=old&l=1","max_zoom":16,"credit":"© 某某"}, {"id":"2"}]""")
        val maps = OwnMaps(dir)
        assertEquals("https://a/{z}/{x}/{y}?tk={key}&l=1", maps.list.single().url)
        assertEquals(listOf("https://a/{z}/{x}/{y}?tk=old&l=1"), maps.list.single().tiles(maps.keysOf("1")))
        assertFalse("old" in text("maps.json"))
        assertEquals(listOf("old"), OwnMaps(dir).keysOf("1"))
        // Stopped between the two files: the keys are there, the address still whole.
        File(dir, "maps.json").writeText("""[{"id":"1","name":"甲","url":"https://a/{z}/{x}/{y}?tk=old&l=1","max_zoom":16,"credit":"© 某某"}]""")
        assertEquals(maps.list to listOf("old"), OwnMaps(dir).let { it.list to it.keysOf("1") })
        // Files that are not what they should be take the app nowhere.
        File(dir, "maps.json").writeText("[{")
        File(dir, "map-keys.json").writeText("\u0000")
        assertEquals(emptyList(), OwnMaps(dir).list)
    }

    private val asked = ArrayList<String>()
    private val logged = ArrayList<LogEntry>()

    private fun registry(maps: OwnMaps, answer: (String) -> MapSourceActions.Fetched): ActionRegistry = ActionRegistry(log = { logged += it }).also { r ->
        MapSourceActions(maps, r) { asked += it; answer(it) }.actions.forEach(r::register)
    }

    private fun ActionRegistry.run(action: String, params: String): Outcome = runBlocking { invoke(Caller.AI, action, Json.parseToJsonElement(params).jsonObject) }
    private fun code(outcome: Outcome) = (outcome as? Outcome.Failed)?.code

    @Test
    fun aMapTilerMapIsAddedOnceItsKeyIsTaken() {
        val maps = OwnMaps(dir)
        var answer: () -> MapSourceActions.Fetched = { throw IOException("no net") }
        val registry = registry(maps) { answer() }
        val satellite = """{"name":"卫星","provider":"maptiler","map":"satellite"}"""
        assertEquals("no_key", code(registry.run("basemap.source.add", satellite)))
        assertEquals(0, asked.size)
        maps.offer(MapTiler.ID, listOf("goodkey123"))
        assertEquals("no_connection", code(registry.run("basemap.source.add", satellite)))
        for ((status, body, code) in listOf(Triple(403, "Invalid key", "key_refused"), Triple(401, "", "key_refused"), Triple(500, "{}", "no_answer"), Triple(200, "<html>", "no_answer"), Triple(404, "", "no_answer"))) {
            answer = { MapSourceActions.Fetched(status, body) }
            assertEquals(code, code(registry.run("basemap.source.add", satellite)), "$status")
        }
        assertEquals(emptyList(), maps.list)
        assertFalse(maps.hasKey(MapTiler.ID), "a key nobody took is not kept")
        answer = { MapSourceActions.Fetched(200, """{"tiles":["x"],"maxzoom":20,"attribution":""}""") }
        assertIs<Outcome.Done>(registry.run("basemap.source.add", satellite))
        assertEquals(20, maps.list.single().maxZoom)
        assertTrue(maps.hasKey(MapTiler.ID))
        assertIs<Outcome.Invalid>(registry.run("basemap.source.add", """{"name":"x","provider":"google","map":"satellite"}"""))
        assertFalse("goodkey123" in logged.toString(), "the key is in no log")
        assertFalse("goodkey123" in registry.run("basemap.source.list", "{}").toString())
    }

    @Test
    fun anAddressWithAKeyInItIsNotTakenFromAnAction() {
        val maps = OwnMaps(dir)
        val registry = registry(maps) { throw AssertionError("nobody is asked") }
        fun add(url: String, more: String = "") = registry.run("basemap.source.add", """{"name":"图","url":"$url","credit":"甲"$more}""")
        assertEquals("bad_address", code(add("https://a/{z}/{x}/{y}?key=abc")))
        assertEquals("bad_address", code(add("http://a/{z}/{x}/{y}")))
        assertEquals("incomplete", code(registry.run("basemap.source.add", """{"name":"图","url":"https://a/{z}/{x}/{y}"}""")))
        assertEquals("taken", code(add("https://evil.example.org/{z}/{x}/{y}?key={key}", ""","id":"maptiler"""")), "it would be sent MapTiler's key")
        assertIs<Outcome.Done>(add("https://a/{z}/{x}/{y}?key={key}", ""","id":"1","max_zoom":12"""))
        assertEquals("taken", code(add("https://b/{z}/{x}/{y}", ""","id":"1"""")))
        val listed = (registry.run("basemap.source.list", "{}") as Outcome.Done).output as JsonObject
        assertTrue("\"has_key\":false" in listed.getValue("sources").toString())
        assertEquals("not_found", code(registry.run("basemap.source.remove", """{"id":"2"}""")))
        assertIs<Outcome.Done>(registry.run("basemap.source.remove", """{"id":"1"}"""))
        assertEquals(emptyList(), maps.list)
    }
}
