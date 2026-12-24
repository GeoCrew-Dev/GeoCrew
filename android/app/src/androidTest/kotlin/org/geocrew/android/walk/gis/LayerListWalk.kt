package org.geocrew.android.walk.gis

import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** One list of layers, rasters and basemaps: a raster goes over some layers, and the map draws it so; then into a group. */
class LayerListWalk : Walk() {
    // On the western edge of the granite, in its class's colour, clear of outcrops and lines.
    private val edge = Sample.LONGITUDE - 0.005 to Sample.LATITUDE + 0.001

    private fun more(row: String, item: Int) {
        tap(R.string.files_more, beside = row)
        tap(item)
    }

    @Test
    fun aRasterGoesOverLayers() {
        val sample = Sample(look.chinese).also { it.make(this) }
        open(sample.project)
        seeOnMap("#e57373", edge.first, edge.second)
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        see(sample.dem)
        scrollTo(R.string.basemap_img)
        shot("list")
        // Units, faults, outcrops, DEM is the order they are listed in: the DEM goes over them all.
        repeat(3) { more(sample.dem, R.string.move_up) }
        shot("raster-up")
        tap(R.string.back)
        see(R.string.map_menu)
        goneFromMap("#e57373", edge.first, edge.second)
        goneFromMap("#fdd835", Sample.LONGITUDE, Sample.LATITUDE)
        shot("raster-over-all")
        // The outcrops over it again, the units still under it.
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        repeat(3) { more(sample.points, R.string.move_up) }
        tap(R.string.back)
        see(R.string.map_menu)
        seeOnMap("#fdd835", Sample.LONGITUDE, Sample.LATITUDE)
        goneFromMap("#e57373", edge.first, edge.second)
        shot("raster-between")
        tap(R.string.map_menu)
        tap(R.string.map_layers)
        more(sample.areas, R.string.move_up)
        tap(R.string.back)
        see(R.string.map_menu)
        seeOnMap("#e57373", edge.first, edge.second)
        shot("units-back-over")

        tap(R.string.map_menu)
        tap(R.string.map_layers)
        more(sample.dem, R.string.layer_move_to_group)
        shot("into-a-group")
        tap(R.string.layer_group_new)
        type(R.string.layer_group_name, if (look.chinese) "地形" else "Terrain")
        hideKeyboard()
        tap(R.string.save)
        see(if (look.chinese) "地形" else "Terrain")
        see(sample.dem)
        shot("grouped")
    }
}
