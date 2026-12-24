package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.RasterTools
import org.junit.Test

/** The raster tools from the menu: how big the new raster will be before it is made, the raster on the map after, and a formula that is wrong. */
class RasterToolsWalk : Walk() {
    @Test
    fun slopeAndACalculation() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tools()
        shot("tools")
        tap(R.string.raster_slope)
        see(R.string.raster_param_unit)
        // The sample's heights are 200 by 160 pixels.
        until("the size of what it will make") { showsPart("200 × 160") }
        shot("slope")
        tap(R.string.tool_run)
        see(R.string.zoom_to_layer, seconds = 60)
        shot("slope-made")
        tap(R.string.zoom_to_layer)
        see(R.string.map_menu)
        shot("slope-on-the-map")

        tools()
        tap(R.string.raster_calc)
        type(R.string.raster_param_formula, "A * (")
        shot("formula-typing")
        tap(R.string.tool_run)
        see(R.string.raster_failed_formula_unexpected, seconds = 30)
        shot("formula-wrong")
        // What was typed is still there to be put right.
        type(R.string.raster_param_formula, "if(A > 900, 1, 0)")
        if (look == Look.EN_LIGHT) {
            dark(true)
            see("if(A > 900, 1, 0)")
            shot("formula-dark")
            dark(false)
        }
        tap(R.string.tool_run)
        see(R.string.zoom_to_layer, seconds = 60)
        tap(R.string.ok)
        // Both lie in the layer list, over the DEM.
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see("DEM_" + if (look.chinese) RasterTools.CHINESE.getValue(RasterTools.CALC) else "calc")
        shot("in-the-list")
    }

    private fun tools() {
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(R.string.raster_tools)
    }
}
