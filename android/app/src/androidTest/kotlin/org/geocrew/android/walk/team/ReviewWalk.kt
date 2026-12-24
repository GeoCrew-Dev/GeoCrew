package org.geocrew.android.walk.team

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/** Reviews (protocol v1 15), on a real server: the leader puts a layer under review, returns one feature saying why, finds it on the map and in the list, passes it, then several at once. */
class ReviewWalk : Walk() {
    @Test
    fun returnAndPass() {
        val sample = Sample(look.chinese)
        Mate.inTeamOf(this, sample)
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.review_layer)
        see(R.string.review_layer_hint)
        shot("layer")
        tap(R.string.review_layer_switch)
        tap(R.string.save)
        gone(R.string.review_layer_hint)
        back()

        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.tool_editors)
        shot("names")
        tap(R.string.names_collector)
        gone(R.string.names_collector)
        shot("collectors-on-map")

        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.review_title)
        see(sample.firstPoint, seconds = 30)
        shot("list")
        tap(sample.firstPoint)
        see(R.string.review_state_pending)
        shot("form")
        tap(R.string.review_return)
        type(R.string.review_return_hint, if (look.chinese) "没量节理" else "Joints not measured")
        shot("return-typing")
        hideKeyboard()
        tap(R.string.review_return)
        see(R.string.review_state_returned)
        shot("returned")
        tap(R.string.close)
        shot("mark")

        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.review_title)
        see(if (look.chinese) "没量节理" else "Joints not measured")
        shot("list-returned")
        tap(sample.firstPoint)
        tap(R.string.review_pass)
        see(R.string.review_state_passed)
        shot("passed")
        // Changed in the form and not saved: what would pass is not what is seen.
        type(if (look.chinese) "岩性" else "Rock", if (look.chinese) "闪长岩" else "Diorite")
        see(R.string.review_form_unsaved)
        gone(R.string.review_undo)
        shot("unsaved")
        hideKeyboard()
        tap(R.string.close)

        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.review_title)
        tap(R.string.review_several)
        tap("D003")
        tap("D004")
        shot("picking")
        tap(R.string.review_pass)
        see(R.string.review_pass_several_body)
        shot("pass-several")
        tap(R.string.review_pass)
        see(R.string.ok)
        shot("several-passed")
        tap(R.string.ok)
        // Picking is over, and the two are off the list.
        gone("D003")
        scrollTo(R.string.review_several)
        val passed = act("review.list", """{"cached": true}""").jsonObject.getValue("layers").jsonArray.single().jsonObject.getValue("passed").jsonPrimitive.content
        check(passed == "3") { "three have passed, not $passed" }
    }
}
