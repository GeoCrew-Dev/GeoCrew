package org.geocrew.android.walk.geology

import org.geocrew.android.R
import org.geocrew.android.ToolNames
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.AnalysisActions
import org.junit.Test

/** Where the outcrops' planes come out of the ground, and the plane through each group of them, run from the menu to the map. */
class OutcropWalk : Walk() {
    private fun run(tool: String, sample: Sample, name: String, more: () -> Unit) {
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(ToolNames.GROUPS.getValue(AnalysisActions.GROUPS.getValue(tool)))
        tap(ToolNames.TOOLS.getValue(tool))
        tap(ToolNames.param(tool, "layer")!!)
        tap(sample.points)
        more()
        shot("$name-form")
        tap(R.string.tool_run)
        see(R.string.tool_open_table, seconds = 60)
        shot("$name-done")
        tap(R.string.zoom_to_layer)
        see(R.string.map_menu)
        shot("$name-map")
    }

    @Test
    fun bothTools() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        run(AnalysisActions.OUTCROP, sample, "outcrop") {}
        run(AnalysisActions.PLANE_THROUGH, sample, "plane") {
            tap(ToolNames.param(AnalysisActions.PLANE_THROUGH, "by")!!)
            tap(if (look.chinese) "岩性" else "Rock")
        }
    }
}
