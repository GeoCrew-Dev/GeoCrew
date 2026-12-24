package org.geocrew.android.walk.geology

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** A section across the map: a line drawn for it, the heights, units, attitudes and faults picked one after the other, heights drawn larger, a unit found again on the map, and into a file. */
class CutWalk : Walk() {
    private fun page() {
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(R.string.geo_cut)
    }

    @Test
    fun acrossTheMap() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        page()
        // The one layer of lines and the one DEM need no picking: the ground is there at once.
        see(R.string.geo_cut_high)
        shot("ground")
        tap(R.string.geo_cut_draw_line)
        shot("draw")
        tapMap(Sample.LONGITUDE + 0.012, Sample.LATITUDE + 0.004)
        tapMap(Sample.LONGITUDE + 0.02, Sample.LATITUDE + 0.012)
        tapMap(Sample.LONGITUDE + 0.026, Sample.LATITUDE + 0.018)
        tap(R.string.draw_finish)
        // The new line's form: closed without saving, the drawing would go on.
        tap(R.string.save)
        page()
        see(R.string.geo_cut_unsaved)
        shot("not-saved")
        tap(R.string.geo_cut_save_edits)
        see(R.string.geo_cut_high)
        tap(R.string.geo_cut_units)
        tap(sample.areas)
        see(R.string.geo_cut_need_unit_field)
        shot("which-field")
        tap(R.string.geo_cut_unit_field)
        tap(if (look.chinese) "岩性" else "Rock")
        see(if (look.chinese) "没有可用的产状，地层分界不往下画" else "No attitude to go by: the lines between units are not drawn down")
        tap(R.string.geo_cut_attitudes)
        tap(sample.points)
        tap(R.string.geo_cut_faults)
        tap(sample.lines)
        said(Regex(if (look.chinese) "向下的虚线.*" else "Dashed lines.*"))
        tap(words(R.string.geo_cut_times, 2))
        said(Regex(if (look.chinese) "高度放大了 2 倍.*" else "Heights are 2 times.*"))
        shot("options")
        scrollTo(R.string.geo_cut_line)
        shot("section")
        tap(R.string.geo_section_save)
        shot("save")
        tap("PDF")
        see(R.string.share, seconds = 60)
        shot("saved")
        tap(R.string.ok)
        // Two thirds along it, past the gap between the units it crosses, and down from the sky until one is under the finger.
        for (y in 14..68 step 3) if (!shows(words(R.string.geo_show_on_map))) tapPicture("figure", 0.65, y / 100.0)
        tap(R.string.geo_show_on_map)
        see(R.string.close)
        shot("unit-on-map")
    }
}
