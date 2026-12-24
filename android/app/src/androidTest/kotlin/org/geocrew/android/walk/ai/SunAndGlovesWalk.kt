package org.geocrew.android.walk.ai

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.After
import org.junit.Test

/** High contrast and gloves: home, the map, its menu, a form and a dialog with both on; nothing falls off the screen with everything bigger. */
class SunAndGlovesWalk : Walk() {
    @After
    fun away() {
        graph.settings.changeHighContrast(false)
        graph.settings.changeGloves(false)
    }

    @Test
    fun bothOn() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open()
        tap(R.string.settings)
        tap(R.string.settings_contrast)
        until("high contrast") { graph.settings.highContrast }
        shot("contrast")
        graph.settings.changeGloves(true)
        open()
        shot("home")
        tap(R.string.settings)
        scrollTo(R.string.settings_gloves)
        shot("settings")
        tap(R.string.back)
        open(sample.project)
        shot("map")
        tap(R.string.map_menu)
        shot("menu")
        tap(R.string.menu_edit)
        shot("menu-edit")
        // To the menu's first page, and then to the map.
        back()
        see(R.string.menu_map)
        back()
        gone(R.string.menu_map)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        see(R.string.coordinates)
        shot("form")
        type(if (look.chinese) "描述" else "Description", "D")
        shot("form-typing")
        hideKeyboard()
        tap(R.string.feature_delete)
        shot("a-dialog")
        tap(R.string.cancel)
        tap(R.string.close)
        tap(R.string.map_layers)
        shot("layers")
    }
}
