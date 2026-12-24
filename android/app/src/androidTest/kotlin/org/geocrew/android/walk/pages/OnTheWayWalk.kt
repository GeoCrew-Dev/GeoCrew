package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** What the map does while the user walks: leading to a point, recording a track, and a ring drawn round what is there. */
class OnTheWayWalk : Walk() {
    private fun sampleMap(): Sample {
        Phone.standAt(Sample.LONGITUDE + 0.01, Sample.LATITUDE + 0.01)
        return Sample(look.chinese).also {
            it.make(this)
            open(it.project)
        }
    }

    private fun tool(group: Int, tool: Int) {
        tap(R.string.map_menu)
        tap(group)
        tap(tool)
    }

    @Test
    fun goToAPoint() {
        sampleMap()
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        tap(R.string.way_button)
        shot("which-way")
        tap(R.string.way_walk)
        see(R.string.way_stop)
        gone(R.string.track_waiting)
        shot("led")
        // 2 m short of it.
        Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE - 0.00002)
        see(R.string.way_here)
        shot("there")
        tap(R.string.way_stop)
        gone(R.string.way_stop)
    }

    @Test
    fun aTrack() {
        val sample = sampleMap()
        tool(R.string.menu_location, R.string.tool_track)
        see(R.string.track_recording)
        for (i in 1..4) {
            val had = graph.tracks.track.value?.points.orEmpty().size
            Phone.standAt(Sample.LONGITUDE + 0.01 + i * 0.0006, Sample.LATITUDE + 0.01 + (i % 2) * 0.0004)
            until("a point of the track where the phone stands now, after the $had it had") { graph.tracks.track.value?.points.orEmpty().size > had }
        }
        shot("recording")
        tap(R.string.track_pause)
        see(R.string.track_paused)
        shot("paused")
        tap(R.string.track_discard)
        shot("discard")
        tap(R.string.cancel)
        tap(R.string.track_resume)
        see(R.string.track_recording)
        tap(R.string.track_finish)
        see(R.string.track_save_title)
        shot("which-layer")
        tap(sample.lines)
        see(words(R.string.track_new_in, sample.lines))
        shot("form")
        tap(R.string.save)
        see(R.string.map_unsaved_short)
        shot("saved")
    }

    @Test
    fun aRing() {
        val sample = sampleMap()
        tool(R.string.menu_edit, R.string.tool_circle)
        val (x, y) = Sample.LONGITUDE to Sample.LATITUDE
        // Round four of the outcrops in the middle, clear of the buttons with the phone sideways.
        for ((dx, dy) in listOf(0.004 to 0.003, 0.015 to 0.003, 0.015 to 0.013, 0.004 to 0.013)) tapMap(x + dx, y + dy)
        shot("ring")
        tap(R.string.circle_done)
        see(R.string.circle_which)
        shot("which-layer")
        tap(sample.points)
        see("D008")
        shot("picked-in-the-table")
    }
}
