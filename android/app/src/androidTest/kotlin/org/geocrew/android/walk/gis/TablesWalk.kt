package org.geocrew.android.walk.gis

import java.io.File
import java.nio.charset.Charset
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.storage.Projects
import org.junit.Test

/** Assay results, a CSV as Excel in Chinese saves it, go into a project as a table: its line on the layers page, its rows, and one more of them. */
class TablesWalk : Walk() {
    @Test
    fun aTableWithoutShapes() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val folder = File(projects, Projects.IMPORTS)
        val rows = if (look.chinese) "化验结果表,,\n样品编号,岩性,品位\n007,灰岩,1.5\n008,\"砂岩,细粒\",\n" else "Assay results,,\nSample,Rock,Grade\n007,Limestone,1.5\n008,\"Sandstone, fine\",\n"
        File(folder, "assays.csv").writeBytes(rows.toByteArray(Charset.forName("GBK")))
        open()
        tap(R.string.files)
        tap(Projects.IMPORTS)
        tap(R.string.files_more, beside = "assays.csv")
        tap(R.string.files_import_to_project)
        tap(sample.project)
        see(words(R.string.files_imported_to, sample.project) + "\n" + counted(R.plurals.import_rows, 2), seconds = 30)
        shot("imported")
        tap(R.string.files_open)

        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(counted(R.plurals.rows_count, 2))
        shot("layers")
        tap("assays")
        see("007")
        see(if (look.chinese) "砂岩,细粒" else "Sandstone, fine")
        shot("rows")
        tap(R.string.table_add_row)
        see(counted(R.plurals.rows_count, 3))
        shot("one-more")
    }
}
