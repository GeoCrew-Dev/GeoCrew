package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The layers page, every dialog a layer's menu opens, and its table. */
class LayersWalk : Walk() {
    private fun layersPage(): Sample {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(sample.points)
        return sample
    }

    @Test
    fun layerMenu() {
        val sample = layersPage()
        shot("layers")
        tap(sample.areas)
        shot("areas-unfolded")
        tap(sample.areas)
        tap(R.string.files_more, beside = sample.points)
        shot("menu")
        tap(R.string.style)
        shot("style-single")
        tap(R.string.style_categorized)
        shot("style-categorized")
        tap(R.string.style_graduated)
        shot("style-graduated")
        tap(R.string.cancel)
        for ((item, name) in listOf(
            R.string.layer_filter to "filter", R.string.layer_like to "like", R.string.layer_copy to "copy",
            R.string.layer_rename to "rename", R.string.delete to "delete",
        )) {
            tap(R.string.files_more, beside = sample.points)
            tap(item)
            shot(name)
            tap(R.string.cancel)
        }
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.layer_properties)
        shot("properties")
        tap(R.string.ok)
        for ((item, name) in listOf(R.string.layer_fields to "fields", R.string.layer_move_to_group to "groups", R.string.layer_export to "export")) {
            tap(R.string.files_more, beside = sample.points)
            tap(item)
            shot(name)
            back()
        }
        tap(R.string.layer_new)
        shot("new-layer")
        tap(R.string.cancel)
    }

    @Test
    fun fieldsAndRaster() {
        val sample = layersPage()
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.layer_fields)
        tap(R.string.files_more, beside = if (look.chinese) "倾角" else "Dip")
        shot("field-menu")
        tap(R.string.field_range)
        shot("field-range")
        type(R.string.range_min, "0")
        shot("field-range-typing")
        hideKeyboard()
        tap(R.string.cancel)
        tap(R.string.field_add)
        shot("field-add")
        tap(R.string.cancel)
        back()
        tap(R.string.files_more, beside = sample.dem)
        shot("raster-menu")
        tap(R.string.raster_relief)
        tap(sample.dem, once = true) // a second tap would fold up again what the first unfolded, below the screen
        shot("raster-relief")
        tap(R.string.raster_breaks_set)
        shot("raster-breaks")
        tap(R.string.cancel)
    }

    @Test
    fun table() {
        val sample = layersPage()
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.attribute_table)
        see(sample.firstPoint)
        shot("table")
        tap(R.string.files_search)
        type(R.string.table_search_hint, "D01")
        shot("table-search")
        hideKeyboard()
        tap(R.string.back)
        tap(R.string.table_change_values)
        tap("D002")
        shot("table-change-value")
        hideKeyboard()
        tap(R.string.cancel)
        tap(R.string.table_change_done)
        hold("D002")
        tap("D003")
        shot("table-picked")
        tap(R.string.delete)
        shot("table-delete")
        tap(R.string.cancel)
        tap(R.string.move_to_layer)
        shot("table-move")
        tap(R.string.cancel)
        tap(R.string.close)
        tap("D002")
        see(R.string.map_menu)
        shot("back-on-the-map")
    }
}
