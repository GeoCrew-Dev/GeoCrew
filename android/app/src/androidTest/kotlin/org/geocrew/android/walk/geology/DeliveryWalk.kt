package org.geocrew.android.walk.geology

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.DeliveryTexts
import org.geocrew.storage.Wrong
import org.junit.Test

/** The check before handing over: what is wrong by kind, one of them opened on the map, a work area picked, and all of it packed. */
class DeliveryWalk : Walk() {
    private fun page() {
        tap(R.string.map_menu)
        tap(R.string.menu_data)
        tap(R.string.geo_hand)
    }

    @Test
    fun checkAndPack() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        page()
        // One outcrop has no place, six say nothing, none has a photo; the first unit has a hole in it.
        see(DeliveryTexts.title(Wrong.NO_SHAPE, look.chinese), seconds = 30)
        shot("found")
        // What the page says of itself, over it.
        tap(R.string.manual_help)
        see(if (look.chinese) "交付前检查和打包" else "Check before handing over, and the package")
        shot("help")
        tap(R.string.close)
        tap(DeliveryTexts.title(Wrong.GAP, look.chinese))
        tap(DeliveryTexts.title(Wrong.NO_DESCRIPTION, look.chinese))
        see(sample.firstPoint)
        shot("opened")
        tap(sample.firstPoint)
        see(R.string.coordinates)
        shot("on-the-map")
        tap(R.string.close)
        page()
        tap(R.string.geo_hand_area)
        tap(sample.areas)
        see(DeliveryTexts.title(Wrong.OUTSIDE, look.chinese), seconds = 30)
        shot("work-area")
        scrollTo(R.string.geo_hand_format)
        shot("package")
        tap(R.string.geo_hand_pack)
        see(R.string.share, seconds = 90)
        shot("packed")
        tap(R.string.ok)
    }
}
