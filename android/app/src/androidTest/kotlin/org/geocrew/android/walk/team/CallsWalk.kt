package org.geocrew.android.walk.team

import org.geocrew.android.R
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** Calls for help, roll calls and outings (protocol v1 11.6), on a real server: another's call takes the screen and leads there; the user's own. */
class CallsWalk : Walk() {
    @Test
    fun helpAndRoll() {
        val sample = Sample(look.chinese)
        val mate = Mate.inTeamOf(this, sample)
        Phone.standAt(Sample.LONGITUDE + 0.004, Sample.LATITUDE + 0.004)
        open(sample.project)
        val words = if (look.chinese) "崴了脚，走不动" else "Twisted my ankle, cannot walk"
        val call = mate.callForHelp(words, Sample.LONGITUDE + 0.02, Sample.LATITUDE + 0.01)
        see(words, seconds = 30)
        shot("alarm")
        tap(R.string.call_coming)
        gone(words)
        shot("on-the-way")
        mate.end(call)

        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.call_title)
        see(R.string.call_help_hold)
        shot("calls")
        type(R.string.call_help_text, if (look.chinese) "在沟里，天快黑了" else "In the gully, it is getting dark")
        shot("help-typing")
        hideKeyboard()
        // A tap is not enough: nothing goes.
        tap(R.string.call_help_hold)
        gone(R.string.call_help_mine)
        hold(R.string.call_help_hold, seconds = 4)
        see(R.string.call_help_mine)
        shot("help-sent")
        tap(R.string.call_help_over)
        // Above what is over by now: with the phone on its side that is a page of its own.
        scrollTo(R.string.call_help_hold)

        tap(R.string.call_roll, nth = 0)
        see(R.string.call_roll_due)
        shot("roll-form")
        tap(R.string.cancel)
        tap(R.string.call_outing, nth = 0)
        type(R.string.call_outing_where, if (look.chinese) "北坡三号沟" else "Gully three, north slope")
        shot("outing-typing")
        hideKeyboard()
        // When they are back is theirs to say.
        tap(R.string.task_when_set)
        // Held sideways the date is typed, with the keyboard up.
        hideKeyboard()
        tap(R.string.ok)
        hideKeyboard()
        tap(R.string.ok)
        shot("outing-form")
        tap(R.string.call_outing_send)
        see(R.string.call_outing_back)
        shot("outing")
    }
}
