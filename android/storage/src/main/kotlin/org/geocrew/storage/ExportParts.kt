package org.geocrew.storage

import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Views

/**
 * Which features of a project go into an export (ADR 0004): those each
 * layer's filter lets through (ADR 0007), and of them, with a view, those
 * that show in that part of the map, or with picked fids, only those. The
 * export then goes through a copy cut down to them ([Project.keepOnly]), so
 * every format takes the same features.
 */
internal object ExportParts {
    /**
     * The fids to keep of each of [layers], by layer id, or null when every
     * feature of each goes. [view] is west, south, east, north in
     * [Crs.LONGITUDE_LATITUDE], as the map has it; [picked], fids of the one
     * layer exported. Saved features only: the export takes no unsaved edits.
     * Refused ([BadFilter]) when a layer's filter cannot be used: not to know
     * what it leaves out is no reason to give everything out.
     */
    fun of(project: Project, layers: List<Project.Layer>, view: Shapes.Box?, picked: Set<Long>?): Map<String, Set<Long>>? {
        val filters = LayerFilters.of(project)
        if (view == null && picked == null && layers.none { it.id in filters }) return null
        var cut = false
        val keep = layers.associate { layer ->
            // Only a view takes reading the features: without one, a layer too big to read is exported too.
            val kept = if (view == null) {
                LayerFilters.savedFids(project, layer.name).filterTo(HashSet()) { picked == null || it in picked }
            } else {
                val own = layer.srs
                val features = LayerFilters.saved(project, layer.name).filter { picked == null || it.fid in picked }
                val geometries = features.map { it.geometry }.let { if (own == null) it else Crs.transform(it, own, Crs.LONGITUDE_LATITUDE) }
                features.zip(geometries).filter { (_, g) -> Views.shows(g, view) }.mapTo(HashSet()) { it.first.fid }
            }
            if (kept.size.toLong() != project.count(layer.name)) cut = true
            layer.id to kept
        }
        return keep.takeIf { cut }
    }

    /** [keep] of [layers] (null: all) without the features that have no position, and how many those are. */
    data class Placed(val keep: Map<String, Set<Long>>?, val placeless: Int)

    /**
     * What of [keep] ([of]) goes into a drawing: GDAL's DXF stops at the first
     * feature with no geometry, and a drawing has nothing to show of it.
     */
    fun placed(project: Project, layers: List<Project.Layer>, keep: Map<String, Set<Long>>?): Placed {
        val without = layers.associate { layer ->
            val nowhere = project.data { ds ->
                rows(ds, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${quote(layer.name)}").firstNotNullOfOrNull { it["column_name"] }?.let { g ->
                    // As (fid + 0): GDAL takes a column that is the table's fid for the feature id, under any name.
                    rows(ds, "SELECT (fid + 0) AS f FROM ${identifier(layer.name)} WHERE ${identifier(g)} IS NULL OR ST_IsEmpty(${identifier(g)})")
                }
            }.orEmpty().mapNotNullTo(HashSet()) { it["f"]?.toDoubleOrNull()?.toLong() }
            layer.id to if (keep == null) nowhere else nowhere.filterTo(HashSet()) { it in keep[layer.id].orEmpty() }
        }
        val placeless = without.values.sumOf { it.size }
        if (placeless == 0) return Placed(keep, 0)
        return Placed(layers.associate { l -> l.id to (keep?.get(l.id) ?: LayerFilters.savedFids(project, l.name)) - without.getValue(l.id) }, placeless)
    }
}
