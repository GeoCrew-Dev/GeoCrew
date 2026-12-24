package org.geocrew.android.walk.pages

import org.geocrew.android.R
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** A point's form with everything it opens, a line drawn on the map, and leaving with edits not saved. */
class FeatureWalk : Walk() {
    @Test
    fun aPoint() {
        Phone.standAt(Sample.LONGITUDE + 0.004, Sample.LATITUDE + 0.004)
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        see(R.string.coordinates)
        shot("form")
        type(if (look.chinese) "描述" else "Description", if (look.chinese) "风化较强，节理发育" else "Weathered, many joints")
        shot("form-typing")
        dark(!look.dark)
        see(if (look.chinese) "风化较强，节理发育" else "Weathered, many joints")
        dark(look.dark)
        hideKeyboard()
        tap(R.string.clino_title)
        shot("measure-attitude")
        tap(R.string.close)
        tap(R.string.feature_delete)
        shot("delete")
        tap(R.string.cancel)
        tap(R.string.save)
        see(R.string.map_unsaved_short)
        tap(R.string.map_leave)
        shot("leave-unsaved")
        tap(R.string.cancel)
    }

    @Test
    fun aLine() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.menu_edit)
        tap(R.string.tool_add_feature)
        shot("pick-layer")
        tap(R.string.layer_kind_line)
        shot("pick-line-layer")
        tap(sample.lines)
        shot("draw-start")
        tapMap(Sample.LONGITUDE + 0.006, Sample.LATITUDE + 0.02)
        tapMap(Sample.LONGITUDE + 0.016, Sample.LATITUDE + 0.022)
        tapMap(Sample.LONGITUDE + 0.026, Sample.LATITUDE + 0.018)
        shot("draw-three")
        // Its panel at the top has one as well.
        tap(R.string.cancel, nth = 1)
        shot("draw-drop")
        tap(R.string.cancel)
        tap(R.string.draw_finish)
        shot("line-form")
        tap(R.string.close)
    }
}
