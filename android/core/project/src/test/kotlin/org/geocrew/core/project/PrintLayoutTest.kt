package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.PrintLayout.Split
import org.geocrew.core.project.PrintLayout.Why
import org.geocrew.core.project.Shapes.Box

class PrintLayoutTest {
    private fun why(layout: PrintLayout, view: Box, features: List<Pair<String?, Box>> = emptyList()) = assertFailsWith<PrintLayout.Unfit> { layout.sheets(view, features) }.let { it.why to it.count }

    @Test
    fun aTemplateIsReadBackAndABrokenOneIsAsNew() {
        val all = PrintLayout(SheetSize.A3, true, 7500, "EPSG:4547", false, true, "H-1", "某队", "甲", "乙", PrintLayout.Corner.BOTTOM_LEFT, Split.FEATURES, "钻孔", true, 200)
        assertEquals(all, PrintLayout.of(Json.parseToJsonElement(all.json().toString()).jsonObject))
        assertEquals(PrintLayout(), PrintLayout.of(PrintLayout().json()))
        assertEquals(PrintLayout(), PrintLayout.of(Json.parseToJsonElement("""{"size": "A0", "scale": -5, "dots": 9999, "split": 3, "locator": "middle", "block": "maybe"}""").jsonObject))
    }

    @Test
    fun aPlaceIsLaidOutOnOneSheetOrSideBySide() {
        // 1 km by 1 km: 1:10 000 on A4, 180 by 225 mm of frame, takes 1.8 by 2.25 km; at 1:2000 a sheet is 360 by 450 m.
        val view = Box(500_000.0, 3_000_000.0, 501_000.0, 3_001_000.0)
        assertEquals(listOf(10_000), PrintLayout().sheets(view).map { it.sheet.scale })
        val grid = PrintLayout(split = Split.GRID, scale = 2000).sheets(view)
        assertEquals(9, grid.size)
        assertEquals((1..9).toList(), grid.map { it.at })
        assertTrue(grid.first().sheet.centre.x < grid[1].sheet.centre.x && grid.first().sheet.centre.y > grid.last().sheet.centre.y)
        assertEquals(Why.SCALE to 0L, why(PrintLayout(split = Split.GRID), view))
        // 1:100 is 18 by 22.5 m a sheet: 56 by 45 of them.
        assertEquals(Why.TOO_MANY to 56L * 45, why(PrintLayout(split = Split.GRID, scale = 100), view))
        assertEquals(Why.TOO_WIDE to 0L, why(PrintLayout(), Box(-2e7, -1e7, 2e7, 1e7)))
        assertEquals(Why.SCALE to 0L, why(PrintLayout(scale = 1), view))
    }

    @Test
    fun eachFeatureGetsASheetAndABigOneSeveral() {
        val small = "ZK1" to Box(1000.0, 1000.0, 1000.0, 1000.0)
        val big = null to Box(0.0, 0.0, 900.0, 300.0)
        val view = Box(0.0, 0.0, 1.0, 1.0)
        val own = PrintLayout(split = Split.FEATURES).sheets(view, listOf(small, big))
        assertEquals(listOf("ZK1", null), own.map { it.name })
        // 400 m round a point, for what is near it to show, fit 1:2500 on A4 (450 by 562 m); 990 by 390 m lie on their side, 267 by 138 mm, at 1:5000.
        assertEquals(listOf(2500 to false, 5000 to true), own.map { it.sheet.scale to it.sheet.landscape })
        assertEquals(1000.0, own[0].sheet.centre.x)
        // At 1:2000 a sheet on its side is 534 by 276 m: the big one takes two by two, the point one.
        val scaled = PrintLayout(split = Split.FEATURES, scale = 2000).sheets(view, listOf(small, big))
        assertEquals(listOf("ZK1", null, null, null, null), scaled.map { it.name })
        assertEquals(Why.NO_FEATURES to 0L, why(PrintLayout(split = Split.FEATURES), view))
        assertEquals(Why.TOO_MANY to 201L, why(PrintLayout(split = Split.FEATURES), view, List(201) { small }))
    }
}
