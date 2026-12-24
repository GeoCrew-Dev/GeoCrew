package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.LongWork
import org.geocrew.nativelib.GeoCrewNative
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The raster tools (第 9 项). The numbers expected are what GDAL 3.13.3's command line (gdaldem, gdalwarp, gdal_viewshed,
 * gdal raster fill-nodata) and numpy make of the same raster on a computer: 120 by 99 pixels of 30 m, the height at column
 * c, line l 1000 + 7c mod 50 + 3l + ((c - 60)² + (l - 50)²) div 20.
 */
@RunWith(AndroidJUnit4::class)
class RasterToolsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-rastertools")
    private val journals = File(context.noBackupFilesDir, "journals-rastertools")
    private lateinit var folder: File
    private val locale = java.util.Locale.getDefault()
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace
    private var free = Long.MAX_VALUE

    // What happens while the registry's lock is let go.
    private var meanwhile: () -> Unit = {}

    @Before
    fun setUp() {
        java.util.Locale.setDefault(java.util.Locale.CHINA)
        NativeData.setup(context)
        for (dir in listOf(root, journals)) dir.deleteRecursively()
        root.mkdirs()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry()
        val aside = object : org.geocrew.core.action.Aside by registry {
            override fun <T> aside(block: () -> T): T = registry.aside { block().also { meanwhile() } }
        }
        workspace.actions.forEach(registry::register)
        RasterActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(registry::register)
        RasterTools(workspace, aside = aside, freeSpace = { free }) { Probe.inspect(context, it.path) }.actions.forEach(registry::register)
        done(Workspace.CREATE, """{"name": "栅格", "language": "zh"}""")
        folder = workspace.current!!.folder
        add("DEM") { c, l -> height(c, l) }
    }

    @After
    fun tearDown() = java.util.Locale.setDefault(locale)

    private fun height(c: Int, l: Int): Double = 1000.0 + (c * 7) % 50 + l * 3 + ((c - 60) * (c - 60) + (l - 50) * (l - 50)) / 20

    private fun add(name: String, type: String = "Float32", width: Int = 120, height: Int = 99, transform: String = TestRasters.UP, scale: Double? = null, noData: String = "-9999", stored: (Int, Int) -> Double): File {
        val file = TestRasters.make(File(folder, "$name.tif"), type, width, height, transform, scale, noData = noData, stored = stored)
        done(RasterActions.ADD, """{"path": ${JsonPrimitive(file.path)}, "name": "$name"}""")
        return file
    }

    // [file] says nothing any more of a number for no data.
    private fun none(file: File) = GeoCrewNative.run(arrayOf("raster", "edit", "--nodata", "none", file.path))

    private fun run(action: String, params: String = "{}", work: LongWork? = null): Outcome =
        runBlocking(LongWork.current.asContextElement(work)) { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(action: String, params: String = "{}"): JsonObject =
        run(action, params).let { (it as? Outcome.Done ?: error("$action: $it")).output?.let { o -> o as? JsonObject } ?: JsonObject(emptyMap()) }

    private fun code(action: String, params: String): String = (run(action, params) as Outcome.Failed).code

    private fun layer(name: String, kind: String, vararg shapes: String, srs: String = "EPSG:32650") {
        done(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "$kind", "srs": "$srs"}""")
        done(Workspace.FIELD_ADD, """{"layer": "$name", "name": "厚度", "type": "real"}""")
        done(Editing.START, """{"layer": "$name"}""")
        shapes.forEachIndexed { i, shape -> done(Editing.ADD, """{"layer": "$name", "geometry": $shape, "properties": {"厚度": ${if (i == 2) "null" else "${i + 1}"}}}""") }
        done(Editing.SAVE_ALL)
    }

    /** The raster a tool made, read back: its size and, by [at], its numbers. */
    private inner class Read(val name: String) {
        val file = assertNotNull(workspace.current!!.rasters.firstOrNull { it.name == name }, "raster $name").file
        private val grid = rasterGrid(workspace.current!!.rasters.first { it.name == name })
        val size = grid.width to grid.height
        val transform = grid.transform
        private val block = readWindow(workspace.current!!.rasters.first { it.name == name }, grid, 0, 0, grid.width, grid.height)
        fun at(c: Int, l: Int): Double? = block[c, l].takeUnless { it.isNaN() }
        val all = (0 until grid.height).flatMap { l -> (0 until grid.width).mapNotNull { c -> at(c, l) } }
    }

    private fun tool(id: String, params: String): Read = Read(done(id, params).also { assertEquals(true, it.getValue(RasterTools.RASTER).jsonPrimitive.booleanOrNull) }.getValue(ToolResult.LAYER).jsonPrimitive.content)

    private fun assertAt(expected: List<Double?>, made: Read, within: Double) =
        listOf(0 to 0, 10 to 10, 60 to 50, 119 to 98, 77 to 31).forEachIndexed { i, (c, l) ->
            if (expected[i] == null) assertNull(made.at(c, l), "$c, $l") else assertEquals(expected[i]!!, assertNotNull(made.at(c, l), "$c, $l"), within, "$c, $l")
        }

    @Test
    fun theGroundsShapeIsAsGdaldemHasIt() {
        val before = File(folder, "DEM.tif").readBytes()
        fun check(id: String, params: String, within: Double, mean: Double, vararg expected: Double) {
            val made = tool(id, params)
            assertEquals(120 to 99, made.size)
            assertEquals(11_880, made.all.size, id)
            assertEquals(mean, made.all.average(), within, id)
            assertAt(expected.toList(), made, within)
        }
        check(RasterTools.SLOPE, """{"raster": "DEM"}""", 0.001, 19.33763, 3.9311, 4.26269, 14.2442, 18.9623, 16.6046)
        check(RasterTools.ASPECT, """{"raster": "DEM"}""", 0.001, 236.4868, 194.036, 243.435, 293.199, 320.906, 277.224)
        check(RasterTools.ROUGHNESS, """{"raster": "DEM"}""", 0.001, 28.21406, 5.0, 6.0, 20.0, 29.0, 20.0)
        check(RasterTools.TPI, """{"raster": "DEM"}""", 0.001, -0.0739899, -0.375, 0.0, 0.0, 4.875, -0.125)
        check(RasterTools.TRI, """{"raster": "DEM"}""", 0.001, 34.95034, 5.19615, 5.47723, 18.6548, 29.8496, 21.8403)
        check(RasterTools.HILLSHADE, """{"raster": "DEM", "azimuth": 315, "altitude": 45, "exaggeration": 1}""", 0.51, 182.9628, 174.0, 184.0, 216.0, 229.0, 214.0)
        // In percent it is a hundred times the tangent.
        assertEquals(100 * kotlin.math.tan(Math.toRadians(14.2442)), tool(RasterTools.SLOPE, """{"raster": "DEM", "unit": "percent", "name": "百分比"}""").at(60, 50)!!, 0.01)
        assertTrue(before.contentEquals(File(folder, "DEM.tif").readBytes()), "what it is given stays as it was")
        assertEquals(setOf("DEM", "DEM_坡度图", "DEM_坡向图", "DEM_起伏图", "DEM_高低位置图", "DEM_崎岖程度图", "DEM_山体阴影图", "百分比"), workspace.current!!.rasters.map { it.name }.toSet())
        assertTrue(folder.list()!!.none { it.startsWith(".geocrew-raster") }, "nothing is left on the way")
    }

    /** Heights kept in decimetres: taken as metres, the ground would be ten times as steep. */
    @Test
    fun heightsAreTakenInTheirRealNumbers() {
        add("分米", "Int16", scale = 0.1) { c, l -> height(c, l) * 10 }
        assertAt(listOf(3.9311, 4.26269, 14.2442, 18.9623, 16.6046), tool(RasterTools.SLOPE, """{"raster": "分米"}"""), 0.001)
        assertEquals(height(5, 7), tool(RasterTools.CALC, """{"raster": "分米", "formula": "A"}""").at(5, 7))
    }

    /** By gdal raster clip --like: 1774 pixels, those the edges touch too. */
    @Test
    fun aRasterIsCutAlongAreasAndHasNoDataOutsideThem() {
        val ring = "[400307, 4399700], [402101, 4399650], [401200, 4398011], [400307, 4399700]"
        layer("矿区", "field-polygon", """{"type": "Polygon", "coordinates": [[$ring]]}""")
        val cut = tool(RasterTools.CLIP, """{"raster": "DEM", "area": "矿区", "name": "矿区高程"}""")
        assertEquals(1774, cut.all.size)
        assertEquals(height(30, 30), cut.at(20, 20), "where it was: 10 columns and 10 lines further on")
        assertNull(cut.at(0, cut.size.second - 1), "outside the triangle")
        // The rectangle round it whole.
        val box = tool(RasterTools.CLIP, """{"raster": "DEM", "area": "矿区", "only_box": true, "name": "方框"}""")
        assertEquals(box.size.first * box.size.second, box.all.size)
        // One without a number for no data: outside is not a height of 0.
        none(add("没写空值", "Int16") { c, l -> height(c, l) })
        val bare = tool(RasterTools.CLIP, """{"raster": "没写空值", "area": "矿区", "name": "裁出来的"}""")
        assertEquals(1774, bare.all.size)
        assertTrue(bare.all.min() > 1000)
        // Areas in longitude and latitude, somewhere else altogether.
        layer("外省", "field-polygon", """{"type": "Polygon", "coordinates": [[[100, 30], [100.1, 30], [100.1, 30.1], [100, 30]]]}""", srs = "EPSG:4326")
        assertEquals(RasterTools.APART, code(RasterTools.CLIP, """{"raster": "DEM", "area": "外省"}"""))
        // Far bigger than the raster: what is made is no bigger than the raster.
        layer("全县", "field-polygon", """{"type": "Polygon", "coordinates": [[[300000, 4300000], [500000, 4300000], [500000, 4500000], [300000, 4500000], [300000, 4300000]]]}""")
        assertEquals(120 to 99, tool(RasterTools.CLIP, """{"raster": "DEM", "area": "全县", "name": "整个"}""").size)
    }

    @Test
    fun pixelsMadeBiggerTakeTheMeanOfThoseTheyCover() {
        val made = tool(RasterTools.RESIZE, """{"raster": "DEM", "metres": 90}""")
        assertEquals(40 to 33, made.size)
        // By numpy, nine pixels each.
        assertEquals(1304.0, made.at(0, 0)!!, 0.001)
        assertEquals(1213.55556, made.at(5, 7)!!, 0.001)
        assertEquals(1595.22222, made.at(39, 32)!!, 0.001)
        // Kinds are not averaged into others: 1 and 9 give no 5.
        add("分类", "Int16") { c, _ -> if (c % 3 == 0) 1.0 else 9.0 }
        assertEquals(setOf(9.0), tool(RasterTools.RESIZE, """{"raster": "分类", "metres": 90, "method": "mode"}""").all.toSet())
    }

    /** By gdalwarp -t_srs EPSG:4326 -r bilinear. */
    @Test
    fun aRasterGoesToAnotherCrsAndIsRefusedForItsOwn() {
        val made = tool(RasterTools.REPROJECT, """{"raster": "DEM", "srs": "EPSG:4326"}""")
        assertEquals(132 to 85, made.size)
        assertEquals(115.8328481, made.transform[0], 1e-6)
        assertEquals(1271.977, made.all.average(), 0.05)
        assertNull(made.at(0, 0), "the corner has no data")
        assertEquals(RasterTools.SAME_CRS, code(RasterTools.REPROJECT, """{"raster": "DEM", "srs": "EPSG:32650"}"""))
        assertEquals(AnalysisActions.UNKNOWN_CRS, code(RasterTools.REPROJECT, """{"raster": "DEM", "srs": "EPSG:1"}"""))
    }

    @Test
    fun rastersAreJoinedAndTheTopmostShowsWhereTheyOverlap() {
        // To the east of the DEM, 20 columns over it, with a gap in the overlap, in whole numbers and no data of its own kind.
        add("东", "Int16", width = 60, height = 99, transform = "403000, 30, 0, 4400000, 0, -30", noData = "-1") { c, l -> if (c == 5 && l == 5) -1.0 else 77.0 }
        val made = tool(RasterTools.MOSAIC, """{"rasters": ["DEM", "东"]}""")
        assertEquals(160 to 99, made.size)
        assertEquals(height(99, 5), made.at(99, 5))
        assertEquals(77.0, made.at(100, 5), "the one on top")
        assertEquals(height(105, 5), made.at(105, 5), "through its gap")
        assertEquals(77.0, made.at(159, 98))
        assertEquals(160 * 99, made.all.size)
        // One in another CRS is taken into the first's.
        done(RasterTools.REPROJECT, """{"raster": "东", "srs": "EPSG:4326", "name": "东 度"}""")
        done(RasterActions.MOVE, """{"name": "DEM", "to": 0}""")
        val mixed = tool(RasterTools.MOSAIC, """{"rasters": ["东 度", "DEM"], "name": "混着"}""")
        // Turned a little, the other reaches further north: the DEM's lines are so many down now, and its numbers its own.
        val down = Math.round((mixed.transform[3] - 4_400_000) / 30).toInt()
        assertEquals(4_400_000.0 + 30 * down, mixed.transform[3], 1e-6, "on the DEM's own pixels")
        for (c in listOf(0, 57, 110)) assertEquals(height(c, 40), mixed.at(c, 40 + down))
        assertEquals(77.0, mixed.at(140, 40 + down))
        assertEquals(AnalysisActions.OUT_OF_RANGE, code(RasterTools.MOSAIC, """{"rasters": ["DEM", "DEM"]}"""))
    }

    @Test
    fun theCalculatorGoesPixelByPixelOnTheFirstsPixels() {
        // By numpy: 4132 pixels are over 1300.
        val high = tool(RasterTools.CALC, """{"raster": "DEM", "formula": "if(A > 1300, 1, 0)", "name": "高处"}""")
        assertEquals(4132, high.all.count { it == 1.0 })
        assertEquals(11_880, high.all.size)
        assertEquals(91.1352, tool(RasterTools.CALC, """{"raster": "DEM", "formula": "(A - 1000) * 0.3048"}""").at(5, 7)!!, 0.0001)
        // The other lies on other pixels: 60 m ones, two by two of the DEM's under each.
        add("粗", width = 60, height = 50, transform = "400000, 60, 0, 4400000, 0, -60") { _, _ -> 100.0 }
        val less = tool(RasterTools.CALC, """{"raster": "DEM", "b": "粗", "formula": "A - B", "name": "差"}""")
        assertEquals(height(30, 30) - 100, less.at(30, 30)!!, 0.001)
        assertEquals(120 to 99, less.size)
        // Without data stays without, and a gap can be filled.
        add("有洞") { c, l -> if (c == 3 && l == 3) TestRasters.NO_DATA else 1.0 }
        val gap = tool(RasterTools.CALC, """{"raster": "DEM", "b": "有洞", "formula": "A * B", "name": "乘"}""")
        assertNull(gap.at(3, 3))
        assertEquals(11_879, gap.all.size)
        assertEquals(-5.0, tool(RasterTools.CALC, """{"raster": "有洞", "formula": "fill(A, -5)", "name": "补"}""").at(3, 3))
        for ((formula, why) in listOf(
            "A - B" to RasterTools.RASTER_NOT_GIVEN, "1 + 1" to RasterTools.NO_RASTER_IN_IT, "A +" to "formula_unexpected", "高程 * 2" to "formula_unknown_name", "if(A, 1)" to "formula_arguments", "A / 0" to RasterTools.ALL_EMPTY,
        )) assertEquals(why, code(RasterTools.CALC, """{"raster": "DEM", "formula": "$formula"}"""), formula)
    }

    /** By GDALPolygonize on numpy's floor(z / 100) * 100: 18 patches. */
    @Test
    fun patchesBecomeAreasAndTooManyAreRefused() {
        val out = done(RasterTools.POLYGONIZE, """{"raster": "DEM", "every": 100, "name": "高程带"}""")
        assertEquals("高程带", out.getValue(ToolResult.LAYER).jsonPrimitive.content)
        val features = done(Workspace.FEATURES, """{"layer": "高程带"}""").getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject.getValue("值").jsonPrimitive.double }
        assertEquals(18, features.size)
        assertEquals(listOf(1100.0, 1200.0, 1300.0, 1400.0, 1500.0, 1600.0), features.distinct().sorted())
        // Every pixel a patch of its own.
        add("杂", "Int16", width = 200, height = 150) { c, l -> ((c * 31 + l * 17) % 997).toDouble() }
        val before = done(Workspace.CURRENT)
        assertEquals(RasterTools.TOO_MANY_KINDS, code(RasterTools.POLYGONIZE, """{"raster": "杂"}"""))
        assertEquals(before, done(Workspace.CURRENT))
    }

    @Test
    fun featuresBecomePixelsWithTheirNumbers() {
        fun square(x: Int, y: Int) = """{"type": "Polygon", "coordinates": [[[$x, $y], [${x + 300}, $y], [${x + 300}, ${y + 300}], [$x, ${y + 300}], [$x, $y]]]}"""
        layer("地层", "field-polygon", square(400_000, 4_399_000), square(400_600, 4_399_000), square(401_200, 4_399_000))
        val out = done(RasterTools.RASTERIZE, """{"layer": "地层", "field": "厚度", "metres": 30, "name": "厚度图"}""")
        assertEquals("1", out.getValue(ToolResult.LEFT_OUT).jsonPrimitive.content)
        assertEquals(ToolResult.NO_VALUE, out.getValue(ToolResult.WHY).jsonPrimitive.content)
        val made = Read("厚度图")
        assertEquals(mapOf(1.0 to 100, 2.0 to 100), made.all.groupingBy { it }.eachCount())
        assertEquals(300, tool(RasterTools.RASTERIZE, """{"layer": "地层", "metres": 30, "name": "有没有"}""").all.count { it == 1.0 })
        // A layer of one point is a raster of at least one pixel.
        layer("孤点", "field-point", """{"type": "Point", "coordinates": [400100, 4399000]}""")
        assertEquals(1, tool(RasterTools.RASTERIZE, """{"layer": "孤点", "metres": 30, "name": "一点"}""").all.size)
        assertEquals(RasterActions.NO_SPACE, code(RasterTools.RASTERIZE, """{"layer": "地层", "metres": 0.0001}"""))
    }

    @Test
    fun gapsAreFilledAndSmallPatchesGo() {
        none(add("满") { c, l -> height(c, l) })
        assertEquals(RasterTools.NO_GAPS, code(RasterTools.FILL, """{"raster": "满"}"""))
        add("洞") { c, l -> if (c in 30..37 && l in 40..45) TestRasters.NO_DATA else height(c, l) }
        // By gdal raster fill-nodata --max-distance 20.
        val made = tool(RasterTools.FILL, """{"raster": "洞", "cells": 20}""")
        assertEquals(11_880, made.all.size)
        assertEquals(1198.857, made.at(33, 42)!!, 0.01)
        assertEquals(1180.308, made.at(30, 40)!!, 0.01)
        assertEquals(RasterTools.NOT_CLASSES, code(RasterTools.SIEVE, """{"raster": "DEM", "size": 5}"""))
        add("类", "Int16") { c, l -> if (c in 50..51 && l in 50..51) 2.0 else if (c in 10..19 && l in 10..19) 3.0 else 1.0 }
        assertEquals(mapOf(1.0 to 11_780, 3.0 to 100), tool(RasterTools.SIEVE, """{"raster": "类", "size": 5}""").all.groupingBy { it }.eachCount())
    }

    /** By gdal raster viewshed --height 1.7 --max-distance 1500 from each point: 886 and 732 pixels, none of them the same. */
    @Test
    fun whatIsSeenFromAnyOfThePoints() {
        layer("基站", "field-point", """{"type": "Point", "coordinates": [401815, 4398485]}""", """{"type": "Point", "coordinates": [400615, 4399685]}""")
        val made = tool(RasterTools.VIEWSHED, """{"raster": "DEM", "layer": "基站", "far": 1500}""")
        assertEquals(886 + 732, made.all.size)
        assertEquals(setOf(1.0), made.all.toSet())
        // The same ground in longitude and latitude: measured in metres all the same. Taken there and back its small steps are
        // smoothed away and more is seen: 2402 pixels of 900 m² by the command line, the same way round.
        done(RasterTools.REPROJECT, """{"raster": "DEM", "srs": "EPSG:4326", "name": "度"}""")
        val degrees = tool(RasterTools.VIEWSHED, """{"raster": "度", "layer": "基站", "far": 1500, "name": "度看"}""")
        val ground = kotlin.math.abs(degrees.transform[1] * degrees.transform[5])
        assertEquals(2402.0, degrees.all.size * ground / 900, 30.0)
        layer("远处", "field-point", """{"type": "Point", "coordinates": [500000, 4398485]}""")
        assertEquals(RasterTools.APART, code(RasterTools.VIEWSHED, """{"raster": "DEM", "layer": "远处"}"""))
    }

    @Test
    fun theSizeIsSaidBeforeAndWhatDoesNotFitIsRefused() {
        free = 500_000_000
        val said = done(RasterTools.SIZE, """{"tool": "raster.resize", "params": {"raster": "DEM", "metres": 1}}""")
        assertEquals("3600", said.getValue("width").jsonPrimitive.content)
        assertEquals("2970", said.getValue("height").jsonPrimitive.content)
        assertEquals((3600L * 2970 * 4).toString(), said.getValue("bytes").jsonPrimitive.content)
        assertEquals("400000000", said.getValue("free").jsonPrimitive.content, "some is to stay free")
        free = 120_000_000
        val before = folder.list()!!.toSet()
        assertEquals(RasterActions.NO_SPACE, code(RasterTools.RESIZE, """{"raster": "DEM", "metres": 1}"""))
        assertEquals(RasterActions.NO_SPACE, code(RasterTools.RESIZE, """{"raster": "DEM", "metres": 0.000001}"""))
        assertEquals(before, folder.list()!!.toSet())
        // Each tool says how big, with nothing written.
        free = Long.MAX_VALUE
        layer("区", "field-polygon", """{"type": "Polygon", "coordinates": [[[400300, 4399700], [401000, 4399700], [401000, 4399000], [400300, 4399700]]]}""")
        layer("点", "field-point", """{"type": "Point", "coordinates": [401815, 4398485]}""")
        val now = folder.list()!!.toSet()
        for (spec in RasterTools.SPECS) {
            val params = mapOf(
                RasterTools.CLIP to ""","area": "区"""", RasterTools.MOSAIC to """,""", RasterTools.REPROJECT to ""","srs": "EPSG:4326"""", RasterTools.RESIZE to ""","metres": 90""", RasterTools.CALC to ""","formula": "A"""",
                RasterTools.VIEWSHED to ""","layer": "点"""", RasterTools.SIEVE to """,""", RasterTools.RASTERIZE to """,""",
            )[spec.id]
            if (params == ",") continue
            assertTrue(done(RasterTools.SIZE, """{"tool": "${spec.id}", "params": {"raster": "DEM"${params.orEmpty()}}}""").getValue("bytes").jsonPrimitive.double > 0, spec.id)
        }
        assertEquals(now, folder.list()!!.toSet())
    }

    // Asked to stop at its [at]th look.
    private class StopsAt(private val at: Int) : LongWork() {
        var looks = 0
        override fun stopping(): Boolean = ++looks >= at
    }

    @Test
    fun stoppedOrWithItsProjectClosedItLeavesNothing() {
        fun state() = folder.list()!!.sorted() to done(Workspace.CURRENT)
        val whole = StopsAt(Int.MAX_VALUE)
        assertTrue(run(RasterTools.CALC, """{"raster": "DEM", "formula": "A * 2"}""", whole) is Outcome.Done)
        val before = state()
        for (at in listOf(1, 3, whole.looks / 2, whole.looks - 1)) {
            assertFailsWith<LongWork.Stopped>("at look $at of ${whole.looks}") { run(RasterTools.CALC, """{"raster": "DEM", "formula": "A * 2"}""", StopsAt(at)) }
            assertEquals(before, state())
        }
        // What an app killed half way left goes at the next run.
        File(folder, ".geocrew-raster-old").apply { mkdirs() }.resolve("made.tif").writeText("half")
        done(RasterTools.SLOPE, """{"raster": "DEM"}""")
        assertTrue(folder.list()!!.none { it.startsWith(".geocrew-raster") })
        val files = folder.list()!!.toSet()
        meanwhile = { runBlocking { registry.invoke(Caller.USER, Workspace.CLOSE, JsonObject(emptyMap())) } }
        assertEquals(RasterTools.CLOSED, code(RasterTools.TPI, """{"raster": "DEM"}"""))
        assertEquals(files.filterNot { "-wal" in it || "-shm" in it }.toSet(), folder.list()!!.filterNot { "-wal" in it || "-shm" in it }.toSet())
    }

    @Test
    fun whatIsWrongIsSaid() {
        assertEquals(AnalysisActions.NO_LAYER, code(RasterTools.SLOPE, """{"raster": "没有"}"""))
        assertEquals(AnalysisActions.OUT_OF_RANGE, code(RasterTools.RESIZE, """{"raster": "DEM", "metres": 0}"""))
        layer("线", "field-line", """{"type": "LineString", "coordinates": [[400000, 4399000], [400100, 4399100]]}""")
        assertEquals(AnalysisActions.NOT_AREAS, code(RasterTools.CLIP, """{"raster": "DEM", "area": "线"}"""))
        done(Editing.ADD, """{"layer": "线", "geometry": {"type": "LineString", "coordinates": [[400000, 4399000], [400200, 4399100]]}, "properties": {}}""")
        assertEquals(AnalysisActions.UNSAVED, code(RasterTools.RASTERIZE, """{"layer": "线", "metres": 10}"""))
        File(folder, "DEM.tif").delete()
        assertEquals(RasterTools.GONE, code(RasterTools.SLOPE, """{"raster": "DEM"}"""))
    }
}
