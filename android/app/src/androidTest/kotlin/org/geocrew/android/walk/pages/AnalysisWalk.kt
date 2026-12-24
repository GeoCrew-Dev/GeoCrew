package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.ToolNames
import org.geocrew.android.toolsByGroup
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.AnalysisActions
import org.junit.Test

/** The form of every analysis tool as it first opens, and one of them run to the end. */
class AnalysisWalk : Walk() {
    private fun form(group: String, tool: String) {
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(ToolNames.GROUPS.getValue(group))
        tap(ToolNames.TOOLS.getValue(tool))
        see(R.string.tool_run)
    }

    // Every form of a group in a walk of its own, so that two emulators can share them out.
    private fun everyFormOf(group: String) {
        open(Sample(look.chinese).also { it.make(this) }.project)
        for (tool in toolsByGroup().toMap().getValue(group)) {
            form(group, tool.id)
            shot(tool.id.removePrefix("analysis.").replace('_', '-'))
            tap(R.string.cancel)
        }
    }

    @Test
    fun overlayForms() = everyFormOf(AnalysisActions.OVERLAY)

    @Test
    fun geometryForms() = everyFormOf(AnalysisActions.GEOMETRY)

    @Test
    fun checkForms() = everyFormOf(AnalysisActions.CHECK)

    @Test
    fun statisticsForms() = everyFormOf(AnalysisActions.STATISTICS)

    @Test
    fun elevationForms() = everyFormOf(AnalysisActions.ELEVATION)

    @Test
    fun geologyForms() = everyFormOf(AnalysisActions.GEOLOGY)

    @Test
    fun buffer() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        form(AnalysisActions.GROUPS.getValue(AnalysisActions.BUFFER), AnalysisActions.BUFFER)
        tap(ToolNames.param(AnalysisActions.BUFFER, "layer")!!)
        shot("pick-layer")
        tap(sample.lines)
        type(ToolNames.param(AnalysisActions.BUFFER, "metres")!!, "80")
        shot("filled-in")
        tap(R.string.tool_run)
        see(R.string.tool_open_table, seconds = 30)
        shot("done")
        tap(R.string.zoom_to_layer)
        shot("on-the-map")
    }
}
