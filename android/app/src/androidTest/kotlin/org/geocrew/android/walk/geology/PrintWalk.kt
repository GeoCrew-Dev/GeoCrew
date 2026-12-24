package org.geocrew.android.walk.geology

import org.geocrew.android.MapPrintActions
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The map on paper: one sheet with a title block and a raster, kept as a template; then a grid of sheets, and a picture for each unit of rock. */
class PrintWalk : Walk() {
    @Test
    fun theMapOnSheetsOfPaper() {
        val sample = Sample(look.chinese).also { it.make(this) }
        val name = if (look.chinese) "A3 图签" else "A3 with block"
        open(sample.project)
        tap(R.string.map_menu)
        tap(R.string.menu_map)
        tap(R.string.tool_pdf)
        see(R.string.pdf_whole)
        shot("page")
        tap("A3")
        tap(R.string.print_block)
        type(R.string.print_block_unit, if (look.chinese) "某地质队" else "Survey party 7")
        shot("block")
        hideKeyboard()
        tap(R.string.print_top_right)
        tap(R.string.print_template_save)
        type(R.string.print_template_name, name)
        shot("template")
        tap(R.string.save)
        scrollTo(R.string.print_template_remove)
        tap(R.string.pdf_make)
        see(R.string.share, seconds = 90)
        shot("saved")
        tap(R.string.ok)
        // Several sheets side by side want a scale.
        scrollTo(R.string.print_grid)
        tap(R.string.print_grid)
        see(R.string.print_no_scale)
        shot("no-scale")
        type(R.string.print_scale, "10000")
        shot("typing")
        hideKeyboard()
        said(Regex(if (look.chinese) "一共 \\d+ 张 A3，1:10 000" else "\\d+ sheets? of A3 at 1:10 000"))
        // A picture for each unit, at the scale each takes.
        type(R.string.print_scale, "")
        hideKeyboard()
        tap(R.string.print_each)
        see(R.string.print_no_layer)
        tap(R.string.print_each_layer)
        tap(sample.areas)
        tap(R.string.print_png)
        tap(words(R.string.print_dots, 150))
        shot("each")
        tap(R.string.pdf_make)
        see(R.string.share, seconds = 120)
        shot("pictures-saved")
        tap(R.string.ok)
        act(MapPrintActions.REMOVE, """{"name": "$name"}""")
    }
}
