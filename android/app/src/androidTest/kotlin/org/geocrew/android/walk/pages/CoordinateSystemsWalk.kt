package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** Picking a coordinate system: the list, its search, one with a central meridian of one's own, and one with seven parameters. */
class CoordinateSystemsWalk : Walk() {
    @Test
    fun picker() {
        open(Sample(look.chinese).also { it.make(this) }.project)
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(R.string.tool_convert)
        tap(R.string.convert_to)
        see(R.string.crs_common)
        shot("picker")
        tap(R.string.crs_gauss)
        shot("central-meridian")
        type(R.string.crs_gauss_meridian, "114.5")
        shot("central-meridian-typing")
        hideKeyboard()
        tap(R.string.cancel)
        tap(R.string.crs_seven)
        shot("seven")
        type(R.string.crs_seven_dx, "900000")
        shot("seven-too-big")
        hideKeyboard()
        tap(R.string.cancel)
        type(R.string.crs_search_hint, "4547")
        gone(R.string.crs_common)
        shot("search")
    }
}
