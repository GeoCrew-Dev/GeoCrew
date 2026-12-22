package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.hypot
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.Routes
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The height tools over a DEM of millions of pixels, read in several blocks: 2100 by 2000 of 30 m in EPSG:32650, in decimetres.
@RunWith(AndroidJUnit4::class)
class BigRasterToolsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-big-raster")
    private val outside = File(context.filesDir, "outside-big-raster")
    private val journals = File(context.noBackupFilesDir, "journals-big-raster")
    private val locale = java.util.Locale.getDefault()
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
        NativeData.setup(context)
        for (f in listOf(root, outside, journals)) f.deleteRecursively()
        outside.mkdirs()
        val workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            RasterActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
        }
        val dem = TestRasters.make(File(outside, "大图.tif"), "Int16", WIDTH, HEIGHT, scale = 0.1) { c, l -> stored(c, l) }
        done(Workspace.CREATE, """{"name": "大图", "language": "zh"}""")
        done(RasterActions.ADD, """{"path": ${JsonPrimitive(dem.path)}}""")
    }

    @After
    fun tearDown() = java.util.Locale.setDefault(locale)

    // Hills that repeat every few hundred pixels either way, a spike, and no data here and there.
    private fun stored(c: Int, l: Int): Double =
        if ((c * 31 + l * 17) % 1009 == 0) TestRasters.NO_DATA else if (c == 1005 && l == 995) 30000.0 else 5000.0 + (c * 3) % 701 + (l * 7) % 1303

    private fun height(c: Int, l: Int): Double? = stored(c, l).takeIf { it != TestRasters.NO_DATA }?.let { it * 0.1 }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(action: String, params: String = "{}"): JsonObject =
        (run(action, params) as? Outcome.Done ?: error("$action: ${run(action, params)}")).output?.jsonObject ?: JsonObject(emptyMap())

    private fun made(layer: String): Map<String, JsonObject> =
        done(Workspace.FEATURES, """{"layer": "$layer"}""").getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("标记").jsonPrimitive.content }

    private fun JsonObject.number(key: String): Double? = getValue(key).jsonPrimitive.doubleOrNull

    // A layer of [kind] in the DEM's CRS holding the named [shapes] (GeoJSON).
    private fun layer(name: String, kind: String, shapes: Map<String, String>) {
        done(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "$kind", "srs": "EPSG:32650"}""")
        done(Workspace.FIELD_ADD, """{"layer": "$name", "name": "标记", "type": "string"}""")
        done(Editing.START, """{"layer": "$name"}""")
        for ((key, shape) in shapes) done(Editing.ADD, """{"layer": "$name", "geometry": $shape, "properties": {"标记": "$key"}}""")
        done(Editing.SAVE_ALL)
    }

    private fun at(column: Double, line: Double) = "[${400_000 + 30 * column}, ${4_400_000 - 30 * line}]"

    // The square of whole pixels from column [c0], line [l0] up to [c1], [l1].
    private fun square(c0: Int, l0: Int, c1: Int, l1: Int) =
        listOf(c0 to l0, c1 to l0, c1 to l1, c0 to l1, c0 to l0).joinToString(", ", "[", "]") { (c, l) -> at(c.toDouble(), l.toDouble()) }

    @Test
    fun areasOverWhereBlocksMeetAreCountedWholeAndMoreThanTheMostIsRefused() {
        // 400 by 300 pixels round where four blocks meet, with a hole; one overlapping it; a few pixels in the last corner.
        layer(
            "图斑", "field-polygon",
            mapOf(
                "跨块" to """{"type": "MultiPolygon", "coordinates": [[${square(800, 850, 1200, 1150)}, ${square(990, 990, 1010, 1010)}]]}""",
                "重叠" to """{"type": "MultiPolygon", "coordinates": [[${square(1100, 1100, 1300, 1250)}], [${square(5, 5, 7, 8)}]]}""",
                "角上" to """{"type": "MultiPolygon", "coordinates": [[${square(2096, 1998, 2100, 2000)}]]}""",
            ),
        )
        done(AnalysisActions.ZONAL, """{"layer": "图斑", "raster": "大图", "name": "统计"}""")
        val holes = { c: Int, l: Int -> c in 990..1009 && l in 990..1009 }
        val expected = mapOf(
            "跨块" to (850 until 1150).flatMap { l -> (800 until 1200).filterNot { holes(it, l) }.mapNotNull { height(it, l) } },
            "重叠" to (1100 until 1250).flatMap { l -> (1100 until 1300).mapNotNull { height(it, l) } } + (5 until 8).flatMap { l -> (5 until 7).mapNotNull { height(it, l) } },
            "角上" to (1998 until 2000).flatMap { l -> (2096 until 2100).mapNotNull { height(it, l) } },
        )
        val figures = made("统计")
        for ((name, heights) in expected) {
            val row = figures.getValue(name)
            assertEquals(heights.size.toDouble(), row.number("像元数"), name)
            assertEquals(heights.min(), row.number("最小值")!!, 1e-9, name)
            assertEquals(heights.max(), row.number("最大值")!!, 1e-9, name)
            assertEquals(heights.average(), row.number("平均值")!!, 1e-6, name)
        }
        assertTrue(expected.getValue("跨块").size > 50_000, "more than were read one by one")

        // All of it is 4.2 million pixels.
        layer("全部", "field-polygon", mapOf("全" to """{"type": "MultiPolygon", "coordinates": [[${square(0, 0, WIDTH, HEIGHT)}]]}"""))
        assertEquals(AnalysisActions.TOO_MANY, (run(AnalysisActions.ZONAL, """{"layer": "全部", "raster": "大图"}""") as Outcome.Failed).code)
    }

    @Test
    fun reliefRoundPointsNearWhereBlocksMeetTakesThePixelsOfAllOfThem() {
        // By the four blocks' corner (the spike within reach), at the raster's corner, and far from both.
        val places = mapOf("块角" to (1000.2 to 1000.7), "图角" to (0.1 to 0.1), "远处" to (2050.5 to 60.5))
        layer("测点", "field-point", places.mapValues { (_, p) -> """{"type": "Point", "coordinates": ${at(p.first, p.second)}}""" })
        done(AnalysisActions.RELIEF, """{"layer": "测点", "raster": "大图", "metres": 6000, "name": "起伏"}""")
        val figures = made("起伏")
        for ((name, p) in places) {
            // 200 pixels on the ground, a little less on the grid: its scale here is 0.9996 to 0.9998. The pixels surely
            // within, and those that may be: what is found lies between their figures.
            fun within(radius: Double) =
                (0 until HEIGHT).flatMap { l -> (0 until WIDTH).filter { c -> hypot(c + 0.5 - p.first, l + 0.5 - p.second) <= radius }.mapNotNull { height(it, l) } }
            val surely = within(199.9)
            val maybe = within(200.0)
            val low = figures.getValue(name).number("最低高程")!!
            val high = figures.getValue(name).number("最高高程")!!
            assertTrue(low in maybe.min() - 1e-9..surely.min() + 1e-9, "$name: $low, not ${maybe.min()} to ${surely.min()}")
            assertTrue(high in surely.max() - 1e-9..maybe.max() + 1e-9, "$name: $high, not ${surely.max()} to ${maybe.max()}")
        }
        assertEquals(3000.0, figures.getValue("块角").number("最高高程")!!, 1e-9, "the spike")
    }

    @Test
    fun aWayAcrossWhereBlocksMeetIsTheQuickestOverTheWholeWindowAndTooWideAWindowIsRefused() {
        layer("起止", "field-point", linkedMapOf("起" to point(980.5, 980.5), "止" to point(1150.5, 1120.5)))
        done(AnalysisActions.ROUTE, """{"layer": "起止", "raster": "大图", "name": "路线"}""")
        val row = done(Workspace.FEATURES, """{"layer": "路线"}""").getValue("features").jsonArray.single().jsonObject.getValue("properties").jsonObject
        // The window by hand: 171 by 141 pixels round the two, widened by 85 and 70 each way. The heights straight from the
        // numbers the DEM was made of; a pixel is 30 m over the grid's scale here, 0.99973 by the distance from 117° E.
        val left = 980 - 85
        val top = 980 - 70
        val width = 171 + 2 * 85
        val heights = DoubleArray(width * (141 + 2 * 70)) { i -> height(left + i % width, top + i / width) ?: Double.NaN }
        assertTrue(heights.size > 50_000, "more than were read one by one")
        val (_, minutes) = Routes(heights, width, 30 / 0.99973, 30 / 0.99973).quickest(70 * width + 85, (70 + 140) * width + 85 + 170)!!
        assertEquals(minutes, row.number("分钟")!!, minutes * 1e-3)

        layer("对角", "field-point", linkedMapOf("起" to point(10.5, 10.5), "止" to point(2090.5, 1990.5)))
        assertEquals(AnalysisActions.TOO_MANY, (run(AnalysisActions.ROUTE, """{"layer": "对角", "raster": "大图"}""") as Outcome.Failed).code)
    }

    private fun point(column: Double, line: Double) = """{"type": "Point", "coordinates": ${at(column, line)}}"""

    private companion object {
        const val WIDTH = 2100
        const val HEIGHT = 2000
    }
}
