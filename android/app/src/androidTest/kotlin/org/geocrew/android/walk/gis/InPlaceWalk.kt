package org.geocrew.android.walk.gis

import java.io.File
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.nativelib.VectorDataset
import org.geocrew.storage.Projects
import org.junit.Test

/** A Shapefile changed where it is (ADR 0005): tied to a layer, a value changed in its table, saved on the map, and there in the file, the original beside it. */
class InPlaceWalk : Walk() {
    @Test
    fun aShapefileChangedWhereItIs() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val folder = File(projects, Projects.IMPORTS)
        VectorDataset.create(File(folder, "wells.shp").path, "ESRI Shapefile").use { ds ->
            ds.createLayer("wells", "POINT", "EPSG:4490", """[{"name": "name", "type": "string"}]""")
            for (i in 1..2) ds.add("wells", """{"geometry": {"type": "Point", "coordinates": [${Sample.LONGITUDE + i * 0.001}, ${Sample.LATITUDE}]}, "properties": {"name": "W$i"}}""")
        }
        open()
        tap(R.string.files)
        tap(Projects.IMPORTS)
        tap(R.string.files_more, beside = "wells.shp")
        shot("menu")
        tap(R.string.original_edit)
        tap(sample.project)
        see(words(R.string.original_about, "wells.shp", sample.project), seconds = 30)
        shot("about")
        tap(R.string.original_go)
        see(words(R.string.original_tied, "wells.shp"), seconds = 30)
        shot("tied")
        tap(R.string.files_open)

        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(counted(R.plurals.points_count, 2) + " · " + words(R.string.original_of, "wells.shp"))
        shot("layers")
        tap(R.string.files_more, beside = "wells")
        tap(R.string.attribute_table)
        see("W1")
        tap(R.string.table_change_values)
        tap("W1")
        type("name", "W9")
        hideKeyboard()
        tap(R.string.save)
        see("W9")
        tap(R.string.back)
        tap(R.string.back)
        tap(R.string.save)
        see(words(R.string.original_written, "wells.shp"), seconds = 30)
        shot("written")
        fun text(name: String) = File(folder, name).readBytes().toString(Charsets.ISO_8859_1)
        check("W9" in text("wells.dbf") && "W1" !in text("wells.dbf")) { "the file has what was changed" }
        val word = if (look.chinese) "原件" else "original"
        check("W1" in text("wells.$word.dbf")) { "the original is kept" }
    }
}
