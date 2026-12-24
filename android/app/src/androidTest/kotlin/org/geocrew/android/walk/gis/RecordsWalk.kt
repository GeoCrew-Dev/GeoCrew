package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** Several attitudes at one outcrop (ADR 0026): the table for them made in its form, two put in, one changed, a third half done when the app is gone, the table that says whose they are, and the point deleted with them. */
class RecordsWalk : Walk() {
    @Test
    fun severalUnderOnePoint() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val direction = if (look.chinese) "倾向" else "Dip direction"
        val dip = if (look.chinese) "倾角" else "Dip"
        open(sample.project)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        scrollTo(R.string.records_new_kind)
        shot("none-yet")
        tap(R.string.records_new_kind)
        see(R.string.records_kind_about)
        shot("new-kind")
        tap(R.string.records_make)
        val attitudes = words(R.string.records_attitude)
        see(words(R.string.records_count, attitudes, 0))
        shot("empty-table")

        fun add(a: String, b: String) {
            tap(words(R.string.records_add, attitudes))
            see(attitudes)
            type(direction, a)
            type(dip, b)
            hideKeyboard()
            shot("typed-$a")
            tap(R.string.save)
            see("$a · $b")
        }
        add("135", "40")
        see(words(R.string.records_count, attitudes, 1))
        add("310", "65")
        see(words(R.string.records_count, attitudes, 2))
        shot("two")

        tap("310 · 65")
        type(dip, "70")
        hideKeyboard()
        tap(R.string.save)
        see("310 · 70")

        // A third half filled in when the phone closes the app: asked about, and gone on with where it was.
        tap(words(R.string.records_add, attitudes))
        type(direction, "22")
        hideKeyboard()
        until("the record kept", 5) { act("form.draft_read").toString().contains("\"record\"") }
        open()
        open(sample.project)
        see(R.string.half_title, seconds = 30)
        shot("asked")
        tap(R.string.half_go_on)
        see("22")
        shot("again")
        tap(R.string.save)
        see(words(R.string.records_count, attitudes, 3))
        tap(R.string.close)

        // In the table each says whose it is.
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = attitudes)
        tap(R.string.attribute_table)
        see(sample.firstPoint)
        shot("whose")
        tap(R.string.back)
        tap(R.string.back)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        see(sample.firstPoint)

        tap(R.string.feature_delete)
        see(R.string.feature_delete_title)
        shot("delete-both")
        tap(R.string.delete)
        see(R.string.map_menu)
    }
}
