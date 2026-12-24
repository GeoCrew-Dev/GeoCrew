package org.geocrew.android.walk.map

import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.android.LineWalker
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Phone
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.tracks.WalkEvent
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** A line walked along on the map: on it, off it and told so, back, and from its other end. */
class LineWalkingWalk : Walk() {
    private val told = CopyOnWriteArrayList<Pair<WalkEvent, String>>()

    @After
    fun forget() = InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.walker.stop() }

    // Three hundred metres and some, straight north.
    private fun project(name: String) {
        act(Workspace.CREATE, """{"name": "WALK", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.LAYER_CREATE, """{"name": "$name", "template": "field-line"}""")
        act(Editing.START, """{"layer": "$name"}""")
        val feature = buildJsonObject {
            put("layer", name)
            putJsonObject("geometry") {
                put("type", "LineString")
                putJsonArray("coordinates") { for (i in 0..3) addJsonArray { add(Sample.LONGITUDE); add(Sample.LATITUDE + i * 1e-3) } }
            }
        }
        act(Editing.ADD, feature.toString())
        act(Editing.SAVE_ALL)
        act(Workspace.CLOSE)
    }

    @Test
    fun aLineIsFollowed() {
        look.oneOf(Look.ZH_BIG, Look.EN_WIDE)
        project("ROUTE")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            graph.walker.teller = object : LineWalker.Teller {
                override fun tell(event: WalkEvent, words: String, aloud: Boolean) {
                    told += event to words
                }

                override fun quiet() = Unit
            }
        }
        Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE)
        open("WALK")
        // The line across the middle of the map, clear of what lies over the map above and below.
        act("map.go_to", """{"longitude": ${Sample.LONGITUDE}, "latitude": ${Sample.LATITUDE + 1.5e-3}, "zoom": 16}""")
        until("the map to be where the line is") { onMap { _, map -> map.cameraPosition.zoom >= 15.9 } }
        tapMap(Sample.LONGITUDE, Sample.LATITUDE + 1.4e-3)
        tap(R.string.walk_button)
        see(R.string.walk_from)
        shot("dialog")
        tap(R.string.walk_start)
        until("the walk to begin", 30) { graph.walker.place != null }
        seeOnMap("#00c853", Sample.LONGITUDE, Sample.LATITUDE + 1.1e-3)
        Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE + 1e-3)
        until("a hundred metres done", 30) { (graph.walker.place?.along ?: 0.0) in 105.0..117.0 }
        shot("on-it")
        // Some ninety metres east of it: the way back is west.
        Phone.standAt(Sample.LONGITUDE + 1e-3, Sample.LATITUDE + 1e-3)
        until("being told", 40) { told.any { it.first == WalkEvent.STRAYED } }
        val words = told.first { it.first == WalkEvent.STRAYED }.second
        check((if (look.chinese) "往西走" else "go west") in words) { words }
        seeOnMap("#ff6d00", Sample.LONGITUDE + 5e-4, Sample.LATITUDE + 1e-3)
        shot("strayed")
        Phone.standAt(Sample.LONGITUDE, Sample.LATITUDE + 1.2e-3)
        until("being told of being back", 40) { told.any { it.first == WalkEvent.BACK } }
        // From the other end there are 133 m to go.
        tap(R.string.walk_turn)
        until("the other way", 30) { (graph.walker.place?.left ?: 0.0) in 125.0..141.0 }
        shot("other-way")
        tap(R.string.walk_hush)
        see(R.string.walk_aloud)
        tap(R.string.walk_aloud)
        tap(R.string.walk_stop)
        gone(R.string.walk_turn)
    }
}
