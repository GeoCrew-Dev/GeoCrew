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

    @Test
    fun everyForm() {
        open(Sample(look.chinese).also { it.make(this) }.project)
        for ((group, tools) in toolsByGroup()) for (tool in tools) {
            form(group, tool.id)
            shot(tool.id.removePrefix("analysis.").replace('_', '-'))
            tap(R.string.cancel)
        }
    }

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
