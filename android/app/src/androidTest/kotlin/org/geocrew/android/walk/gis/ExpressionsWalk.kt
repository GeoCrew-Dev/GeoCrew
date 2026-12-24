package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** Expressions as a user writes them: a filter with a function in it, wrong first and then right, and a field calculated for what it leaves. */
class ExpressionsWalk : Walk() {
    @Test
    fun filterThenCalculate() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(sample.points)
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.layer_filter)
        shot("filter")
        tap(R.string.functions)
        shot("functions")
        tap(R.string.functions_date)
        shot("functions-date")
        tap(R.string.functions_geometry)
        tap("longitude")
        see("longitude()")
        // A bracket left open: the dialog stays, and says so.
        type(R.string.filter_text, "longitude( > 108.7645")
        shot("typing")
        tap(R.string.layer_filter_set)
        see(R.string.expression_failed_open)
        shot("wrong")
        type(R.string.filter_text, "longitude() > 108.7645")
        if (look == Look.EN_LIGHT) {
            dark(true)
            see("longitude() > 108.7645")
            shot("gone-dark")
            dark(false)
        }
        tap(R.string.layer_filter_set)
        gone(R.string.filter_text)
        shot("filtered")

        tap(R.string.files_more, beside = sample.points)
        tap(R.string.calculate)
        shot("calculate")
        tap(R.string.calculate_new_field)
        val field = if (look.chinese) "经度值" else "Lon"
        type(R.string.field_name, field)
        tap(R.string.type_real)
        hideKeyboard()
        shot("new-field")
        tap(R.string.field_add)
        see(field)
        // Its filter hides some: the user says which are meant.
        tap(R.string.calculate_filtered)
        // Text, for a field of numbers: none of them is taken, and why is said.
        type(R.string.calculate_expression, "'about ' || longitude()")
        shot("expression-typing")
        tap(R.string.calculate_look)
        see(R.string.calculate_back)
        shot("no-result")
        tap(R.string.calculate_back)
        type(R.string.calculate_expression, "round(longitude(), 3)")
        tap(R.string.calculate_look)
        // Outcrops 4 to 6, 10 to 12, 16 to 18, 22 and 23: worked out by hand from where Sample puts them.
        see(counted(R.plurals.calculate_set, 11))
        shot("result")
        tap(counted(R.plurals.calculate_set, 11))
        see(R.string.calculate_unsaved)
        shot("done")
        tap(R.string.ok)

        tap(R.string.files_more, beside = sample.points)
        tap(R.string.attribute_table)
        see("D004")
        shot("table")
        hold("D004")
        tap("D005")
        tap(R.string.files_more)
        tap(R.string.calculate)
        shot("picked")
        tap(R.string.cancel)
    }
}
