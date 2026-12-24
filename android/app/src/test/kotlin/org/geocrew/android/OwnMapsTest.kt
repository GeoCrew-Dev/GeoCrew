package org.geocrew.android

import java.io.File
import java.io.IOException
import java.io.InputStream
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

    private class Fetched(val code: Int, val text: String)

    private val asked = ArrayList<String>()
    private val logged = ArrayList<LogEntry>()

    private fun registry(maps: OwnMaps, answer: (String) -> Fetched): ActionRegistry = ActionRegistry(log = { logged += it }).also { r ->
        val net = object : MapNet {
            override fun <T> get(url: String, read: (code: Int, body: InputStream) -> T): T {
                asked += url
                return answer(url).let { read(it.code, it.text.byteInputStream()) }
            }
        }
        MapSourceActions(maps, r, { net }, PhoneMaps({ dir }) { probed(it) }).actions.forEach(r::register)
    }

    private var probed: (File) -> JsonObject = { throw IOException("not a raster") }

    private fun ActionRegistry.run(action: String, params: String): Outcome = runBlocking { invoke(Caller.AI, action, Json.parseToJsonElement(params).jsonObject) }
    private fun code(outcome: Outcome) = (outcome as? Outcome.Failed)?.code

    @Test
    fun aMapTilerMapIsAddedOnceItsKeyIsTaken() {
        val maps = OwnMaps(dir)
        var answer: () -> Fetched = { throw IOException("no net") }
        val registry = registry(maps) { answer() }
        val satellite = """{"name":"卫星","provider":"maptiler","map":"satellite"}"""
        assertEquals("no_key", code(registry.run("basemap.source.add", satellite)))
        assertEquals(0, asked.size)
        maps.offer(MapTiler.ID, listOf("goodkey123"))
        assertEquals("no_connection", code(registry.run("basemap.source.add", satellite)))
        for ((status, body, code) in listOf(Triple(403, "Invalid key", "key_refused"), Triple(401, "", "key_refused"), Triple(500, "{}", "no_answer"), Triple(200, "<html>", "no_answer"), Triple(404, "", "no_answer"))) {
            answer = { Fetched(status, body) }
            assertEquals(code, code(registry.run("basemap.source.add", satellite)), "$status")
        }
        assertEquals(emptyList(), maps.list)
        assertFalse(maps.hasKey(MapTiler.ID), "a key nobody took is not kept")
        answer = { Fetched(200, """{"tiles":["x"],"maxzoom":20,"attribution":""}""") }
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

    @Test
    fun thatAMapIsShiftedIsKeptAndSaidByHand() {
        val maps = OwnMaps(dir)
        val registry = registry(maps) { throw AssertionError("nobody is asked") }
        for (id in 1..2) assertIs<Outcome.Done>(registry.run("basemap.source.add", """{"id":"$id","name":"图$id","url":"https://a/{z}/{x}/{y}","credit":"甲"}"""))
        assertEquals(listOf(false, false), maps.list.map { it.shifted }, "off until somebody says so")
        assertIs<Outcome.Done>(registry.run("basemap.source.shifted", """{"id":"2","shifted":true}"""))
        assertEquals(listOf("1" to false, "2" to true), OwnMaps(dir).list.map { it.id to it.shifted }, "in their order, after a restart")
        assertEquals(1, Regex("\"gcj02\":true").findAll((registry.run("basemap.source.list", "{}") as Outcome.Done).output.toString()).count())
        assertEquals("not_found", code(registry.run("basemap.source.shifted", """{"id":"3","shifted":true}""")))
        assertIs<Outcome.Done>(registry.run("basemap.source.shifted", """{"id":"2","shifted":false}"""))
        assertEquals(listOf(false, false), OwnMaps(dir).list.map { it.shifted })
    }

    private val wms = """<WMS_Capabilities version="1.3.0"><Service><Title>地质图</Title></Service><Capability><Request><GetMap><Format>image/png</Format><DCPType><HTTP><Get>
        <OnlineResource xlink:href="https://geo.example.org/wms?token=serverOwn&amp;"/></Get></HTTP></DCPType></GetMap></Request><Layer><Title>全国</Title><CRS>EPSG:4490</CRS>
        <Layer><Name>a</Name><Title>地层</Title></Layer><Layer><Name>b</Name><Title>断层</Title></Layer><Layer><Name>c</Name><Title>坏的</Title></Layer></Layer><Layer><Name>x</Name><CRS>EPSG:2383</CRS></Layer></Capability></WMS_Capabilities>"""

    @Test
    fun aLayerOfAServiceIsListedAndAdded() {
        val maps = OwnMaps(dir)
        val registry = registry(maps) { url -> if ("SERVICE=WMTS" in url) Fetched(404, "") else Fetched(200, wms) }
        maps.offer("7", listOf("mine-123"))
        fun layers(more: String) = registry.run("basemap.service.layers", """{"url":"https://geo.example.org/x?tk={key}"$more}""")
        val listed = listedServiceLayers((layers(""","id":"7"""") as Outcome.Done).output as JsonObject)
        assertEquals(listOf("a", "b", "c", "x"), listed.map { it.name })
        assertEquals(listOf("全国"), listed[0].groups)
        assertEquals("grid" to listOf("EPSG:2383"), listed[3].let { it.why to it.crs })
        assertEquals(listOf(true, false, false), listOf("地层", "断", "全国 a b").map { listed[0].has(it.split(' ')) })
        assertEquals("https://geo.example.org/x?SERVICE=WMS&REQUEST=GetCapabilities&tk=mine-123", asked.single())
        assertEquals(1, listedServiceLayers((layers(""","id":"7","find":"断层"""") as Outcome.Done).output as JsonObject).size)
        assertEquals("not_shown", code(registry.run("basemap.source.add", """{"id":"7","name":"图","service":"https://geo.example.org/x?tk={key}","layer":"x"}""")))
        assertEquals("not_found", code(registry.run("basemap.source.add", """{"id":"7","name":"图","service":"https://geo.example.org/x?tk={key}","layer":"y"}""")))
        assertIs<Outcome.Done>(registry.run("basemap.source.add", """{"id":"7","name":"图","service":"https://geo.example.org/x?tk={key}","layer":"b"}"""))
        assertEquals(1, asked.size, "the service was not asked again")
        val map = maps.list.single()
        assertEquals("EPSG:4490" to "地质图", map.crs?.code to map.creditText)
        // Its own token and the user's key both go apart, and come back each in its place.
        assertFalse("mine-123" in text("maps.json") || "serverOwn" in text("maps.json"))
        val whole = map.tiles(maps.keysOf("7")).single()
        assertTrue("token=serverOwn" in whole && "tk=mine-123" in whole, whole)
        assertFalse("mine-123" in logged.toString() || "serverOwn" in logged.toString())
    }

    @Test
    fun whyAServiceIsNotReadIsToldApart() {
        val maps = OwnMaps(dir)
        var answers: (String) -> Fetched = { throw IOException("no net") }
        val registry = registry(maps) { answers(it) }
        fun why(url: String = "https://geo.example.org/x") = code(registry.run("basemap.service.layers", """{"url":"$url"}"""))
        assertEquals("not_https", why("http://geo.example.org/wms"))
        assertEquals("bad_address", why("https://geo.example.org/wms?key=abc"))
        assertEquals(0, asked.size)
        assertEquals("no_connection", why())
        for ((answer, code) in listOf(
            Fetched(401, "") to "key_refused", Fetched(403, wms) to "key_refused", Fetched(500, "") to "no_answer", Fetched(200, "<html/>") to "not_a_service",
            Fetched(200, "<ServiceExceptionReport/>") to "refused", Fetched(200, wms.dropLast(300)) to "broken", Fetched(200, "<Capabilities></Capabilities>") to "no_layers",
            Fetched(200, "<Capabilities><a b='" + "x".repeat(2_000_000)) to "broken",
        )) {
            answers = { answer }
            assertEquals(code, why(), answer.text.take(40))
            // Asked for the other kind too, a plain "nothing here" does not hide what the first said.
            answers = { url -> if ("SERVICE=WMTS" in url) Fetched(404, "") else answer }
            assertEquals(code, why(), answer.text.take(40))
        }
        answers = { url -> if ("SERVICE=WMTS" in url) Fetched(200, "<Capabilities><Contents><Layer><Identifier>a</Identifier></Layer></Contents></Capabilities>") else Fetched(200, "<ServiceExceptionReport/>") }
        assertNull(why(), "it is a WMTS")
    }

    @Test
    fun anAnswerThatNeverEndsIsCutOff() {
        val endless = object : InputStream() {
            override fun read() = 'x'.code
        }
        assertEquals(100, runCatching { OnlineMaps.Limited(endless, 100).use { s -> var n = 0; try { while (s.read() >= 0) n++ } catch (e: IOException) { return@use n }; n } }.getOrThrow())
    }

    @Test
    fun filesInTheGeoCrewFolderAreFoundAndAddedWhereTheyAre() {
        val registry = registry(OwnMaps(File(dir, "keys"))) { throw AssertionError("nobody is asked") }
        fun list() = ((registry.run("basemap.file.list", "{}") as Outcome.Done).output as JsonObject).toString()
        assertEquals("""{"files":[]}""", list())
        File("../core/project/src/test/resources/maps/deep.pmtiles").copyTo(File(dir, "底图/全国 1.PMTILES"))
        File(dir, "影像.tif").writeText("x")
        File(dir, ".hidden").mkdirs()
        File(dir, ".hidden/a.pmtiles").writeText("x")
        File(dir, "说明.txt").writeText("x")
        val listed = listedMapFiles(Json.parseToJsonElement(list()).jsonObject)
        assertEquals(listOf("底图/全国 1.PMTILES" to "全国 1", "影像.tif" to "影像"), listed.map { it.path to it.name })
        val maps = OwnMaps(File(dir, "keys"))
        val again = registry(maps) { throw AssertionError("nobody is asked") }
        assertIs<Outcome.Done>(again.run("basemap.source.add", """{"id":"1","name":"全国","file":"底图/全国 1.PMTILES"}"""))
        val map = maps.list.single()
        assertEquals(listOf("底图/全国 1.PMTILES", 7, "© 甲"), listOf(map.file, map.maxZoom, map.creditText))
        assertEquals(maps.list, OwnMaps(File(dir, "keys")).list)
        for ((name, body, code) in listOf(Triple("坏.pmtiles", "x", "file_damaged"), Triple("影像.tif", "x", "file_damaged"))) {
            File(dir, name).writeText(body)
            assertEquals(code, code(again.run("basemap.source.add", """{"name":"图","file":"$name"}""")), name)
        }
        assertEquals("file_gone", code(again.run("basemap.source.add", """{"name":"图","file":"没有.pmtiles"}""")))
        // A raster with no system says where it is nowhere; one with is taken as the probe has it.
        probed = { Json.parseToJsonElement("""{"bands":[{"type":"Byte"}],"pixel":[1,1]}""").jsonObject }
        assertEquals("file_grid", code(again.run("basemap.source.add", """{"name":"图","file":"影像.tif"}""")))
        probed = { Json.parseToJsonElement("""{"bands":[{"type":"Byte"}],"pixel":[1,1],"crs":{"name":"x"},"extent":[113,29,114,30]}""").jsonObject }
        assertIs<Outcome.Done>(again.run("basemap.source.add", """{"name":"图","file":"影像.tif"}"""))
        assertEquals(listOf(113.0, 29.0, 114.0, 30.0), maps.list.last().bounds)
        // Taken off the list, the file stays.
        assertIs<Outcome.Done>(again.run("basemap.source.remove", """{"id":"1"}"""))
        assertTrue(File(dir, "底图/全国 1.PMTILES").isFile)
    }
}
