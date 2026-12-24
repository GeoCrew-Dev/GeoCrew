package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** A form half filled in: leaving it asks, and when the app is gone and opened again it is there to go on with. */
class HalfDoneWalk : Walk() {
    @Test
    fun aFormIsNotLost() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val note = if (look.chinese) "描述" else "Description"
        val written = if (look.chinese) "灰岩，风化强" else "Limestone, much weathered"
        open(sample.project)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        see(sample.firstPoint)
        // Nothing touched: it closes without a word.
        tap(R.string.close)
        see(R.string.map_menu)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        type(note, written)
        hideKeyboard()
        tap(R.string.close)
        see(R.string.form_leave_title)
        shot("leave")
        tap(R.string.half_go_on)
        see(written)

        // The phone closes the app; the project is opened again.
        until("the form kept", 5) { act("form.draft_read").toString().contains(written) }
        open()
        open(sample.project)
        see(R.string.half_title, seconds = 30)
        see("$note：$written")
        shot("asked")
        tap(R.string.half_go_on)
        see(written)
        shot("again")
        tap(R.string.save)
        see(R.string.map_menu)
        until("nothing kept once saved", 5) { act("form.draft_read").toString() == "{\"draft\":null}" }
    }
}
