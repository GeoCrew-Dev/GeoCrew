package org.geocrew.android.walk.geology

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.WordActions
import org.junit.Test

/** The word lists: a word of one's own added, the ages and their colours, a list made; and a rock picked in a point's form. */
class WordsWalk : Walk() {
    @Test
    fun wordsAreMadeAndPicked() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val own = if (look.chinese) "碎裂花岗岩" else "Crushed granite"
        // As the app gives it, whatever a walk before left.
        act(WordActions.REMOVE, """{"list": "rocks"}""")
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.menu_data)
        tap(R.string.geo_words)
        shot("rocks")
        type(R.string.geo_words_add, own)
        shot("typing")
        tap(R.string.geo_words_do_add)
        hideKeyboard()
        scrollTo(own)
        shot("added")
        scrollTo(R.string.geo_words_new_list)
        tap(if (look.chinese) "地层时代" else "Ages")
        see(R.string.geo_words_tap_colour)
        shot("ages")
        tap(R.string.geo_words_fields)
        shot("fields")
        tap(R.string.cancel)
        tap(R.string.geo_words_new_list)
        shot("new-list")
        tap(R.string.cancel)
        tap(R.string.back)
        tapMap(Sample.LONGITUDE, Sample.LATITUDE)
        see(R.string.coordinates)
        tap(R.string.geo_words_pick)
        type(R.string.geo_words_find, own.take(4))
        shot("pick")
        tap(own)
        see(own)
        shot("picked")
    }
}
