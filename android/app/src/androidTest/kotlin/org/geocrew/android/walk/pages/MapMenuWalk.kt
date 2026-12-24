package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The map's menu, each of its levels, and what each of its tools opens. */
class MapMenuWalk : Walk() {
    private fun sampleMap(): Sample {
        Phone.standAt(Sample.LONGITUDE + 0.004, Sample.LATITUDE + 0.004)
        return Sample(look.chinese).also {
            it.make(this)
            open(it.project)
        }
    }

    private fun tool(group: Int, tool: Int) {
        tap(R.string.map_menu)
        tap(group)
        tap(tool)
    }

    @Test
    fun levels() {
        sampleMap()
        tap(R.string.map_menu)
        shot("menu")
        for ((group, name) in listOf(
            R.string.menu_edit to "edit", R.string.menu_map to "map", R.string.menu_measure to "measure", R.string.menu_location to "location",
            R.string.menu_data to "data", R.string.project_section to "project",
        )) {
            tap(group)
            shot("menu-$name")
            tap(R.string.back)
        }
        tap(R.string.menu_analysis)
        shot("menu-analysis")
        for ((group, name) in listOf(
            R.string.analysis_group_overlay to "overlay", R.string.analysis_group_geometry to "geometry", R.string.analysis_group_check to "check",
            R.string.analysis_group_statistics to "statistics", R.string.analysis_group_elevation to "elevation", R.string.analysis_group_geology to "geology",
        )) {
            tap(group)
            shot("menu-analysis-$name")
            tap(R.string.back)
        }
    }

    @Test
    fun mapTools() {
        sampleMap()
        tool(R.string.menu_map, R.string.tool_go_to)
        shot("go-to")
        type(R.string.longitude, "108.76")
        shot("go-to-typing")
        hideKeyboard()
        tap(R.string.cancel)
        tool(R.string.menu_map, R.string.tool_basemap)
        shot("basemap")
        tap(R.string.own_map_add)
        shot("own-map")
        type(R.string.own_map_url, "http://example.com/{z}/{x}/{y}.png")
        shot("own-map-wrong-address")
        hideKeyboard()
        tap(R.string.cancel)
        back()
        tool(R.string.menu_map, R.string.tool_bookmarks)
        shot("bookmarks-none")
        tap(R.string.bookmark_add)
        type(R.string.bookmark_name, "Camp 1")
        shot("bookmark-name")
        tap(R.string.save)
        see("Camp 1")
        shot("bookmarks")
        tap(R.string.delete)
        shot("bookmark-delete")
        tap(R.string.cancel)
        back()
        tool(R.string.menu_map, R.string.toolbar_edit)
        shot("toolbar")
        tap(R.string.back)
        tool(R.string.menu_map, R.string.tool_pdf)
        see(R.string.pdf_title)
        shot("pdf")
        tap(R.string.cancel)
        tool(R.string.menu_map, R.string.tool_screenshot)
        see(R.string.share)
        shot("screenshot-saved")
        tap(R.string.ok)
    }

    @Test
    fun measuring() {
        sampleMap()
        tool(R.string.menu_measure, R.string.tool_measure_distance)
        shot("distance-start")
        tapMap(Sample.LONGITUDE + 0.012, Sample.LATITUDE + 0.004)
        tapMap(Sample.LONGITUDE + 0.02, Sample.LATITUDE + 0.012)
        shot("distance")
        tap(R.string.close)
        tool(R.string.menu_measure, R.string.tool_measure_area)
        tapMap(Sample.LONGITUDE + 0.012, Sample.LATITUDE + 0.004)
        tapMap(Sample.LONGITUDE + 0.02, Sample.LATITUDE + 0.012)
        tapMap(Sample.LONGITUDE + 0.022, Sample.LATITUDE + 0.004)
        shot("area")
        tap(R.string.close)
        tool(R.string.menu_measure, R.string.tool_azimuth)
        tapMap(Sample.LONGITUDE + 0.012, Sample.LATITUDE + 0.004)
        tapMap(Sample.LONGITUDE + 0.02, Sample.LATITUDE + 0.012)
        shot("azimuth")
        tap(R.string.close)
        tool(R.string.menu_measure, R.string.tool_pick)
        tapMap(Sample.LONGITUDE + 0.012, Sample.LATITUDE + 0.004)
        shot("pick")
        tap(R.string.close)
        tool(R.string.menu_edit, R.string.tool_circle)
        shot("circle-start")
        tap(R.string.close)
        tool(R.string.menu_measure, R.string.clino_title)
        shot("clinometer")
        tap(R.string.close)
        tool(R.string.menu_measure, R.string.clino_line_title)
        shot("lineation")
        tap(R.string.close)
        tool(R.string.menu_location, R.string.gnss_title)
        shot("satellites")
        tap(R.string.close)
        tool(R.string.menu_location, R.string.my_position)
        shot("my-position")
    }

    @Test
    fun dataAndProject() {
        sampleMap()
        tool(R.string.menu_analysis, R.string.tool_convert)
        shot("convert")
        tap(R.string.close)
        tool(R.string.menu_data, R.string.layer_export)
        shot("export")
        tap(R.string.format_dxf)
        shot("export-dxf")
        tap(R.string.dxf_one_file)
        shot("export-dxf-one-file")
        tap(R.string.cancel)
        tool(R.string.project_section, R.string.lan_title)
        shot("lan")
        tap(R.string.close)
        tool(R.string.project_section, R.string.project_settings)
        see(R.string.placing_layer)
        shot("project-settings")
        tap(R.string.placing_layer)
        shot("placing-layer")
        tap(R.string.cancel)
        tap(R.string.back)
        tool(R.string.project_section, R.string.team_section)
        see(R.string.team_share)
        shot("team-not-shared")
        tap(R.string.team_share)
        shot("team-share")
        tap(R.string.cancel)
        tap(R.string.back)
        tap(R.string.map_ai)
        shot("ai-no-model")
    }
}
