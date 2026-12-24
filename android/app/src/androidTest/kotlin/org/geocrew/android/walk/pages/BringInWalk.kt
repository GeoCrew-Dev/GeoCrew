package org.geocrew.android.walk.pages

import java.io.File
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.Projects
import org.junit.Test

/** From the file manager: a file of several layers into a project, and zipping and unzipping. */
class BringInWalk : Walk() {
    private fun folder(name: String, places: String) =
        """<Folder><name>$name</name><Placemark><name>$name 1</name>$places</Placemark></Folder>"""

    @Test
    fun severalLayers() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val (springs, roads) = if (look.chinese) "泉点" to "便道" else "Springs" to "Tracks"
        File(projects, "${Projects.IMPORTS}/map.kml").writeText(
            """<?xml version="1.0" encoding="UTF-8"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document>""" +
                folder(springs, "<Point><coordinates>108.755,34.002</coordinates></Point>") +
                folder(roads, "<LineString><coordinates>108.75,34.0 108.76,34.01</coordinates></LineString>") + "</Document></kml>",
        )
        open()
        tap(R.string.files)
        tap(Projects.IMPORTS)
        tap(R.string.files_more, beside = "map.kml")
        tap(R.string.files_import_to_project)
        tap(sample.project)
        see(R.string.import_which)
        see(springs)
        shot("which-layers")
        tap(roads)
        shot("one-of-two")
        tap(R.string.import_go)
        gone(R.string.import_which, seconds = 30)
        shot("brought-in")
    }

    @Test
    fun zipAndUnzip() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open()
        tap(R.string.files)
        tap(Projects.IMPORTS)
        tap(R.string.files_more, beside = "${sample.points}.geojson")
        tap(R.string.files_zip)
        val zip = "${sample.points}.zip"
        until("$zip on the phone", 30) { File(projects, "${Projects.IMPORTS}/$zip").exists() }
        see(zip)
        shot("zipped")
        // While that is said, the New folder button stands higher; then it comes down over the list's end.
        gone(words(R.string.files_zipped, zip))
        tap(R.string.files_more, beside = zip)
        tap(R.string.files_unzip)
        until("the folder unzipped", 30) { File(projects, "${Projects.IMPORTS}/${sample.points}").isDirectory }
        see(sample.points)
        shot("unzipped")
    }
}
