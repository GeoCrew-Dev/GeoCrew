package org.geocrew.android.walk.team

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** A team dissolved and opened again from the same page, on a real server; then given up for good. */
class BackToTeamWalk : Walk() {
    @Test
    fun dissolvedAndOpenedAgain() {
        val sample = Sample(look.chinese)
        Mate.inTeamOf(this, sample)
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.team_section)
        dissolve()
        shot("dissolved")
        tap(R.string.team_reopen)
        shot("sure")
        tap(R.string.team_reopen_action)
        // The team's own rows are back.
        see(R.string.team_server_moved_hint, seconds = 40)
        gone(R.string.team_forget)
        shot("open-again")
        dissolve()
        tap(R.string.team_forget)
        shot("giving-up")
        tap(R.string.team_forget_action)
        see(R.string.team_share, seconds = 40)
        shot("ones-own")
    }

    private fun dissolve() {
        tap(R.string.team_dissolve)
        tap(R.string.team_dissolve_action)
        see(R.string.team_reopen, seconds = 40)
    }
}
