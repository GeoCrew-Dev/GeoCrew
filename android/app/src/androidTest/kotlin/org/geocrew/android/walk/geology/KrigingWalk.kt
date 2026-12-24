package org.geocrew.android.walk.geology

import java.io.File
import kotlin.math.sin
import org.geocrew.android.R
import org.geocrew.android.walk.Walk
import org.geocrew.storage.ImportActions
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.junit.Test

/** Kriging: a layer's numbers looked at, the variogram changed by hand, and a raster with its errors made and shown on the map. */
class KrigingWalk : Walk() {
    @Test
    fun aRasterBetweenSamples() {
        val project = if (look.chinese) "品位" else "Grades"
        val layer = if (look.chinese) "采样点" else "Samples"
        val field = if (look.chinese) "品位" else "Grade"
        act(Workspace.CREATE, """{"name": "$project", "language": "${if (look.chinese) "zh" else "en"}"}""")
        val rows = (0 until 64).joinToString { k -> (k % 8 to k / 8).let { (i, j) -> """{"type": "Feature", "properties": {"$field": ${10 + i * 2.0 + j + 4 * sin(i * 0.8 + j)}}, "geometry": {"type": "Point", "coordinates": [${108 + i * 0.001}, ${34 + j * 0.001}]}}""" } }
        val file = File(File(projects, Projects.IMPORTS).apply { mkdirs() }, "$layer.geojson").apply { writeText("""{"type": "FeatureCollection", "features": [$rows]}""") }
        act(ImportActions.IMPORT, """{"path": "${file.path}"}""")
        act(Workspace.CLOSE)
        open(project)
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(R.string.krige)
        // The one layer of points is picked already.
        tap(R.string.krige_field)
        tap(field, nth = 0)
        said(Regex(if (look.chinese) "用了 64 个点.*" else "64 points used.*"))
        shot("variogram")
        tap(R.string.krige_spherical)
        said(Regex(if (look.chinese) "球状，.*" else "Spherical, .*"))
        tap(R.string.krige_own)
        type(R.string.krige_nugget, "2")
        shot("own")
        hideKeyboard()
        said(Regex(if (look.chinese) "球状，块金值 2，.*" else "Spherical, nugget 2,.*"))
        type(R.string.krige_cell, "20")
        shot("typing")
        hideKeyboard()
        tap(R.string.krige_make)
        see(R.string.krige_show, seconds = 90)
        shot("made")
        tap(R.string.krige_show)
        see(R.string.map_menu)
        shot("on-map")
    }
}
