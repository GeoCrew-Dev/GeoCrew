package org.geocrew.android.walk.map

import android.net.Uri
import java.io.File
import org.geocrew.android.PlaceNames
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.edit.Editing
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** One box for a place's name, coordinates, a bookmark or a feature; the names come from a file added on the way. */
class PlacesWalk : Walk() {
    private val file get() = File(projects, "names-walk.csv")

    @After
    fun forget() {
        graph.placePicker = null
        // Left open by a walk that failed, it would lie over the next one's map.
        graph.search.open = false
        file.delete()
        File(projects, PlaceNames.FOLDER).deleteRecursively()
    }

    private fun toSearch() {
        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.place_search)
    }

    @Test
    fun aPlaceIsFound() {
        look.oneOf(Look.ZH_DARK, Look.EN_WIDE)
        val layer = if (look.chinese) "野外点" else "Points"
        act(Workspace.CREATE, """{"name": "PLACES", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.LAYER_CREATE, """{"name": "$layer", "template": "field-point", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.BOOKMARK_ADD, """{"name": "营地 camp", "longitude": 110.2, "latitude": 34.6, "zoom": 14, "bearing": 0}""")
        act(Editing.START, """{"layer": "$layer"}""")
        act(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [${Sample.LONGITUDE}, ${Sample.LATITUDE}]}, "properties": {"${if (look.chinese) "点名" else "Name"}": "D007"}}""")
        act(Editing.SAVE_ALL)
        act(Workspace.CLOSE)
        file.writeText("名称,类别,经度,纬度\n华山,山峰,110.08,34.48\n小华山,PPL,109.8,34.4\n西安,城市,108.94,34.26\n")
        graph.placePicker = { listOf(Uri.fromFile(file)) }
        open("PLACES")
        toSearch()
        shot("empty")
        tap(R.string.place_files_add)
        scrollTo(counted(R.plurals.place_file_names, 3))
        shot("files")
        // By the first letters of its pinyin, as the phone itself reads Chinese.
        type(R.string.place_search_hint, "hs")
        hideKeyboard()
        see(R.string.place_names)
        see("华山")
        shot("found")
        tap("华山")
        seeOnMap("#ff6d00", 110.08, 34.48)
        see("山峰 · 34.480000, 110.080000")
        shot("marked")
        // Back in the search what was typed is still there; then the others.
        tap(R.string.place_search)
        see("hs")
        tap(R.string.measure_clear)
        type(R.string.place_search_hint, "34.5, 110.1")
        hideKeyboard()
        tap("34.500000, 110.100000")
        seeOnMap("#ff6d00", 110.1, 34.5)
        tap(R.string.place_mark_off)
        gone(R.string.place_mark_off)
        toSearch()
        tap(R.string.measure_clear)
        type(R.string.place_search_hint, "D007")
        hideKeyboard()
        see(R.string.place_in_project)
        shot("feature")
        tap(layer)
        see(R.string.attributes)
        tap(R.string.close)
        toSearch()
        tap(R.string.measure_clear)
        type(R.string.place_search_hint, "camp")
        hideKeyboard()
        tap("营地 camp")
        until("the bookmark's view", 20) { onMap { _, map -> map.cameraPosition.target?.let { Math.abs(it.longitude - 110.2) < 1e-3 && Math.abs(it.latitude - 34.6) < 1e-3 } == true } }
        toSearch()
        tap(R.string.measure_clear)
        type(R.string.place_search_hint, "nowhere at all")
        hideKeyboard()
        see(R.string.place_none)
        shot("none")
    }
}
