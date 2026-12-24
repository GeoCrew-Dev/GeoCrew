package org.geocrew.android.walk.map

import java.io.File
import java.util.Locale
import kotlin.math.hypot
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.android.R
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Walk
import org.geocrew.storage.RasterActions
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** Contours of what the map shows: none without heights, then drawn, drawn closer on zooming in, and gone again. */
class ContoursWalk : Walk() {
    private val dem get() = File(projects, "cone-walk.asc")

    @After
    fun forget() {
        graph.contours.on = false
        projects.listFiles().orEmpty().filter { it.name.startsWith("cone-walk.") }.forEach { it.delete() }
    }

    private fun toContours() {
        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.contours)
    }

    @Test
    fun theGroundIsDrawnInLines() {
        look.oneOf(Look.ZH_DARK, Look.EN_LIGHT)
        act(Workspace.CREATE, """{"name": "CONTOURS", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.CLOSE)
        open("CONTOURS")
        toContours()
        see(R.string.contours_no_heights)
        shot("no-heights")
        tap(R.string.ok)
        // Home again, for the raster to be there when the project opens.
        tap(R.string.map_leave)
        see(R.string.project_new)
        // A cone a thousand metres high at 110, 34, down ten metres in every thousandth of a degree.
        val rows = (0 until 100).joinToString("\n") { r -> (0 until 100).joinToString(" ") { c -> "%.2f".format(Locale.ROOT, 1000 - 10 * hypot(c - 49.5, r - 49.5)) } }
        dem.writeText("ncols 100\nnrows 100\nxllcorner 109.95\nyllcorner 33.95\ncellsize 0.001\nNODATA_value -9999\n$rows\n")
        File(projects, "cone-walk.prj").writeText("""GEOGCS["WGS 84",DATUM["WGS_1984",SPHEROID["WGS 84",6378137,298.257223563]],PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433]]""")
        act(Workspace.OPEN, """{"name": "CONTOURS"}""")
        act(RasterActions.ADD, buildJsonObject { put("path", dem.path); put("name", "CONE") }.toString())
        act(Workspace.CLOSE)
        open("CONTOURS")
        act("map.go_to", """{"longitude": 110.02, "latitude": 34, "zoom": 13}""")
        toContours()
        until("contours", 30) { graph.contours.drawn?.any == true }
        val wide = checkNotNull(graph.contours.drawn).interval
        see("CONE")
        // The ring at 800 m, a thick one whatever the interval, is twenty cells from the top.
        seeOnMap("#8d4a1c", 110.02, 34.0)
        shot("drawn")
        act("map.go_to", """{"longitude": 110.02, "latitude": 34, "zoom": 16}""")
        until("closer contours", 30) { graph.contours.drawn?.let { it.any && it.interval < wide } == true }
        shot("closer")
        act("map.go_to", """{"longitude": 120, "latitude": 30, "zoom": 12}""")
        until("none elsewhere", 30) { graph.contours.drawn == null }
        see(R.string.contours_none)
        tap(R.string.contours_off)
        gone(R.string.contours_off)
    }
}
