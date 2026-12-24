package org.geocrew.android.walk.team

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The team's statistics (protocol v1 16), on a real server: from the team's page, by person, day and layer, then one layer by its kinds. */
class StatsWalk : Walk() {
    @Test
    fun countWhatWasCollected() {
        val sample = Sample(look.chinese)
        Mate.inTeamOf(this, sample)
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.project_section)
        tap(R.string.team_section)
        tap(R.string.stats_title)
        see(R.string.stats_by_person, seconds = 30)
        shot("week")
        scrollTo(R.string.stats_by_day)
        shot("days")
        scrollTo(sample.points)
        shot("layers")
        tap(sample.points)
        // Coloured by nothing: the user says what to divide by.
        tap(if (look.chinese) "岩性" else "Rock")
        scrollTo(if (look.chinese) "花岗岩" else "Granite")
        shot("kinds")
        tap(R.string.back)
        tap(R.string.stats_own)
        shot("own-days")
        tap(R.string.back)
        // The team's page, from its top: in big text the row is below the fold.
        scrollTo(R.string.stats_title)
    }
}
