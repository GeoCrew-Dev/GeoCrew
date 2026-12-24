package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** What the form fills in and asks for: set for a field on the layers page, then met in the form of a new point. */
class FieldRulesWalk : Walk() {
    @Test
    fun setAndMet() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val rock = if (look.chinese) "岩性" else "Rock"
        val dip = if (look.chinese) "倾角" else "Dip"
        val name = if (look.chinese) "点名" else "Name"
        val message = if (look.chinese) "倾角不会超过 90" else "No dip is over 90"
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        fun rules(field: String) {
            tap(R.string.files_more, beside = field)
            tap(R.string.rule_item)
            see(words(R.string.rule_title, field))
        }
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.layer_fields)

        rules(rock)
        tap(R.string.rule_last)
        tap(R.string.rule_required)
        shot("rock")
        tap(R.string.save)
        gone(words(R.string.rule_title, rock))

        rules(name)
        tap(R.string.rule_unique)
        tap(R.string.save)
        gone(words(R.string.rule_title, name))

        rules(dip)
        tap(R.string.rule_check)
        // A bracket left open: the dialog stays, and says so under the condition.
        type(R.string.rule_check_label, "(\"$dip\" <= 90")
        shot("condition-typing")
        tap(R.string.save)
        see(R.string.expression_failed_open)
        type(R.string.rule_check_label, "\"$dip\" <= 90")
        type(R.string.rule_message, message)
        if (look == Look.EN_LIGHT) {
            dark(true)
            see(message)
            shot("gone-dark")
            dark(false)
        }
        tap(R.string.save)
        gone(R.string.rule_message)
        shot("fields")
        back()
        back()

        // A new point: the rock is the last one's, the name the next.
        see(R.string.map_menu)
        tap(R.string.map_place)
        tap(sample.points)
        tap(R.string.place_here)
        see(if (look.chinese) "灰岩" else "Limestone")
        shot("filled-in")
        type(dip, "95")
        see(message)
        type(name, "D001")
        see(words(R.string.rule_repeated, "#1"))
        shot("said")
        tap(R.string.save)
        see(counted(R.plurals.rule_warn_title, 2))
        shot("warned")
        tap(R.string.rule_warn_back)
        type(dip, "35")
        type(name, "D100")
        hideKeyboard()
        gone(message)
        tap(R.string.save)
        see(R.string.map_menu)
    }
}
