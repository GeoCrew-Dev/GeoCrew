package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Beijing 1954 in the places PROJ's database knows it: the shifts are EPSG:15936 (Ordos), 15921 (the Tarim), 15920 (the Pearl
 * River mouth), 15935 (the Beibu Gulf) and 15919 (the Yellow Sea), reckoned here by hand from Krassowsky's ellipsoid to WGS 84's.
 */
@RunWith(AndroidJUnit4::class)
class Beijing54LayersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-beijing")
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        val journals = File(context.noBackupFilesDir, "journals-beijing")
        for (dir in listOf(root, journals)) dir.deleteRecursively()
        root.mkdirs()
        val workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
        }
    }

    private fun done(action: String, params: String = "{}"): JsonObject = runBlocking {
        registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject).let { it as? Outcome.Done ?: error(it.toString()) }.output.jsonObject
    }

    /** (longitude, latitude) on Beijing 1954 moved by the shifts [t], turned [rz] seconds (position vector) and stretched [ds] parts in a million. */
    private fun byHand(at: Pair<Double, Double>, t: List<Double>, rz: Double = 0.0, ds: Double = 0.0): Pair<Double, Double> {
        val (l, b) = Math.toRadians(at.first) to Math.toRadians(at.second)
        val (a, f) = 6378245.0 to 1 / 298.3
        val e = f * (2 - f)
        val n = a / sqrt(1 - e * sin(b) * sin(b))
        val (x, y, z) = Triple(n * cos(b) * cos(l), n * cos(b) * sin(l), n * (1 - e) * sin(b))
        val r = Math.toRadians(rz / 3600)
        val m = 1 + ds * 1e-6
        val (x2, y2, z2) = Triple(t[0] + m * (x - r * y), t[1] + m * (r * x + y), t[2] + m * z)
        val (a2, f2) = 6378137.0 to 1 / 298.257223563
        val e2 = f2 * (2 - f2)
        val p = hypot(x2, y2)
        var lat = atan2(z2, p * (1 - e2))
        repeat(9) { lat = atan2(z2 + e2 * a2 / sqrt(1 - e2 * sin(lat) * sin(lat)) * sin(lat), p) }
        return Math.toDegrees(atan2(y2, x2)) to Math.toDegrees(lat)
    }

    private val known = listOf(
        (108.5 to 37.5) to byHand(108.5 to 37.5, listOf(11.911, -154.833, -80.079)),
        (82.0 to 39.0) to byHand(82.0 to 39.0, listOf(15.8, -154.4, -82.3)),
        (114.0 to 21.0) to byHand(114.0 to 21.0, listOf(31.4, -144.3, -74.8), 0.814, -0.38),
        (108.5 to 20.0) to byHand(108.5 to 20.0, listOf(18.0, -136.8, -73.7), 0.814, -0.38),
        (122.0 to 35.0) to byHand(122.0 to 35.0, listOf(15.53, -113.82, -41.38), 0.814, -0.38),
    )

    @Test
    fun inThePlacesItIsKnownItLiesWithTheImagery() {
        for ((old, expected) in known) for (to in listOf("EPSG:4490", "EPSG:4326", "EPSG:4610")) {
            val (x, y) = Crs.transform("EPSG:4214", to, doubleArrayOf(old.first, old.second)).toList()
            // 1e-7 degrees is a centimetre; without the shifts it is some fifty metres off.
            assertTrue(abs(x - expected.first) < 2e-7 && abs(y - expected.second) < 2e-7, "$old to $to: $x, $y, not $expected")
            val back = Crs.transform(to, "EPSG:4214", doubleArrayOf(x, y))
            assertTrue(abs(back[0] - old.first) < 1e-8 && abs(back[1] - old.second) < 1e-8, "$old comes back: ${back.toList()}")
        }
        // Everywhere else as it was, and what lies on both sides is moved each by its own.
        val both = Crs.transform("EPSG:4214", "EPSG:4490", doubleArrayOf(116.39, 39.91, 108.5, 37.5, 110.5, 37.5))
        assertEquals(listOf(116.39, 39.91), both.take(2))
        assertEquals(known[0].second.first, both[2], 2e-7)
        assertEquals(listOf(110.5, 37.5), both.drop(4))
        // As ArcGIS writes it, and in a zone.
        val esri = """GEOGCS["GCS_Beijing_1954",DATUM["D_Beijing_1954",SPHEROID["Krasovsky_1940",6378245.0,298.3]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]"""
        assertEquals(known[0].second.first, Crs.transform(esri, "EPSG:4490", doubleArrayOf(108.5, 37.5))[0], 2e-7)
        val zone = Crs.transform("EPSG:4214", "EPSG:2433", doubleArrayOf(108.5, 37.5))
        assertEquals(known[0].second.second, Crs.transform("EPSG:2433", "EPSG:4490", zone)[1], 2e-7)
        // What Xian 1980 and New Beijing do is as it was.
        for (rough in listOf("EPSG:4610", "EPSG:4555")) assertEquals(listOf(108.5, 37.5), Crs.transform(rough, "EPSG:4490", doubleArrayOf(108.5, 37.5)).toList())
    }

    private fun importLine(name: String, vararg at: Pair<Double, Double>): JsonObject {
        val file = File(root, "$name.gpkg")
        VectorDataset.create(file.path, "GPKG").use { ds ->
            ds.createLayer(name, "LINESTRING", "EPSG:4214", """[{"name": "n", "type": "integer"}]""")
            ds.add(name, """{"geometry": {"type": "LineString", "coordinates": ${at.joinToString(prefix = "[", postfix = "]") { "[${it.first}, ${it.second}]" }}}, "properties": {"n": 1}}""")
        }
        return done(ImportActions.IMPORT, """{"path": "${file.path}"}""")
    }

    private fun figures(o: JsonObject) = listOf(ImportActions.ROUGH, ImportActions.BEIJING_TORN, ImportActions.BEIJING_METRES).map { o.getValue(it).jsonPrimitive.content }

    @Test
    fun whatLiesAcrossTheEdgeIsSaid() {
        done(Workspace.CREATE, """{"name": "北京54", "language": "zh"}""")
        assertEquals(listOf("0", "0", "1"), figures(importLine("盆地里", 108.0 to 36.0, 109.0 to 37.0)))
        assertEquals(listOf("0", "1", "0"), figures(importLine("跨边界", 109.9 to 36.0, 110.1 to 36.0)))
        assertEquals(listOf("1", "0", "0"), figures(importLine("外面", 116.0 to 40.0, 116.1 to 40.0)))
        // The converting tool says the same: torn and still an estimate, neither, and an estimate.
        fun said(layer: String) = done(AnalysisActions.REPROJECT, """{"layer": "$layer", "srs": "EPSG:4490"}""").let { o -> listOf("estimate", "torn").map { o[it]?.jsonPrimitive?.content == "true" } }
        assertEquals(listOf(true, true), said("跨边界"))
        assertEquals(listOf(false, false), said("盆地里"))
        assertEquals(listOf(true, false), said("外面"))
    }
}
