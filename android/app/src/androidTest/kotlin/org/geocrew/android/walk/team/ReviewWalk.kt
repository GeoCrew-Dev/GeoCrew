package org.geocrew.android.walk.team

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** Reviews (protocol v1 15), on a real server: the leader puts a layer under review, returns one feature saying why, and finds it on the map and in the list. */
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
    }
}
