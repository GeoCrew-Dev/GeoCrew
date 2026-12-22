package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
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
}
