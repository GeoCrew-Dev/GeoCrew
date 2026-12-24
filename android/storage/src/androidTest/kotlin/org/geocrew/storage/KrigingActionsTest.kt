package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.project.Shapes
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Kriging a layer in a project: what is told of it, and the rasters it makes (the sums themselves: KrigingTest). */
@RunWith(AndroidJUnit4::class)
class KrigingActionsTest : AnalysisBench("krige") {
    // Values on 7 by 7 places some 110 m apart round 114 E, 30 N, rising to the north-east with a wave in them.
    private fun value(i: Int, j: Int) = 10 + 2.0 * i + 1.5 * j + 3 * sin(i * 0.9)

    @Before
    fun samples() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        KrigingActions(workspace, registry) { Probe.inspect(context, it.path) }.actions.forEach(registry::register)
        ImportActions(workspace, outside) { Probe.inspect(context, it.path) }.actions.forEach(registry::register)
        done(run(Workspace.CREATE, """{"name": "品位", "language": "zh"}"""))
        val rows = (0 until 49).map { k -> (k % 7 to k / 7).let { (i, j) -> """{"type": "Feature", "properties": {"品位": ${value(i, j)}, "备注": "x"}, "geometry": {"type": "Point", "coordinates": [${114.0 + i * 0.001}, ${30.0 + j * 0.001}]}}""" } } +
            // Without a number, without a place, and one hidden by the filter below, wildly off.
            """{"type": "Feature", "properties": {"品位": null}, "geometry": {"type": "Point", "coordinates": [114.0005, 30.0005]}}""" +
            """{"type": "Feature", "properties": {"品位": 5.0}, "geometry": null}""" +
            """{"type": "Feature", "properties": {"品位": 9999.0}, "geometry": {"type": "Point", "coordinates": [114.0035, 30.0035]}}"""
        val file = File(outside, "采样点.geojson").apply { writeText("""{"type": "FeatureCollection", "features": [${rows.joinToString()}]}""") }
        done(run(ImportActions.IMPORT, """{"path": ${JsonPrimitive(file.path)}}"""))
        done(run(Workspace.LAYER_FILTER, """{"layer": "采样点", "filter": "\"品位\" < 1000 OR \"品位\" IS NULL"}"""))
    }

    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double

    @Test
    fun whatIsToldIsOfTheShownPointsWithANumber() {
        val o = done(run(KrigingActions.LOOK, """{"layer": "采样点", "field": "品位"}"""))
        assertEquals(listOf(49, 1, 0), listOf("samples", "blank", "joined").map { o.getValue(it).jsonPrimitive.int })
        assertTrue(o.number("most") < 40, "the hidden one does not count")
        val check = o.getValue("check").jsonObject
        assertTrue(check.number("together") > 0.95, "$check")
        // 49 points make 1176 pairs, those farther apart than half their reach left out.
        assertTrue(o.getValue("steps").jsonArray.sumOf { it.jsonObject.getValue("pairs").jsonPrimitive.int } in 300..1176)
        // With a variogram of the user's own that one is used, and half of one is refused.
        val own = done(run(KrigingActions.LOOK, """{"layer": "采样点", "field": "品位", "model": "exponential", "nugget": 1, "rise": 20, "range": 400}""")).getValue("variogram").jsonObject
        assertEquals(listOf(1.0, 20.0, 400.0), listOf("nugget", "rise", "range").map { own.number(it) })
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(KrigingActions.LOOK, """{"layer": "采样点", "field": "品位", "nugget": 1}""")))
        assertEquals(AnalysisActions.NO_FIELD, failure(run(KrigingActions.LOOK, """{"layer": "采样点", "field": "没有"}""")))
        assertEquals(KrigingActions.TOO_FEW, failure(run(KrigingActions.LOOK, """{"layer": "采样点", "field": "备注"}""")))
    }

    @Test
    fun theRastersHoldTheValuesWhereTheSamplesAre() {
        // With no nugget, the raster goes through the samples: one of its pixels off would show. A fitted one smooths them.
        val o = done(run(KrigingActions.MAKE, """{"layer": "采样点", "field": "品位", "model": "spherical", "nugget": 0, "rise": 40, "range": 800, "cell": 5, "errors": true, "name": "品位图"}"""))
        assertEquals(listOf("品位图", "品位图 误差"), o.getValue("made").jsonArray.map { it.jsonPrimitive.contentOrNull })
        val project = checkNotNull(workspace.current)
        val (values, errors) = project.rasters.first { it.name == "品位图" } to project.rasters.first { it.name == "品位图 误差" }
        assertEquals(project.folder.canonicalPath, values.file.parentFile!!.canonicalPath, "it goes with the project")
        // Read back where the samples lie, by the CRS the file says it is in.
        val (v, e) = rasterGrid(values) to rasterGrid(errors)
        for ((i, j) in listOf(0 to 0, 3 to 3, 6 to 2, 5 to 6)) {
            val at = pixelsOf(v, Crs.LONGITUDE_LATITUDE, listOf(Shapes.Xy(114.0 + i * 0.001, 30.0 + j * 0.001))).single()!!
            val (column, line) = floor(at.x).toInt() to floor(at.y).toInt()
            assertEquals(value(i, j), readWindow(values, v, column, line, 1, 1)[column, line], 0.3)
            assertTrue(readWindow(errors, e, column, line, 1, 1)[column, line] in 0.0..2.0)
        }
        // The corner beyond the samples is less sure than a place among them.
        val middle = readWindow(errors, e, e.width / 2, e.height / 2, 1, 1)[e.width / 2, e.height / 2]
        assertTrue(readWindow(errors, e, 0, 0, 1, 1)[0, 0] > middle, "$middle")
        // A second of the same name gets a number, and leaves the first alone.
        val again = done(run(KrigingActions.MAKE, """{"layer": "采样点", "field": "品位", "cell": 50, "name": "品位图"}"""))
        assertEquals(listOf("品位图 2"), again.getValue("made").jsonArray.map { it.jsonPrimitive.contentOrNull })
        assertEquals(3, project.rasters.size)
        assertTrue(project.folder.listFiles()!!.none { ".part" in it.name })
    }

    @Test
    fun aPixelTooSmallMakesNothing() {
        assertEquals(KrigingActions.TOO_FINE, failure(run(KrigingActions.MAKE, """{"layer": "采样点", "field": "品位", "cell": 0.1}""")))
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(KrigingActions.MAKE, """{"layer": "采样点", "field": "品位", "cell": 0}""")))
        assertEquals(0, workspace.current!!.rasters.size)
        assertNull(workspace.current!!.folder.listFiles()!!.firstOrNull { it.extension == "tif" })
        assertTrue(abs(KrigingActions.cellFor(org.geocrew.core.project.Kriging.Samples.of(listOf(Triple(0.0, 0.0, 1.0), Triple(1700.0, 20.0, 1.0)))) - 10.0) < 1e-9)
    }
}
