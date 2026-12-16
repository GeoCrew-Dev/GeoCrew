package org.geocrew.core.project

import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

/**
 * What of a layer shows in the part of the map on the screen, a box in the
 * features' own coordinates: a point inside it or on its edge; a line with
 * a segment that crosses or touches it, though no vertex of it is inside;
 * an area so too, or one that covers the whole box, as the map then shows
 * its fill and nothing else. A box round the feature that meets the view is
 * not enough: a long line can pass by a corner. A feature with no position
 * never shows.
 */
object Views {
    fun shows(geometry: JsonObject?, view: Box): Boolean {
        val around = Shapes.box(geometry) ?: return false
        if (!around.meets(view)) return false
        if (Shapes.points(geometry).any(view::contains)) return true
        val areas = Shapes.areas(geometry)
        val lines = Shapes.lines(geometry) + areas.flatten()
        for (line in lines) {
            if (line.any(view::contains)) return true
            if (line.zipWithNext().any { (a, b) -> crosses(a, b, view) }) return true
        }
        // No edge in the view: an area shows only when it covers it, and then its middle is in it.
        return areas.isNotEmpty() && Shapes.inArea(Xy((view.minX + view.maxX) / 2, (view.minY + view.maxY) / 2), geometry)
    }

    // Whether segment a-b meets the box: Liang and Barsky's clipping, which leaves some of it when it does.
    private fun crosses(a: Xy, b: Xy, v: Box): Boolean {
        val dx = b.x - a.x
        val dy = b.y - a.y
        var from = 0.0
        var to = 1.0
        for ((p, q) in listOf(-dx to a.x - v.minX, dx to v.maxX - a.x, -dy to a.y - v.minY, dy to v.maxY - a.y)) {
            if (p == 0.0) {
                if (q < 0) return false
            } else {
                val r = q / p
                if (p < 0) {
                    if (r > to) return false
                    if (r > from) from = r
                } else {
                    if (r < from) return false
                    if (r < to) to = r
                }
            }
        }
        return true
    }
}
