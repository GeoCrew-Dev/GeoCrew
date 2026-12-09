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

    @Test
    fun aReliefBrokenAtHeightsHasOneColourForEachBand() {
        val lines = bandedRamp("blue_red", listOf(500.0, 1000.0)).trimEnd().lines()
        assertEquals("nv 0 0 0 0", lines.last(), "no data clear")
        val entries = lines.dropLast(1).map { it.substringBefore(' ').toDouble() to it.substringAfter(' ') }
        assertEquals(6, entries.size, "two entries for each of three bands")
        assertEquals(entries.map { it.first }.sorted(), entries.map { it.first }, "heights rise")
        assertEquals(entries.size, entries.map { it.first }.toSet().size, "no height twice, so no band is blended into the next")
        val bands = entries.chunked(2)
        assertTrue(bands.all { (low, high) -> low.second == high.second }, "a band is one colour")
        assertEquals(listOf("49 54 149", "255 255 191", "165 0 38"), bands.map { it[0].second }, "taken evenly along the ramp, lowest to highest")
        assertEquals(listOf(500.0, 1000.0), bands.drop(1).map { it[0].first }, "a band starts at its break")
        assertTrue(bands[0][1].first in 499.0..500.0 && bands[1][1].first in 999.0..1000.0, "and the one below runs nearly to it")
        assertTrue(entries.first().first < -10_000 && entries.last().first > 10_000, "the lowest and highest bands take in any height")
        assertEquals(reliefRamp("earth"), bandedRamp("earth", emptyList()), "no breaks, a smooth run")
        val two = bandedRamp(RAMP_TERRAIN, listOf(0.0)).trimEnd().lines().dropLast(1).map { it.substringAfter(' ') }.distinct()
        assertEquals(listOf("0 97 71", "255 255 255"), two, "one break, the two ends of the ramp")
    }

    @Test
    fun theBreaksComeWithTheProjectsRastersAndNameTheirOwnFile() {
        val about = Json.parseToJsonElement(
            """{"rasters": [{"id": "a", "name": "DEM", "path": "/x/dem.tif", "render": "relief", "breaks": [100, 250.5]},
                {"id": "b", "name": "旧的", "path": "/x/old.tif", "render": "relief"}]}""",
        ).jsonObject
        assertEquals(listOf(listOf(100.0, 250.5), emptyList()), listedRasters(about).map { it.breaks })
        assertEquals("", breaksKey(emptyList()), "no breaks keep the name a relief had")
        assertTrue(breaksKey(listOf(100.0)) != breaksKey(listOf(200.0)), "each set of breaks drawn from its own file")
        assertEquals(breaksKey(listOf(100.0, 250.5)), breaksKey(listOf(100.0, 250.5)))
    }

    @Test
    fun breaksAreTypedAsHeightsInAnyOrder() {
        assertEquals(listOf(500.0, 1000.0, 1500.5), parseBreaks("1000、500，1500.5"))
        assertEquals(listOf(-20.0, 0.0, 300.0), parseBreaks(" 300, 0 -20 300 "), "in order, once each")
        assertEquals(emptyList<Double>(), parseBreaks("  "), "none: a smooth run")
        assertEquals(null, parseBreaks("500, 高"))
        assertEquals(null, parseBreaks("NaN"))
        assertEquals(null, parseBreaks((1..13).joinToString(",")), "at most 12")
        assertEquals("1200, 1500.5", listOf(1200.0, 1500.5).joinToString(", ", transform = ::breakText))
    }

    @Test
    fun aShadedReliefIsDrawnFromItsOwnPipelineForEachLight() {
        val about = Json.parseToJsonElement(
            """{"rasters": [{"id": "a", "name": "DEM", "path": "/x/dem.tif", "render": "relief", "shade": true, "light": "nw"},
                {"id": "b", "name": "旧的", "path": "/x/old.tif", "render": "relief"}]}""",
        ).jsonObject
        val (shaded, plain) = listedRasters(about)
        assertEquals(listOf(true, false), listOf(shaded.shade, plain.shade), "not shaded unless the project says so")
        assertEquals("_shaded_nw", shadeKey(shaded))
        assertEquals("_shaded", shadeKey(shaded.copy(light = LIGHT_ALL)))
        assertEquals("", shadeKey(plain), "an unshaded relief keeps the name it had")
        val args = shadedReliefArgs("/r.json", "/s.json", "/m.json").toList()
        assertEquals(listOf("raster", "blend"), args.take(2))
        assertEquals("/m.json", args.last(), "made last")
        assertEquals("/r.json", args[args.size - 2], "the relief's colours are what is shaded")
        assertEquals("/s.json", args[args.indexOf("--overlay") + 1])
        assertEquals("hsv-value", args[args.indexOf("--operator") + 1])
    }
}
