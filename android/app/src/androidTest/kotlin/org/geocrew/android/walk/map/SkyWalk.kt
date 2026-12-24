package org.geocrew.android.walk.map

import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Walk
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** The sun and the norths, where the phone stands and then where the map looks. */
class SkyWalk : Walk() {
    @After
    fun leave() = Phone.leave()

    @Test
    fun theSunAndTheNorths() {
        look.oneOf(Look.ZH_BIG, Look.EN_WIDE)
        act(Workspace.CREATE, """{"name": "SKY", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.CLOSE)
        Phone.standAt(108.94, 34.26)
        open("SKY")
        // Where the grid's lines lean the other way: west of the meridian of the zone, and east of that of the wide one.
        act("map.go_to", """{"longitude": 119.0, "latitude": 40, "zoom": 13}""")
        tap(R.string.map_menu)
        tap(R.string.menu_location)
        tap(R.string.sky_title)
        until("the phone's place", 20) { shows("108.9400°E 34.2600°N") }
        see(R.string.sky_rise)
        shot("here")
        tap(R.string.sky_day_after)
        see(R.string.sky_today)
        tap(R.string.sky_map_middle)
        until("the map's place", 10) { shows("119.0000°E 40.0000°N") }
        tap(R.string.sky_zone_6)
        see(R.string.sky_already)
        shot("map")
        tap(R.string.close)
        see(R.string.map_menu)
    }
}
