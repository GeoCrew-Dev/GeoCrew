package org.geocrew.storage

import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Views

/**
 * The fids of the saved features of [layer] of [project] that show in [view]
 * (west, south, east, north in [Crs.LONGITUDE_LATITUDE]) and that the layer's
 * filter lets through. The layer's spatial index says first which may, by the
 * box of the view in the layer's own CRS ([boxIn]); only the shapes of those
 * are read, a page at a time, and none is kept, so that a part of a layer too
 * big to read can be taken. Refused ([BadFilter]) when the filter cannot be used.
 */
internal fun fidsInView(project: Project, layer: Project.Layer, view: Shapes.Box): Set<Long> {
    val filter = LayerFilters.of(project, layer.name)
    if (filter != null && LayerFilters.usable(project, layer.name) == null) throw BadFilter(layer.name)
    val own = layer.srs
    val kept = HashSet<Long>()
    fun take(features: List<Feature>) {
        val geometries = features.map { it.geometry }.let { if (own == null) it else Crs.transform(it, own, Crs.LONGITUDE_LATITUDE) }
        for ((f, g) in features.zip(geometries)) if (Views.shows(g, view)) kept += f.fid
    }
    val read = project.data { ds ->
        val geometry = rows(ds, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${quote(layer.name)}").firstNotNullOfOrNull { it["column_name"] } ?: return@data true
        val g = identifier(geometry)
        val index = "rtree_${layer.name}_$geometry"
        val near = boxIn(view, own)?.let { box ->
            // A segment straight in longitude and latitude, as the map draws it, is bent in a projection, out of the box round its
            // ends: by [BEND] metres at most when it is [LONG] metres long. What is longer is looked at wherever it lies.
            val bent = own != null && !Across180.geographic(own)
            fun meets(minX: String, minY: String, maxX: String, maxY: String): String {
                val by = if (bent) BEND else 0.0
                val near = "$maxX >= ${box.minX - by} AND $minX <= ${box.maxX + by} AND $maxY >= ${box.minY - by} AND $minY <= ${box.maxY + by}"
                return if (bent) "($near) OR $maxX - $minX > $LONG OR $maxY - $minY > $LONG" else near
            }
            // A layer made since the file was opened has none yet: then the box each shape begins with tells.
            if (rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(index)}").isNotEmpty()) {
                "fid IN (SELECT id FROM ${identifier(index)} WHERE ${meets("minx", "miny", "maxx", "maxy")})"
            } else {
                meets("ST_MinX($g)", "ST_MinY($g)", "ST_MaxX($g)", "ST_MaxY($g)")
            }
        }
        val where = listOfNotNull("$g IS NOT NULL", near, filter).joinToString(" AND ") { "($it)" }
        eachPage(ds, layer.name, ::packedFeatures, where, columns = "fid, $g") { take(it.map { f -> f.straight() }) }
    }
    if (!read) {
        kept.clear()
        take(LayerFilters.saved(project, layer.name))
    }
    return kept
}

/**
 * The box in CRS [srs] (null: longitude and latitude) round all that may show
 * in [view]: of points along its edges, a little wider, for a straight edge of
 * the view is bent there. Null when there is no telling, for a view wider than
 * a projection of one region holds together, or at the edge of what it takes.
 */
internal fun boxIn(view: Shapes.Box, srs: String?): Shapes.Box? {
    val width = view.maxX - view.minX
    val height = view.maxY - view.minY
    if (srs == null || Crs.same(srs, Crs.LONGITUDE_LATITUDE)) return view
    if (width > MOST_DEGREES || height > MOST_DEGREES || view.minY < -85 || view.maxY > 85) return null
    val xy = ArrayList<Double>()
    for (i in 0..EDGE_POINTS) {
        val x = view.minX + width * i / EDGE_POINTS
        val y = view.minY + height * i / EDGE_POINTS
        for ((a, b) in listOf(x to view.minY, x to view.maxY, view.minX to y, view.maxX to y)) {
            xy += a
            xy += b
        }
    }
    val moved = runCatching { Crs.transform(Crs.LONGITUDE_LATITUDE, srs, xy.toDoubleArray()) }.getOrNull() ?: return null
    if (moved.any { !it.isFinite() }) return null
    val xs = moved.filterIndexed { i, _ -> i % 2 == 0 }
    val ys = moved.filterIndexed { i, _ -> i % 2 == 1 }
    // Between two of the points an edge bends out by far less than this; a view of one spot still has some width.
    val spare = maxOf(xs.max() - xs.min(), ys.max() - ys.min()) * 0.02 + 1e-6
    return Shapes.Box(xs.min() - spare, ys.min() - spare, xs.max() + spare, ys.max() + spare)
}

private const val LONG = 10_000.0
private const val BEND = 5.0
private const val MOST_DEGREES = 20.0
private const val EDGE_POINTS = 32
