package org.geocrew.android.walk.geology

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.geocrew.android.R
import org.geocrew.android.walk.Walk
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.Templates
import org.geocrew.storage.Workspace
import org.junit.Test

/** The column of a borehole: begun from nothing on its page, bed by bed; and of two holes, one a table with things wrong, over pages and into a file. */
class ColumnWalk : Walk() {
    private val language get() = if (look.chinese) "zh" else "en"
    private fun field(key: String) = Templates.BORE_BED.fields.first { it.key == key }.name(language)
    private val project get() = if (look.chinese) "河滩勘察" else "Floodplain"

    private fun page() {
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(R.string.geo_column)
    }

    @Test
    fun begun() {
        act(Workspace.CREATE, """{"name": "$project", "language": "$language"}""")
        act(Workspace.CLOSE)
        open(project)
        page()
        see(R.string.geo_col_make_layer)
        shot("nothing-yet")
        tap(R.string.geo_col_make_layer)
        see(R.string.geo_col_empty)
        tap(R.string.geo_col_add_bed)
        type(field(Templates.TO), "0")
        see(R.string.geo_col_not_deeper)
        shot("not-deeper")
        type(field(Templates.TO), "3.2")
        hideKeyboard()
        type(field(Templates.ROCK), if (look.chinese) "粉质黏土" else "Silty clay")
        hideKeyboard()
        tap(R.string.geo_section_add)
        see(R.string.geo_section_scale)
        shot("first-bed")
        tap(R.string.geo_col_add_bed)
        see("3.2")
        shot("second-bed")
        tap(R.string.cancel)
    }

    private fun bed(hole: String, n: Int, from: Double, to: Double, rock: String, unit: String, text: String) = act(
        Editing.ADD,
        buildJsonObject {
            put("layer", Templates.BORE_BED.name(language))
            putJsonObject("properties") {
                for ((k, v) in listOf(Templates.HOLE to hole, Templates.NAME to "$n", Templates.ROCK to rock, Templates.UNIT to unit, Templates.DESCRIPTION to text)) put(field(k), v)
                put(field(Templates.FROM), JsonPrimitive(from))
                put(field(Templates.TO), JsonPrimitive(to))
            }
        }.toString(),
    )

    @Test
    fun drawn() {
        act(Workspace.CREATE, """{"name": "$project", "language": "$language"}""")
        val layer = Templates.BORE_BED.name(language)
        act(Workspace.LAYER_CREATE, """{"name": "$layer", "template": "bore-bed", "language": "$language"}""")
        act(Editing.START, """{"layer": "$layer"}""")
        val rocks = if (look.chinese) listOf("耕植土", "粉质黏土", "中砂", "圆砾", "强风化泥岩", "灰岩") else listOf("Topsoil", "Silty clay", "Medium sand", "Gravel", "Mudstone", "Limestone")
        val said = if (look.chinese) "灰褐色，稍湿，含少量植物根和碎石，手搓成条，局部夹薄层粉砂" else "Grey brown, damp, with some roots and stones, rolls into threads, thin beds of silt here and there"
        val foot = listOf(0.4, 5.6, 9.0, 14.5, 21.0, 42.0)
        rocks.forEachIndexed { i, r -> bed("ZK1", i + 1, if (i == 0) 0.0 else foot[i - 1], foot[i], r, if (i < 4) "Q4" else "T1", said) }
        bed("ZK2", 1, 0.0, 6.0, rocks[1], "Q4", "")
        bed("ZK2", 2, 5.0, 8.0, rocks[2], "Q4", "")
        bed("ZK2", 3, 9.5, 12.0, "?", "Q4", "")
        act(Editing.SAVE_ALL)
        act(Workspace.CLOSE)
        open(project)
        page()
        see(R.string.geo_section_scale)
        shot("column")
        tapPicture("figure", 0.55, 0.6)
        see(R.string.geo_show_on_map)
        shot("bed")
        tap(words(R.string.geo_section_scale_auto, 200))
        tap("1:100")
        said(Regex("1 / \\d"))
        tap(R.string.geo_page_after)
        shot("second-page")
        tap("ZK1")
        tap("ZK2")
        see(words(R.string.geo_col_overlap, "2", "1.00"))
        see(words(R.string.geo_col_gap, "3", "1.50"))
        shot("wrong")
        tap(R.string.geo_section_save)
        shot("save")
        tap(counted(R.plurals.geo_col_save_all, 2, 2, "PDF"))
        see(R.string.share, seconds = 60)
        shot("saved")
        tap(R.string.ok)
    }
}
