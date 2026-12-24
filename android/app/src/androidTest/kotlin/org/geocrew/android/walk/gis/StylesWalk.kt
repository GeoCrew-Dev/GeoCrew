package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** A layer's style: one class with a line of its own, labels worded by an expression, seen on the map; then the style on other layers and in a file. */
class StylesWalk : Walk() {
    private fun more(layer: String, item: Int) {
        tap(R.string.files_more, beside = layer)
        tap(item)
    }

    @Test
    fun aClassOfItsOwnThenTheStyleElsewhere() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val limestone = if (look.chinese) "灰岩" else "Limestone"
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(sample.areas)
        more(sample.areas, R.string.style)
        see(limestone)
        shot("style")
        tap(words(R.string.look_of, limestone))
        tap(R.string.line_dash_dot)
        shot("look")
        tap(R.string.ok)
        tap(R.string.style_label_words)
        type(R.string.style_label_expression, if (look.chinese) "\"岩性\" || '（测）'" else "\"Rock\" || ' (seen)'")
        shot("words-typing")
        hideKeyboard()
        scrollTo(R.string.style_label_halo)
        shot("labels")
        tap(R.string.save)
        gone(R.string.style_label_words)
        shot("legend")

        more(sample.areas, R.string.style_use)
        // Scrolled to first: a tap that had to scroll is done again when nothing seems to change, and unticks it.
        for (layer in listOf(sample.points, sample.lines)) {
            scrollTo(layer)
            tap(layer)
        }
        shot("copy")
        tap(R.string.style_copy_do)
        see(counted(R.plurals.style_copied, 2))
        // The outcrops have a rock to go by; the faults have none, and it is said.
        val rock = if (look.chinese) "岩性" else "Rock"
        see(words(R.string.style_lost_field, sample.lines, rock))
        check(!shows(words(R.string.style_lost_field, sample.points, rock))) { "the outcrops have the field" }
        shot("copied")
        tap(R.string.ok)

        more(sample.areas, R.string.style_use)
        tap(R.string.style_use_save)
        shot("save")
        tap(R.string.style_save_do)
        see(R.string.share)
        shot("saved")
        tap(R.string.ok)
        more(sample.lines, R.string.style_use)
        tap(R.string.style_use_file)
        see(words(R.string.style_file_of, sample.areas))
        tap(words(R.string.style_file_of, sample.areas))
        shot("file")
        tap(R.string.style_file_do)
        see(counted(R.plurals.style_copied, 1))
        shot("taken")
        tap(R.string.ok)

        tap(R.string.back)
        see(R.string.map_menu)
        // The upper edge of the limestone in the west, broken: there is always a stroke within 16 pixels.
        seeOnMap("#4fc3f7", Sample.LONGITUDE + 0.0025, Sample.LATITUDE + 0.021)
        shot("map")
    }
}
