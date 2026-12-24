package org.geocrew.android.walk.geology

import java.io.File
import org.geocrew.android.R
import org.geocrew.android.walk.Walk
import org.geocrew.storage.ImportActions
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.junit.Assert.assertFalse
import org.junit.Test

/** Rocks' patterns and faults' teeth, chosen on the style's page and really drawn on the map: teeth on the side they were asked for. */
class PatternsWalk : Walk() {
    private val project get() = if (look.chinese) "花纹" else "Patterns"
    private val rock get() = if (look.chinese) "岩性" else "Rock"
    private val coal get() = if (look.chinese) "煤层" else "Coal seam"
    private val granite get() = if (look.chinese) "花岗岩" else "Granite"

    private fun add(name: String, vararg features: Pair<String, String>) {
        val file = File(File(projects, Projects.IMPORTS).apply { mkdirs() }, "$name.geojson")
        file.writeText(
            """{"type": "FeatureCollection", "features": [${features.joinToString { (properties, geometry) -> """{"type": "Feature", "properties": {$properties}, "geometry": $geometry}""" }}]}""",
        )
        act(ImportActions.IMPORT, """{"path": "${file.path}"}""")
    }

    private fun box(west: Double, south: Double, east: Double, north: Double) =
        """{"type": "Polygon", "coordinates": [[[$west, $south], [$east, $south], [$east, $north], [$west, $north], [$west, $south]]]}"""

    @Test
    fun aMapOfRocksAndAFault() {
        act(Workspace.CREATE, """{"name": "$project", "language": "${if (look.chinese) "zh" else "en"}"}""")
        val units = if (look.chinese) "地层" else "Units"
        val faults = if (look.chinese) "断层" else "Faults"
        // Two units side by side north of a fault that goes east; nothing south of it.
        add(units, "\"$rock\": \"$coal\"" to box(108.000, 34.004, 108.004, 34.008), "\"$rock\": \"$granite\"" to box(108.004, 34.004, 108.008, 34.008))
        add(faults, "\"$rock\": \"F1\"" to """{"type": "LineString", "coordinates": [[108.0, 34.002], [108.008, 34.002]]}""")
        act(
            Workspace.LAYER_STYLE,
            """{"layer": "$units", "style": {"field": "$rock", "fill": 0, "stroke": "#004d40", "classes": [{"value": "$coal", "color": "#00bfa5"}, {"value": "$granite", "color": "#00bfa5"}]}}""",
        )
        act(Workspace.LAYER_STYLE, """{"layer": "$faults", "style": {"color": "#d50000", "width": 8}}""")
        act(Workspace.CLOSE)
        open(project)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = units)
        tap(R.string.style)
        tap(R.string.geo_pattern_by_name)
        shot("by-name")
        tap(R.string.save)
        tap(R.string.files_more, beside = faults)
        tap(R.string.style)
        tap(R.string.geo_mark_thrust)
        see(R.string.geo_mark_side_hint)
        shot("teeth")
        tap(R.string.save)
        shot("legend")
        tap(R.string.back)
        // Coal is nearly all dark: its tile is, seen anywhere in it, clear of its edges. With the phone on its side a button may lie over the middle.
        until("coal's pattern") { listOf(34.005, 34.006, 34.007).any { drawnAlong("#004d40", 108.0006 to it, 108.0034 to it) } }
        // Beside the line, clear of its own eight dp: teeth on the right of the way it goes, east, which is the south.
        fun side(of: Double) = (108.0 to of) to (108.008 to of)
        val (south, north) = 34.00175 to 34.00225
        until("teeth south of the fault") { side(south).let { (a, b) -> drawnAlong("#d50000", a, b) } }
        assertFalse("teeth on the wrong side", side(north).let { (a, b) -> drawnAlong("#d50000", a, b) })
        shot("map")
    }
}
