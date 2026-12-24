package org.geocrew.android.walk.geology

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.edit.Editing
import org.geocrew.storage.Workspace
import org.junit.Test

/** What a project's records become on paper: the field notebook, the samples' labels and form, and a sample found by its number. */
class ReportsWalk : Walk() {
    private fun page(name: Int) {
        tap(R.string.map_menu)
        tap(R.string.menu_data)
        tap(name)
    }

    @Test
    fun notebook() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        page(R.string.geo_book)
        see(R.string.geo_book_layers)
        tap(sample.points)
        shot("notebook")
        type(R.string.pdf_title, if (look.chinese) "北坡 12 月" else "North slope, December")
        shot("notebook-title")
        hideKeyboard()
        tap(R.string.geo_book_make)
        see(R.string.share, seconds = 60)
        shot("notebook-made")
        tap(R.string.ok)
    }

    // A layer of samples with three in it, one with a long number and one with none.
    private fun samples(sample: Sample): String {
        val layer = if (look.chinese) "样品" else "Samples"
        val number = if (look.chinese) "样品编号" else "Sample number"
        val kind = if (look.chinese) "样品类型" else "Sample type"
        act(Workspace.OPEN, """{"name": "${sample.project}"}""")
        act(Workspace.LAYER_CREATE, """{"name": "$layer", "template": "sample", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Editing.START, """{"layer": "$layer"}""")
        for ((i, name) in listOf("24TY-009", "2026-NORTH-SLOPE-SOIL-0000123-B", null).withIndex()) {
            val feature = buildJsonObject {
                put("layer", layer)
                putJsonObject("geometry") {
                    put("type", "Point")
                    putJsonArray("coordinates") { add(Sample.LONGITUDE + 0.002 * i); add(Sample.LATITUDE - 0.002) }
                }
                putJsonObject("properties") {
                    name?.let { put(number, it) }
                    put(kind, if (look.chinese) "土壤" else "Soil")
                }
            }
            act(Editing.ADD, feature.toString())
        }
        act(Editing.SAVE_ALL)
        act(Workspace.CLOSE)
        return layer
    }

    @Test
    fun samples() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val layer = samples(sample)
        open(sample.project)
        page(R.string.geo_samples)
        tap(layer)
        shot("labels")
        tap(R.string.geo_book_make)
        see(R.string.share, seconds = 60)
        shot("labels-made")
        tap(R.string.ok)
        tap(R.string.geo_sample_form)
        type(R.string.geo_sample_laboratory, if (look.chinese) "省地质实验室" else "State laboratory")
        shot("form-typing")
        hideKeyboard()
        tap(R.string.geo_scan)
        see(R.string.geo_scan_how)
        shot("scan")
        type(R.string.geo_scan_number, "24TY-010")
        tap(R.string.geo_scan_find)
        see(words(R.string.geo_scan_none, "24TY-010"))
        shot("not-there")
        type(R.string.geo_scan_number, "24ty-009")
        tap(R.string.geo_scan_find)
        see(R.string.coordinates)
        shot("found")
        tap(R.string.close)
    }
}
