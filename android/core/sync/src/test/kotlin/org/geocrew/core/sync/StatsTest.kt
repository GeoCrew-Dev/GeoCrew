package org.geocrew.core.sync

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.contentOrNull

class StatsTest {
    private fun day(d: String) = LocalDate.parse(d)

    @Test
    fun readsWhatTheServerCounted() {
        val asked = mutableListOf<String>()
        val client = StatsClient { method, path, _, _ ->
            asked += "$method $path"
            Reply(200, """{"tz": "Asia/Shanghai", "unmeasured": 2, "values": 3, "cells": [
                {"day": "2026-12-23", "member": "m1", "layer": "l1", "rows": 4, "value": "灰岩"},
                {"day": "2026-12-24", "member": "m1", "layer": "l1", "rows": 1, "value": null},
                {"day": "2026-12-24", "member": "m2", "layer": "l2", "rows": 2, "metres": 1200.5, "value": null, "other": true}]}""")
        }
        val stats = client.read("w 1", "t", "Asia/Shanghai", day("2026-12-18"), null, "l1", "f/1")
        assertEquals("GET /api/v1/workspaces/w%201/stats?tz=Asia%2FShanghai&from=2026-12-18&layer=l1&field=f%2F1", asked.single())
        assertEquals(2L to 3L, stats.unmeasured to stats.values)
        assertEquals(listOf("灰岩", null, null), stats.cells.map { it.value?.contentOrNull })
        assertEquals(listOf(false, false, true), stats.cells.map { it.other })
        assertNull(stats.cells[0].metres)
    }

    @Test
    fun sumsAreOfTheSameCellsWhicheverWayTheyAreAdded() {
        val cells = listOf(
            StatCell(day("2026-12-23"), "a", "points", 5, null),
            StatCell(day("2026-12-24"), "a", "tracks", 1, 3000.0),
            StatCell(day("2026-12-24"), "b", "tracks", 2, 500.0),
            StatCell(day("2026-12-24"), "c", "points", 2, null),
        )
        assertEquals(listOf("a" to StatSum(6, 3000.0), "b" to StatSum(2, 500.0), "c" to StatSum(2, null)), cells.summed { it.member })
        assertEquals(listOf("points" to StatSum(7, null), "tracks" to StatSum(3, 3500.0)), cells.summed { it.layer })
        // As many of each: by name, as they are called.
        assertEquals(listOf("c", "b"), cells.summed(name = { mapOf("a" to "z", "b" to "y", "c" to "x").getValue(it) }) { it.member }.map { it.first }.drop(1))
        assertEquals(StatSum(10, 3500.0), cells.fold(StatSum()) { s, c -> s + c })
    }

    @Test
    fun columnsHoldEveryDayOnceNewestFirst() {
        assertEquals(listOf("2026-12-24", "2026-12-23", "2026-12-22"), statColumns(day("2026-12-22"), day("2026-12-24")).map { it.from.toString() })
        assertEquals(emptyList(), statColumns(day("2026-12-24"), day("2026-12-22")))
        // 24 December 2026 is a Thursday: the weeks begin on Mondays, the first and last cut where the range ends.
        val weeks = statColumns(day("2026-11-19"), day("2026-12-24"))
        assertEquals("2026-12-21" to "2026-12-24", weeks.first().let { "${it.from}" to "${it.to}" })
        assertEquals("2026-12-14" to "2026-12-20", weeks[1].let { "${it.from}" to "${it.to}" })
        assertEquals("2026-11-19" to "2026-11-22", weeks.last().let { "${it.from}" to "${it.to}" })
        val months = statColumns(day("2025-11-19"), day("2026-12-24"))
        assertEquals(14, months.size)
        assertEquals("2026-02-01" to "2026-02-28", months[10].let { "${it.from}" to "${it.to}" })
        for (columns in listOf(weeks, months)) {
            val all = columns.asReversed()
            all.zipWithNext { a, b -> assertEquals(a.to.plusDays(1), b.from, "no day is left out or twice") }
        }
    }
}
