package org.geocrew.android.walk.map

import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.sin
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.project.PositionField
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** The mean of positions taken standing still, and what a point keeps of how it was found: fields added on the layers page, filled in by the form. */
class AverageWalk : Walk() {
    @Volatile private var standing = true

    // The phone's position as it wanders round where it stands: about a metre, and now and then 60 m off.
    private fun wander() {
        thread(isDaemon = true) {
            var i = 0
            while (standing) {
                val off = if (i % 9 == 7) 60.0 else 1.0
                Phone.standAt(Sample.LONGITUDE + off * cos(i * 0.9) / 92_300, Sample.LATITUDE + off * sin(i * 0.9) / 110_900)
                i++
                Thread.sleep(1_000)
            }
        }
    }

    @After
    fun stop() {
        standing = false
    }

    @Test
    fun aPointPutAtTheMean() {
        look.oneOf(Look.ZH_BIG, Look.EN_WIDE)
        val language = if (look.chinese) "zh" else "en"
        val layer = if (look.chinese) "基点" else "Bases"
        act(Workspace.CREATE, """{"name": "MEAN", "language": "$language"}""")
        act(Workspace.LAYER_CREATE, """{"name": "$layer", "language": "$language"}""")
        act(Workspace.CLOSE)
        open("MEAN")
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = layer)
        tap(R.string.layer_fields)
        tap(R.string.field_add)
        tap(R.string.type_position)
        see(R.string.position_fields_hint)
        shot("fields")
        tap(R.string.field_add)
        val (error, source, height) = PositionField.entries.map { it.name(language) }
        see(error)
        see(height)
        back()
        back()

        wander()
        tap(R.string.map_place)
        tap(layer)
        see(R.string.place_here)
        tap(R.string.average_open)
        see(R.string.average_stand)
        shot("how-long")
        tap(counted(R.plurals.average_seconds, 10))
        tap(R.string.average_start)
        until("some readings", 30) { shows(counted(R.plurals.average_used, 5)) }
        shot("measuring")
        until("the end of the ten seconds", 30) { shows(words(R.string.average_use)) }
        check((1..2).any { shows(counted(R.plurals.average_strayed, it)) }) { "the one 60 m off was not left out" }
        shot("done")
        tap(R.string.average_use)
        // The phone said four metres: a mean of ten seconds is no better.
        see("±4.0 m")
        tap(R.string.place_here)
        see(error)
        check(shows("4")) { "the form has no position error" }
        scrollTo(height)
        see("812")
        shot("form")
        // Typed coordinates are not where the phone was: the fields empty again.
        type(R.string.latitude, "34.5")
        until("the height emptied") { !shows("812") }
        shot("by-hand")
        hideKeyboard()
        tap(R.string.average_open)
        shot("again")
        tap(R.string.cancel)
        see(source)
    }
}
