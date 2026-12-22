package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.core.action.ToolResult
import org.geocrew.storage.AnalysisActions

class AnalysisMenuTest {
    @Test
    fun eachToolIsInOneGroupInTheGroupsOrderAndNoGroupIsEmpty() {
        val groups = toolsByGroup()
        // The groups in the menu's order, only those with a tool.
        assertEquals(AnalysisActions.GROUP_ORDER.filter { g -> AnalysisActions.GROUPS.values.contains(g) }, groups.map { it.first })
        assertEquals(true, groups.all { it.second.isNotEmpty() })
        // Every tool listed once, under its own group.
        val listed = groups.flatMap { (g, specs) -> specs.map { it.id to g } }
        assertEquals(AnalysisActions.SPECS.map { it.id }.sorted(), listed.map { it.first }.sorted())
        assertEquals(listed.toMap(), AnalysisActions.SPECS.associate { it.id to AnalysisActions.GROUPS.getValue(it.id) })
        // The three first tools where the task puts them.
        assertEquals(AnalysisActions.GEOMETRY, listed.toMap()[AnalysisActions.BUFFER])
        assertEquals(AnalysisActions.OVERLAY, listed.toMap()[AnalysisActions.CLIP])
        assertEquals(AnalysisActions.ELEVATION, listed.toMap()[AnalysisActions.CONTOUR])
    }

    /** Every tool has an icon, and no two the same: with one for a whole group, only the names told them apart. */
    @Test
    fun eachToolHasAnIconOfItsOwn() {
        assertEquals(AnalysisActions.SPECS.map { it.id }.toSet(), TOOL_ICONS.keys)
        val shared = TOOL_ICONS.entries.groupBy({ it.value.name }, { it.key }).filterValues { it.size > 1 }
        assertEquals(emptyMap<String, List<String>>(), shared)
    }

    /** Once run: the new layer's table and its place, a profile's chart before them; nothing after a tool that made no layer. */
    @Test
    fun whatAToolMadeCanBeOpenedAndShown() {
        val went = ArrayList<String>()
        fun steps(id: String, result: ToolResult) = nextSteps(id, result, { went += "chart $it" }, { went += "table $it" }, { went += "map $it" })
        val made = ToolResult("线, 一_缓冲区", 0, null, more = 1)
        assertEquals(listOf(R.string.tool_open_table, R.string.zoom_to_layer), steps(AnalysisActions.BUFFER, made).map { it.label })
        assertEquals(listOf(R.string.profile_show, R.string.tool_open_table, R.string.zoom_to_layer), steps(AnalysisActions.PROFILE, made).map { it.label })
        steps(AnalysisActions.PROFILE, made).forEach { it.run() }
        assertEquals(listOf("chart 线, 一_缓冲区", "table 线, 一_缓冲区", "map 线, 一_缓冲区"), went)
        assertEquals(emptyList<ToolStep>(), steps(AnalysisActions.FIELD_STATS, ToolResult(null, 0, null, figures = listOf("features" to "3"))))
    }
}
