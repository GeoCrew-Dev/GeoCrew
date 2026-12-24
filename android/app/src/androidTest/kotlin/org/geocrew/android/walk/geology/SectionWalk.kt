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

/** A measured section: begun from nothing on its page, with a leg and a bed typed in; and one of four legs and eight beds, as a section, a column, tables and a file. */
class SectionWalk : Walk() {
    private val language get() = if (look.chinese) "zh" else "en"
    private fun leg(key: String) = Templates.SECTION_LEG.fields.first { it.key == key }.name(language)
    private fun bed(key: String) = Templates.SECTION_BED.fields.first { it.key == key }.name(language)
    private val project get() = if (look.chinese) "北沟剖面" else "North gully"

    private fun page() {
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(R.string.geo_section)
    }

    @Test
    fun begun() {
        act(Workspace.CREATE, """{"name": "$project", "language": "$language"}""")
        act(Workspace.CLOSE)
        open(project)
        page()
        see(R.string.geo_section_make_layers)
        shot("nothing-yet")
        tap(R.string.geo_section_make_layers)
        see(R.string.geo_section_no_legs)
        tap(R.string.geo_section_add_leg)
        shot("leg")
        type(leg(Templates.AZIMUTH), "400")
        see(words(R.string.geo_section_out_of_range, "0", "360"))
        shot("leg-wrong")
        type(leg(Templates.AZIMUTH), "70")
        type(leg(Templates.SLOPE), "15")
        type(leg(Templates.SLOPE_LENGTH), "40")
        hideKeyboard()
        tap(R.string.geo_section_add)
        see(R.string.geo_section_no_beds)
        tap(R.string.geo_section_add_bed)
        shot("bed")
        type(bed(Templates.END_AT), "12.5")
        type(bed(Templates.ROCK), if (look.chinese) "灰色页岩" else "Grey shale")
        // On its side the phone shows one field over the keyboard: down with it, as a user would.
        hideKeyboard()
        type(bed(Templates.DIP_DIRECTION), "65")
        type(bed(Templates.DIP), "32")
        hideKeyboard()
        tap(R.string.geo_section_add)
        see(words(R.string.geo_section_rest, "27.50"))
        shot("first-bed")
        // Edits not saved do not go to a file, and the page says so.
        tap(R.string.geo_section_save)
        tap(R.string.geo_section_xlsx)
        see(R.string.geo_section_unsaved)
        tap(R.string.ok)
    }

    private fun add(layer: String, vararg values: Pair<String, Any?>) {
        act(
            Editing.ADD,
            buildJsonObject {
                put("layer", layer)
                putJsonObject("properties") { for ((k, v) in values) if (v is Number) put(k, JsonPrimitive(v)) else if (v != null) put(k, v.toString()) }
            }.toString(),
        )
    }

    @Test
    fun drawn() {
        act(Workspace.CREATE, """{"name": "$project", "language": "$language"}""")
        val legs = Templates.SECTION_LEG.name(language)
        val beds = Templates.SECTION_BED.name(language)
        for ((name, id) in listOf(legs to "section-leg", beds to "section-bed")) {
            act(Workspace.LAYER_CREATE, """{"name": "$name", "template": "$id", "language": "$language"}""")
            act(Editing.START, """{"layer": "$name"}""")
        }
        for ((n, a, s, l) in listOf(listOf("0-1", 70, 15, 40), listOf("1-2", 75, -30, 30), listOf("2-3", 60, 5, 50), listOf("3-4", 95, 25, 45))) {
            add(legs, leg(Templates.SECTION) to "P1", leg(Templates.NAME) to n, leg(Templates.AZIMUTH) to a, leg(Templates.SLOPE) to s, leg(Templates.SLOPE_LENGTH) to l, leg(Templates.START_HEIGHT) to if (n == "0-1") 1203 else null)
        }
        val rocks = if (look.chinese) listOf("灰色页岩", "灰岩", "石英砂岩", "泥质灰岩", "白云岩", "煤", "砾岩", "花岗岩") else listOf("Grey shale", "Limestone", "Sandstone", "Muddy limestone", "Dolomite", "Coal", "Conglomerate", "Granite")
        val ends = listOf(Triple("0-1", 12, 65 to 32), Triple("0-1", 15, null), Triple("1-2", 5, 68 to 30), Triple("1-2", 28, 65 to 35), Triple("2-3", 25, 63 to 38), Triple("2-3", 26, null), Triple("3-4", 20, 62 to 41), Triple("3-4", null, 70 to 45))
        for ((i, e) in ends.withIndex()) add(
            beds, bed(Templates.SECTION) to "P1", bed(Templates.NAME) to "${i + 1}", bed(Templates.END_LEG) to e.first, bed(Templates.END_AT) to e.second, bed(Templates.ROCK) to rocks[i], bed(Templates.UNIT) to "D${i / 3 + 1}",
            bed(Templates.DIP_DIRECTION) to e.third?.first, bed(Templates.DIP) to e.third?.second,
        )
        act(Editing.SAVE_ALL)
        act(Workspace.CLOSE)
        open(project)
        page()
        see(R.string.geo_section_straight)
        shot("section")
        tap(R.string.geo_section_unfolded)
        shot("unfolded")
        tap(R.string.geo_section_column)
        see(R.string.geo_section_last_top)
        shot("column")
        tap(R.string.geo_section_tables)
        see(R.string.geo_section_legs)
        shot("tables")
        tap(R.string.geo_section_save)
        shot("save")
        tap(R.string.geo_section_pdf)
        see(R.string.share, seconds = 60)
        shot("saved")
        tap(R.string.ok)
    }
}
