package org.geocrew.android.walk.team

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** A prefix for one's own point names, and a name two members gave their points, on a real server. */
class SameNamesWalk : Walk() {
    @Test
    fun twoPeoplesD001() {
        val sample = Sample(look.chinese)
        val mate = Mate.inTeamOf(this, sample)
        mate.place(sample.points, if (look.chinese) "点名" else "Name", sample.firstPoint, 114.401, 30.601)
        act("project.open", """{"name": "${sample.project}"}""")
        act("sync.now")
        act("project.close")
        open()
        tap(R.string.settings)
        tap(R.string.settings_name_prefix)
        type(R.string.settings_name_prefix_label, if (look.chinese) "李" else "L")
        shot("prefix")
        hideKeyboard()
        tap(R.string.save)
        see(words(R.string.settings_name_prefix_on, if (look.chinese) "李D001" else "LD001"))
        tap(R.string.back)
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.team_section)
        tap(R.string.same_names_title)
        see(words(R.string.same_names_of, mate.name), seconds = 30)
        shot("used-twice")
        tap(words(R.string.same_names_of, mate.name))
        see(R.string.map_menu)
        shot("on-the-map")
    }
}
