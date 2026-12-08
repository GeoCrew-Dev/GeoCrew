package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class ReliefRampTest {
    @Test
    fun eachRampRunsFromTheLowestToTheHighestWithNoDataClear() {
        for ((name, stops) in RELIEF_RAMPS) {
            val lines = reliefRamp(name).trimEnd().lines()
            assertEquals("0%", lines.first().substringBefore(' '), "$name starts at the lowest")
            assertEquals("100%", lines[lines.size - 2].substringBefore(' '), "$name ends at the highest")
            assertEquals("nv 0 0 0 0", lines.last(), "$name leaves no data clear")
            assertEquals(stops.size + 1, lines.size)
            assertTrue(lines.dropLast(1).all { it.split(' ').drop(1).all { c -> c.toInt() in 0..255 } }, "$name colours are bytes")
        }
        assertEquals(reliefRamp(RAMP_TERRAIN), reliefRamp("rainbow"), "a ramp it does not know is terrain")
        assertTrue(reliefRamp("earth") != reliefRamp(RAMP_TERRAIN))
    }

    @Test
    fun theRampComesWithTheProjectsRasters() {
        val about = Json.parseToJsonElement(
            """{"rasters": [{"id": "a", "name": "DEM", "path": "/x/dem.tif", "render": "relief", "ramp": "blue_red"},
                {"id": "b", "name": "旧的", "path": "/x/old.tif", "render": "relief"}]}""",
        ).jsonObject
        assertEquals(listOf("blue_red", RAMP_TERRAIN), listedRasters(about).map { it.ramp })
    }
}
