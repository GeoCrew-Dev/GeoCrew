package org.geocrew.android.walk.gis

import java.io.File
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.nativelib.VectorDataset
import org.geocrew.storage.Projects
import org.junit.Test

/** A Shapefile without its .prj goes into a project: what its numbers tell, the datum asked for, and the small map, before it is imported. */
class UnplacedWalk : Walk() {
    // The sample's middle is at 108.75, 34.0: with pyproj 3.7 that is 36569289.3, 3763915.0 in CGCS2000's zone 36, and 569289.3 without the zone.
    private fun shapefile(name: String, east: Double) {
        val folder = File(projects, Projects.IMPORTS)
        VectorDataset.create(File(folder, "$name.shp").path, "ESRI Shapefile").use { ds ->
            ds.createLayer(name, "LINESTRING", null, """[{"name": "n", "type": "integer"}]""")
            for (i in 0..3) ds.add(name, """{"geometry": {"type": "LineString", "coordinates": [[$east, ${3763815.0 + i * 100}], [${east + 400}, ${3763815.0 + i * 100}]]}, "properties": {"n": $i}}""")
        }
        check(!File(folder, "$name.prj").exists())
    }

    @Test
    fun aFileThatDoesNotSayItsSystem() {
        val sample = Sample(look.chinese).also { it.make(this) }
        shapefile("zoned", 36569289.3)
        shapefile("bare", 569289.3)
        open()
        tap(R.string.files)
        tap(Projects.IMPORTS)
        tap(R.string.files_more, beside = "zoned.shp")
        tap(R.string.files_import_to_project)
        tap(sample.project)
        see(words(R.string.place_title, "zoned.shp"), seconds = 30)
        see(words(R.string.place_zoned, "36569289", 36, 3, 108))
        see(words(R.string.place_at, "108.7500°E 34.0000°N"))
        shot("zone-told")
        scrollTo(R.string.place_datum_hint)
        shot("datum")
        tap(R.string.place_china_2000)
        tap(R.string.import_go)
        see(words(R.string.files_imported_to, sample.project), seconds = 30)
        shot("imported")
        tap(R.string.files_open)

        // With no zone in front the meridian is asked for, those near the project first; a wrong one is seen to be far off.
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see("zoned")
        tap(R.string.layer_from_file)
        tap(Projects.IMPORTS)
        tap(R.string.files_more, beside = "bare.shp")
        tap(words(R.string.files_import_to, sample.project))
        see(words(R.string.place_unzoned, "569289"), seconds = 30)
        shot("no-zone")
        tap("111°E")
        see(words(R.string.place_at, "111.7500°E 34.0000°N"))
        shot("wrong-meridian")
        tap("108°E")
        see(words(R.string.place_at, "108.7500°E 34.0000°N"))
        tap(R.string.place_other)
        shot("other")
        tap(R.string.close)
        tap(R.string.place_xian_80)
        tap(R.string.import_go)
        // Xian 80's coordinates are only near on this map: said along with it.
        see(words(R.string.files_imported_to, sample.project) + "\n" + counted(R.plurals.import_rough, 1), seconds = 30)
    }
}
