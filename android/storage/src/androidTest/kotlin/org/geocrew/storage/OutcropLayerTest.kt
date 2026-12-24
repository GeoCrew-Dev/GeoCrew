package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Outcrops from attitudes and attitudes from three points, over ground that rises evenly to the east. */
@RunWith(AndroidJUnit4::class)
class OutcropLayerTest : AnalysisBench("outcrops") {
    private val locale = Locale.getDefault()

    // Metres to a degree of the parallel and of the meridian at 40.0025° on the ellipsoid (pyproj).
    private val east = 85_393.0
    private val north = 111_035.0

    @Before
    fun ground() {
        Locale.setDefault(Locale.CHINA)
        done(run(Workspace.CREATE, """{"name": "露线", "language": "zh"}"""))
        // 10 m a column, whose middles are 0.001° apart; none known in the south-west corner.
        val dem = File(outside, "高程.asc")
        dem.writeText("ncols 5\nnrows 5\nxllcorner 116.0\nyllcorner 40.0\ncellsize 0.001\nNODATA_value -9999\n" + "100 110 120 130 140\n".repeat(4) + "-9999 110 120 130 140\n")
        File(outside, "高程.prj").writeText("""GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""")
        done(run(RasterActions.ADD, """{"path": ${JsonPrimitive(dem.path)}}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "点", "language": "zh", "template": "field-point"}"""))
        for (f in listOf("向", "角", "高")) done(run(Workspace.FIELD_ADD, """{"layer": "点", "name": "$f", "type": "real"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "点", "name": "层", "type": "string"}"""))
        done(run(Editing.START, """{"layer": "点"}"""))
    }

    @After
    fun back() = Locale.setDefault(locale)

    private fun point(x: Double, y: Double, values: String) = done(run(Editing.ADD, """{"layer": "点", "geometry": {"type": "Point", "coordinates": [$x, $y]}, "properties": {$values}}"""))
    private fun JsonObject.value(key: String) = getValue("properties").jsonObject.getValue(key)

    @Test
    fun anOutcropIsWhereThePlaneMeetsTheGroundAgain() {
        // Dipping east on ground that rises east it meets it along its strike alone, north and south; level, along the contour, which is the same line here.
        point(116.0025, 40.0025, """"点名": "东倾", "向": 90, "角": 30""")
        point(116.0035, 40.0025, """"点名": "平", "角": 0""")
        // Upright and striking east.
        point(116.0025, 40.0025, """"点名": "直立", "向": 0, "角": 90""")
        point(116.0025, 40.0025, """"点名": "没量"""")
        point(116.0305, 40.0025, """"点名": "太远", "向": 90, "角": 30""")
        point(116.0001, 40.0001, """"点名": "没高程", "向": 90, "角": 30""")
        done(run(Editing.SAVE_ALL))
        val about = done(run(AnalysisActions.OUTCROP, """{"layer": "点", "dip_direction": "向", "dip": "角", "raster": "高程", "metres": 100}"""))
        assertEquals("点_按产状推露线", about.getValue(ToolResult.LAYER).jsonPrimitive.content)
        assertEquals(3 to ToolResult.NO_VALUE, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int to about.getValue(ToolResult.WHY).jsonPrimitive.content)
        val lines = features("点_按产状推露线").associate { f -> f.value("点名").jsonPrimitive.content to f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.single().jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } } }
        assertEquals(setOf("东倾", "平", "直立"), lines.keys)
        for ((name, x) in listOf("东倾" to 116.0025, "平" to 116.0035)) {
            val line = lines.getValue(name)
            assertTrue(line.all { abs(it[0] - x) * east < 0.5 }, "$name $line")
            assertEquals(200.0, (line.maxOf { it[1] } - line.minOf { it[1] }) * north, 1.0)
        }
        val upright = lines.getValue("直立")
        assertTrue(upright.all { abs(it[1] - 40.0025) * north < 0.5 })
        assertEquals(200.0, (upright.maxOf { it[0] } - upright.minOf { it[0] }) * east, 1.0)
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(AnalysisActions.OUTCROP, """{"layer": "点", "dip_direction": "向", "dip": "角", "raster": "高程", "metres": 1}""")))
        assertEquals(AnalysisActions.NO_VALUES, failure(run(AnalysisActions.OUTCROP, """{"layer": "点", "dip_direction": "向", "dip": "高", "raster": "高程"}""")))
    }

    @Test
    fun threePointsGiveTheAttitudeOfTheirBed() {
        // On the ground: it rises 10 m in 0.001° of the parallel, so the plane falls west.
        point(116.0015, 40.0015, """"点名": "1", "层": "甲", "高": 50""")
        point(116.0035, 40.0025, """"点名": "2", "层": "甲", "高": 50""")
        point(116.0025, 40.0035, """"点名": "3", "层": "甲", "高": 50""")
        point(116.001, 40.001, """"点名": "4", "层": "乙", "高": 1""")
        point(116.002, 40.002, """"点名": "5", "层": "乙", "高": 2""")
        point(116.003, 40.003, """"点名": "6", "层": "乙", "高": 3""")
        point(116.003, 40.003, """"点名": "7", "层": "丙", "高": 3""")
        point(116.003, 40.003, """"点名": "8", "层": "甲", "高": 50""")
        done(run(Editing.SAVE_ALL))
        val about = done(run(AnalysisActions.PLANE_THROUGH, """{"layer": "点", "by": "层", "raster": "高程"}"""))
        assertEquals(4 to ToolResult.TOO_FEW, about.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int to about.getValue(ToolResult.WHY).jsonPrimitive.content)
        val one = features("点_三个点求产状").single()
        assertEquals("甲" to 4, one.value("层").jsonPrimitive.contentOrNull to one.value("个数").jsonPrimitive.int)
        assertEquals(270.0, one.value("倾向").jsonPrimitive.double, 0.05)
        assertEquals(Math.toDegrees(atan(10 / (0.001 * east))), one.value("倾角").jsonPrimitive.double, 0.02)
        assertEquals(0.0, one.value("离面最远_米").jsonPrimitive.double, 0.02)
        // By the heights written down, all 50 m: level, with no way it dips.
        done(run(AnalysisActions.PLANE_THROUGH, """{"layer": "点", "by": "层", "heights_by": "field", "height_field": "高", "name": "平的"}"""))
        features("平的").single().let { f ->
            assertEquals(0.0, f.value("倾角").jsonPrimitive.double)
            assertNull((f.value("倾向") as? JsonPrimitive)?.takeUnless { it is JsonNull })
        }
        filter("点", "\"层\" = '乙'")
        assertEquals(AnalysisActions.IN_LINE, failure(run(AnalysisActions.PLANE_THROUGH, """{"layer": "点", "raster": "高程"}""")))
        filter("点", "\"层\" = '丙'")
        assertEquals(AnalysisActions.TOO_FEW_FOR_A_PLANE, failure(run(AnalysisActions.PLANE_THROUGH, """{"layer": "点", "raster": "高程"}""")))
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(AnalysisActions.PLANE_THROUGH, """{"layer": "点", "heights_by": "field"}""")))
    }
}
