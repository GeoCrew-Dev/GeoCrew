package org.geocrew.storage

import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateToolTest {
    private fun ask(params: String): ActionResult = runBlocking { CoordinateTool.run(Caller.AI, Json.parseToJsonElement(params).jsonObject) }
    private fun done(params: String): JsonObject = (ask(params) as ActionResult.Done).output as JsonObject

    private fun JsonObject.near(key: String, expected: Double, by: Double) = getValue(key).jsonPrimitive.double.let { assertTrue("$key: $it, not $expected", abs(it - expected) <= by) }

    // The numbers expected are pyproj's (PROJ 9 on a computer), each system by its EPSG code: 4545, 4508 and 32649 here.
    @Test
    fun givesAPlaceInEveryZoneItIsIn() {
        val p = done("""{"text": "北纬34°12′30″，东经108°45′30″"}""")
        assertEquals("108°45′30.0″E, 34°12′30.0″N", p.getValue("dms").jsonPrimitive.content)
        p.getValue("gauss3").jsonObject.run {
            assertEquals("36", getValue("zone").jsonPrimitive.content)
            near("north", 3787030.691, 0.002)
            near("east", 569887.724, 0.002)
            near("east_with_zone", 36569887.724, 0.002)
        }
        p.getValue("gauss6").jsonObject.run { near("north", 3789043.629, 0.002); near("east", 293391.505, 0.002) }
        p.getValue("utm").jsonObject.run {
            assertEquals("49N", getValue("zone").jsonPrimitive.content)
            near("north", 3787528.012, 0.002)
            near("east", 293474.148, 0.002)
        }
    }

    @Test
    fun readsMetresBack() {
        done("""{"text": "3765432.1 36501234.5"}""").run { near("longitude", 108.0133650902, 1e-8); near("latitude", 34.0159622881, 1e-8) }
        done("""{"text": "3765432.1 501234.5", "meridian": 108}""").run { near("longitude", 108.0133650902, 1e-8) }
        done("""{"text": "49S 321123 3812345"}""").run { near("longitude", 109.0531142848, 1e-7); near("latitude", 34.4371316841, 1e-7) }
        done("""{"text": "3765432.1 360000", "system": "gauss6", "zone": 19}""").run { near("longitude", 109.4845479912, 1e-8); near("latitude", 34.0066262931, 1e-8) }
        done("""{"text": "55H 321123 5812345"}""").run {
            near("longitude", 144.9677122658, 1e-7)
            near("latitude", -37.8187866572, 1e-7)
            // Out of China there are no Gauss-Krüger zones to give.
            assertNull(this["gauss3"])
            assertEquals("55S", getValue("utm").jsonObject.getValue("zone").jsonPrimitive.content)
        }
    }

    @Test
    fun saysWhatIsMissing() {
        val asked = ask("""{"text": "3765432.1 501234.5"}""") as ActionResult.Failed
        assertEquals(CoordinateTool.UNREAD, asked.code)
        assertTrue(asked.message, "zone" in asked.message)
    }
}
