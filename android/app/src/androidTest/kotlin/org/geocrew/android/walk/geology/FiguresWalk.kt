package org.geocrew.android.walk.geology

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The figures of a layer, from the map's menu: a stereonet and from a pole of it back to the map, a rose diagram, a histogram and from a bar of it to marks on the map. */
class FiguresWalk : Walk() {
    private fun figure(name: Int, layer: String) {
        tap(R.string.map_menu)
        tap(R.string.menu_analysis)
        tap(name)
        tap(R.string.analysis_param_layer)
        tap(layer)
    }

    // The button that marks what a petal or a bar stands for, however many those are.
    private fun mark(): String {
        val (one, many) = listOf(1, 77).map { counted(R.plurals.geo_mark_on_map, it) }
        return said(Regex(Regex.escape(one) + "|" + many.split("77").joinToString("\\d+") { Regex.escape(it) }))
    }

    @Test
    fun figures() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        figure(R.string.geo_stereonet, sample.points)
        // One of the outcrops has no attitude.
        see(counted(R.plurals.geo_net_blank, 1))
        for (option in listOf(R.string.geo_means, R.string.geo_axes, R.string.geo_density_kamb)) tap(option)
        // The first outcrop's plane, 0°/15°: its pole plunges 75° south, in a net 82 of the figure's 100 mm wide with its middle at 50, 48.
        tapPicture("figure", 0.50, 0.48 + 0.41 * 0.1846)
        see(words(R.string.geo_plane, "0", "15"))
        shot("stereonet")
        tap(R.string.geo_save)
        shot("save")
        tap(R.string.geo_save_pdf)
        see(R.string.share)
        shot("saved")
        tap(R.string.ok)
        tap(R.string.geo_show_on_map)
        see(R.string.coordinates)
        shot("its-form")
        tap(R.string.close)

        figure(R.string.geo_rose, sample.points)
        // The first outcrop strikes 90°: the petal from there to 100°, near the middle, which is at 50, 48.
        tapPicture("figure", 0.56, 0.485)
        mark()
        shot("rose")
        tap(R.string.back)

        figure(R.string.geo_stats, sample.points)
        tap(R.string.geo_stat_field)
        tap(if (look.chinese) "倾角" else "Dip")
        see(R.string.geo_histogram)
        tapPicture("figure", 0.52, 0.45)
        val marked = mark()
        shot("histogram")
        tap(marked)
        val panel = counted(R.plurals.geo_marked, 77, 77, sample.points).split("77").joinToString("\\d+") { Regex.escape(it) }
        said(Regex(panel))
        shot("marked")
        tap(R.string.geo_unmark)
    }
}
