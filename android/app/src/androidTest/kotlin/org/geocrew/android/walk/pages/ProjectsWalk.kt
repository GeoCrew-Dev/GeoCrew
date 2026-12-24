package org.geocrew.android.walk.pages

import kotlin.math.cos
import kotlin.math.sin
import org.geocrew.android.R
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** From the empty home page to a project with a point in it, and the project's card after. */
class ProjectsWalk : Walk() {
    @Test
    fun makeAProjectAndPlaceAPoint() {
        Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE)
        open()
        see(R.string.projects_empty_title)
        tap(R.string.project_new)
        type(R.string.project_name, "D1")
        shot("new-project-typing")
        tap(R.string.project_create)
        see(R.string.map_menu)
        shot("map-empty")
        tap(R.string.map_place)
        see(R.string.layer_name)
        shot("new-layer")
        tap(R.string.project_create)
        see(R.string.place_here)
        shot("placing")
        tap(R.string.place_here)
        see(words(R.string.place_new_point_in, words(R.string.layer_default_name)))
        shot("point-form")
        tap(R.string.save)
        // The point is in, not yet saved to the file: the map's save, then home.
        see(R.string.map_unsaved_short)
        shot("map-one-point")
        tap(R.string.save)
        gone(R.string.map_unsaved_short)
        tap(R.string.map_leave)
        see("D1")
        shot("home-one-project")
    }

    @Test
    fun openTheSample() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        shot("map")
        // The map is drawn, and in the picture: an outcrop's yellow.
        seeOnMap("#fdd835", Sample.LONGITUDE + 0.006 + 0.001 * sin(2.0), Sample.LATITUDE + 0.001 * cos(3.0) - 0.001)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        shot("point-tapped")
    }
}
