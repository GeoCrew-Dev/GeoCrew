package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.Workspace
import org.junit.Test

/** The layers page with a group in it, and the chart of heights along a line. */
class GroupsAndProfileWalk : Walk() {
    private fun layers() {
        tap(R.string.map_menu)
        tap(R.string.map_layers)
    }

    @Test
    fun aGroup() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        layers()
        val group = if (look.chinese) "水文" else "Water"
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.layer_move_to_group)
        tap(R.string.layer_group_new)
        type(R.string.layer_group_name, group)
        shot("name-typing")
        tap(R.string.save)
        see(group)
        shot("grouped")
        tap(R.string.files_more, beside = group)
        shot("menu")
        tap(R.string.layer_rename)
        shot("rename")
        hideKeyboard()
        tap(R.string.cancel)
        tap(group)
        gone(sample.points)
        shot("folded")
    }

    @Test
    fun heightsAlongALine() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val name = if (look.chinese) "断层剖面" else "Fault profile"
        act(Workspace.OPEN, """{"name": "${sample.project}"}""")
        act(AnalysisActions.PROFILE, """{"layer": "${sample.lines}", "raster": "${sample.dem}", "metres": 50, "name": "$name"}""")
        act(Workspace.CLOSE)
        open(sample.project)
        layers()
        tap(R.string.files_more, beside = name)
        tap(R.string.profile_show)
        see(R.string.profile_exaggeration)
        shot("chart")
        tap(words(R.string.profile_times_option, 5))
        shot("five-times")
    }
}
