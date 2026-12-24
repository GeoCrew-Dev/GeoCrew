package org.geocrew.android.walk.ai

import org.geocrew.android.R
import org.geocrew.android.walk.Walk
import org.geocrew.core.project.sample.SampleData
import org.junit.Test

/** The first time: from the empty home page to the sample project, some of the list done, and the sample deleted again. */
class FirstStepsWalk : Walk() {
    @Test
    fun sampleFromStartToEnd() {
        val data = SampleData(look.chinese)
        open()
        see(R.string.first_try)
        shot("home")
        tap(R.string.first_try)
        see(R.string.first_title, seconds = 60)
        shot("list")
        back()
        gone(R.string.first_title)
        shot("map")
        tap(R.string.map_place)
        shot("which-layer")
        tap(data.outcrops.name)
        tap(R.string.place_here)
        see(R.string.coordinates)
        tap(R.string.save)
        see(words(R.string.first_count, 1, 5))
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = data.outcrops.name)
        tap(R.string.attribute_table)
        see("D001")
        tap(R.string.back)
        see(R.string.map_layers)
        tap(R.string.back)
        see(words(R.string.first_count, 2, 5))
        tap(words(R.string.first_count, 2, 5))
        tap(R.string.first_export)
        shot("three-done")
        tap(R.string.first_delete)
        shot("delete")
        tap(R.string.delete)
        see(R.string.projects_empty_title)
        check(graph.firstSteps.project == null)
    }
}
