package org.geocrew.android.walk.team

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** Tasks (protocol v1 14), on a real server: the leader gives one from the map; one given to them is seen, gone to and done. */
class TaskWalk : Walk() {
    @Test
    fun giveAndDo() {
        val sample = Sample(look.chinese)
        val mate = Mate.inTeamOf(this, sample)
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.task_give)
        shot("pick-place")
        // Right of and below the middle: with the phone on its side the panel lies over the upper half of the map.
        tapMap(Sample.LONGITUDE + 0.024, Sample.LATITUDE + 0.001)
        shot("placed")
        tap(R.string.task_next)
        see(mate.name)
        type(R.string.task_what, if (look.chinese) "把断层往北追到沟口，拍两张照片" else "Follow the fault north to the gully, take two pictures")
        shot("form-typing")
        hideKeyboard()
        tap(mate.name)
        shot("form")
        tap(R.string.task_send)
        gone(R.string.task_what)
        shot("flag")

        val asked = if (look.chinese) "看看桥边的露头" else "Look at the outcrop by the bridge"
        mate.giveTask(asked, Sample.LONGITUDE + 0.02, Sample.LATITUDE + 0.004)
        see(R.string.task_look, seconds = 30)
        shot("news")
        tap(R.string.task_look)
        see(asked)
        shot("card")
        tap(R.string.task_done)
        type(R.string.task_note, if (look.chinese) "量过了，倾向一百二" else "Measured, dips to 120")
        shot("done-typing")
        hideKeyboard()
        tap(R.string.task_done, nth = 0)
        gone(R.string.task_note)
        shot("done")
        tap(R.string.close)

        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.task_title)
        // Done, it stands at the end.
        scrollTo(asked)
        shot("list")
    }
}
