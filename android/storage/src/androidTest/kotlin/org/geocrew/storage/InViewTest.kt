package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Views
import org.junit.Test
import org.junit.runner.RunWith

// Which features show in a part of the map ([fidsInView]), found by the spatial index: the same as looking at every one.
@RunWith(AndroidJUnit4::class)
class InViewTest : AnalysisBench("in-view") {
    // By looking at each feature of the layer, as an export did before it had the index.
    private fun byLooking(layer: Project.Layer, view: Shapes.Box): Set<Long> {
        val features = LayerFilters.saved(workspace.current!!, layer.name)
        val at = Crs.transform(features.map { it.geometry }, layer.srs!!, Crs.LONGITUDE_LATITUDE)
        return features.indices.filter { Views.shows(at[it], view) }.mapTo(HashSet()) { features[it].fid }
    }

    @Test
    fun theIndexFindsWhatLookingAtEachFinds() {
        val random = Random(20261224)
        done(run(Workspace.CREATE, """{"name": "看得到的", "language": "zh"}"""))
        fun position() = "[${114.0 + random.nextDouble(-0.4, 0.4)}, ${30.6 + random.nextDouble(-0.4, 0.4)}]"
        fun near(at: String, by: Double) = at.trim('[', ']').split(", ").map { it.toDouble() }.let { (x, y) -> "[${x + random.nextDouble(-by, by)}, ${y + random.nextDouble(-by, by)}]" }
        val shapes = (1..300).map { i ->
            val a = position()
            when {
                i % 25 == 0 -> null
                i % 41 == 0 -> """{"type": "Point", "coordinates": [${-70 + random.nextDouble()}, ${-33 + random.nextDouble()}]}"""
                i % 3 == 0 -> """{"type": "Point", "coordinates": $a}"""
                // Some lines of 200 km, which a projection bends; some areas so big that a view lies within them.
                i % 3 == 1 -> """{"type": "LineString", "coordinates": [$a, ${near(a, if (i % 4 == 0) 2.0 else 0.03)}, ${near(a, 0.03)}]}"""
                else -> near(a, 0.02).let { b -> """{"type": "Polygon", "coordinates": [[$a, $b, ${near(a, if (i % 4 == 0) 0.9 else 0.02)}, $a]]}""" }
            }
        }
        layer("经纬度", "field-point", emptyList())
        val project = workspace.current!!
        val fields = project.target("经纬度").store.fields
        val features = org.geocrew.core.edit.packedFeatures(
            shapes.mapIndexed { i, g -> """{"fid": ${i + 1}, "geometry": $g, "properties": {"类": "${if (i % 2 == 0) "甲" else "乙"}"}}""" }.joinToString(", ", "[", "]"),
        )
        // The same in longitude and latitude, in a projection of the region with its false easting, in Web Mercator, and on another datum.
        for (srs in listOf("EPSG:4490", "EPSG:4526", "EPSG:3857", "EPSG:4610")) {
            val at = Crs.transform(features.map { it.geometry }, "EPSG:4490", srs)
            importRows(project, "GEOMETRY", srs, fields, features.mapIndexed { i, f -> at[i] to f.properties }, srs)
        }
        fun check(what: String): Int {
            var found = 0
            for (srs in listOf("EPSG:4490", "EPSG:4526", "EPSG:3857", "EPSG:4610")) {
                val own = workspace.current!!.layers.single { it.name == srs }
                val views = (1..60).map { i ->
                    val side = listOf(0.0, 0.0005, 0.02, 0.3)[i % 4]
                    val x = 114.0 + random.nextDouble(-0.5, 0.5)
                    val y = 30.6 + random.nextDouble(-0.5, 0.5)
                    Shapes.Box(x, y, x + side, y + side * 0.7)
                } + listOf(Shapes.Box(-180.0, -89.0, 180.0, 89.0), Shapes.Box(-71.0, -34.0, -69.0, -32.0), Shapes.Box(100.0, 10.0, 130.0, 50.0))
                for (view in views) {
                    val by = byLooking(own, view)
                    assertEquals(by, fidsInView(workspace.current!!, own, view), "$what, $srs, $view")
                    found += by.size
                }
            }
            return found
        }
        assertTrue(check("as made") > 500, "enough shows for this to prove something")
        for (srs in listOf("EPSG:4490", "EPSG:4526")) filter(srs, "\"类\" = '甲'")
        check("with a filter")
        // Opened again: each layer has its index by now.
        run(Workspace.CLOSE)
        done(run(Workspace.OPEN, """{"name": "看得到的"}"""))
        check("opened again")
        // The index follows the edits saved.
        run(Editing.START, """{"layer": "EPSG:4526"}""")
        for (fid in 1..40) run(Editing.DELETE, """{"layer": "EPSG:4526", "fid": $fid}""")
        done(run(Editing.SAVE_ALL))
        check("after deleting some")
    }

    @Test
    fun aViewTooWideForAProjectionIsNotTurnedIntoABox() {
        assertNull(boxIn(Shapes.Box(-180.0, -80.0, 180.0, 80.0), "EPSG:4526"))
        assertNull(boxIn(Shapes.Box(0.0, 88.0, 1.0, 89.0), "EPSG:3857"))
        // By pyproj 3.8.0, 114.3 east and 30.6 north in EPSG:4526 are 38528770.2373, 3386666.2506.
        val box = assertNotNull(boxIn(Shapes.Box(114.3, 30.6, 114.3, 30.6), "EPSG:4526"))
        assertEquals(38528770.2373, box.minX, 0.02)
        assertEquals(3386666.2506, box.maxY, 0.02)
    }
}
