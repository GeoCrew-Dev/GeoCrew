package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The attribute table made one's own: sorted by two columns, grouped, summed, with a column kept at the left and one hidden; a name put right in all of a column; and there again when it is opened again. */
class TableLayoutWalk : Walk() {
    @Test
    fun theTableAsOneWantsIt() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val rock = if (look.chinese) "岩性" else "Rock"
        val dip = if (look.chinese) "倾角" else "Dip"
        val name = if (look.chinese) "点名" else "Name"
        val limestone = if (look.chinese) "灰岩" else "Limestone"
        val granite = if (look.chinese) "花岗岩" else "Granite"
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.attribute_table)
        see(sample.firstPoint)

        tap(R.string.files_more)
        shot("menu")
        tap(R.string.table_columns)
        tap("fid")
        tap(words(R.string.table_pin_named, name))
        shot("columns")
        tap(R.string.table_change_done)
        gone("fid")

        hold(rock)
        shot("column-menu")
        tap(R.string.table_group)
        see(words(R.string.table_group_head, rock, granite))
        hold(dip)
        tap(R.string.sorted_down)
        tap(R.string.files_more)
        tap(R.string.table_totals)
        // The dips of the 24 outcrops, one of them without: added up by hand from what Sample gives them.
        see(words(R.string.table_sum, "1109"))
        shot("grouped")
        tap(words(R.string.table_group_head, rock, granite), once = true)
        gone(sample.firstPoint)
        shot("one-closed")

        hold(rock)
        tap(R.string.table_replace)
        type(R.string.table_replace_find, limestone)
        type(R.string.table_replace_with, "$limestone 2")
        shot("replace-typing")
        hideKeyboard()
        tap(R.string.calculate_look)
        see(counted(R.plurals.table_replace_found, 8))
        shot("replace-look")
        tap(counted(R.plurals.calculate_set, 8))
        see(R.string.calculate_unsaved)
        tap(R.string.ok)
        see(words(R.string.table_group_head, rock, "$limestone 2"))

        tap(R.string.files_more)
        tap(R.string.table_copy_text)
        see(counted(R.plurals.table_copied, 24))
        shot("copied")

        // Left and opened again, it is as it was: fid is still hidden, the groups are there.
        tap(R.string.back)
        tap(R.string.files_more, beside = sample.points)
        tap(R.string.attribute_table)
        // In large letters it is further down than the screen goes.
        scrollTo(words(R.string.table_group_head, rock, "$limestone 2"))
        gone("fid")
        shot("again")
    }
}
