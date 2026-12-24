package org.geocrew.android

import java.io.File
import org.geocrew.core.layers.LayerTree
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.Source
import org.maplibre.android.style.sources.TileSet

/**
 * What the map draws of the layer list, from the top down (ADR 0017): runs of
 * vector layers with rasters and basemaps between them. All vector layers are
 * in one source, and those of one run in one set of the map's layers, where
 * areas are under lines and lines under points; a raster among them parts
 * them into two runs, each a set of its own ([band]).
 */
internal data class MapStack(val slots: List<LayerTree.Slot>) {
    /** The bands there are, from 0, the one on top. */
    val bands: IntRange get() = 0 until slots.count { it.sheet == null }

    private val bandOf: Map<String, Int> by lazy { slots.filter { it.sheet == null }.flatMapIndexed { i, slot -> slot.layers.map { it to i } }.toMap() }

    /** The band layer [name] is drawn in: 0 on top. */
    fun band(name: String?): Int = name?.let { bandOf[layerKey(it)] } ?: 0

    /** The map's layers that draw [base] ([FEATURE_LINE], say) in every band. */
    fun ids(vararg bases: String): Array<String> = bases.flatMap { base -> bands.map { bandId(base, it) } }.toTypedArray()

    /** The bands that can be seen where [covers] says of a raster or basemap, by its key, whether it hides what is under it: from the top, down to the first that does. */
    fun seen(covers: (String) -> Boolean): List<Int> {
        val seen = ArrayList<Int>()
        for (slot in slots) if (slot.sheet == null) seen += seen.size else if (covers(slot.sheet!!)) break
        return seen
    }

    /** [seen] at [longitude], [latitude] among [rasters]: one that shows, not see-through, hides what is under it as far as it reaches. */
    fun seen(rasters: List<RasterInfo>, longitude: Double, latitude: Double): List<Int> = seen { key ->
        val raster = rasters.firstOrNull { rasterKey(it.name) == key && it.visible && !it.missing && it.opacity >= 1f }
        raster?.extent?.let { (west, south, east, north) -> latitude in south..north && (longitude in west..east || longitude + 360 in west..east) } ?: false
    }

    companion object {
        val EMPTY = MapStack(LayerTree.slots(emptyList()) { false })

        fun of(tree: List<TopNode>): MapStack =
            MapStack(LayerTree.slots(tree.flatMap { if (it is TopNode.Group) it.group.rows else listOf((it as TopNode.Single).row) }) { layerOf(it) == null })
    }
}

/** The map's layer [base] for band [band]: itself for the one on top. */
internal fun bandId(base: String, band: Int): String = if (band == 0) base else "$base$BAND_MARK$band"

private const val BAND_MARK = "~"

/** A layer the map is to have: made when it is not there ([make], its source first), and as [properties] say every time. */
private class Wanted(val id: String, val properties: List<PropertyValue<*>>, val source: Pair<String, () -> Source>?, val make: () -> Layer)

/**
 * Has the map draw [stack] under its band on top, from the background up:
 * [bases] by their ids in the project and [rasters] by name, each shown or
 * not and as opaque as said, and the lower bands of the vector layers. What
 * is there and stays in order is left alone, and a source is kept while
 * anything is drawn from it, so no tile is asked for twice. Line names start
 * turned for the map's [bearing].
 */
internal fun showStack(style: Style, stack: MapStack, bases: Map<String, Triple<ShownBase, Boolean, Float>>, rasters: Map<String, Pair<RasterInfo, File>>, bearing: Double) {
    val wanted = ArrayList<Wanted>()
    var band = stack.bands.last
    for (slot in stack.slots.drop(1).reversed()) {
        val sheet = slot.sheet
        if (sheet == null) {
            bandLayers(band--, bearing).mapTo(wanted) { layer -> Wanted(layer.id, emptyList(), null) { layer } }
            continue
        }
        bases[sheet.removePrefix("basemap:")]?.takeIf { sheet.startsWith("basemap:") }?.let { (base, visible, opacity) ->
            for ((id, make, look) in baseLayers(base, opacity)) wanted += Wanted(id, listOf(shown(visible), look), base.id to { sourceOf(base) }, make)
        }
        rasters[sheet.removePrefix("raster:")]?.takeIf { sheet.startsWith("raster:") }?.let { (raster, file) ->
            val id = "$RASTER_PREFIX${raster.id}-${RasterTiles.version(file)}"
            wanted += Wanted(id, listOf(shown(raster.visible), PropertyFactory.rasterOpacity(raster.opacity)), id to { rasterSource(id, raster, file) }) { RasterLayer(id, id) }
        }
    }
    val there = style.layers.map { it.id }.filter { it.startsWith(OWN_MAP) || it.startsWith(RASTER_PREFIX) || BAND_MARK in it }
    val kept = LayerTree.kept(there, wanted.map { it.id })
    for (id in there) if (id !in kept) style.removeLayer(id)
    val sources = wanted.mapNotNull { it.source?.first }.toSet()
    for (source in style.sources) if ((source.id.startsWith(OWN_MAP) || source.id.startsWith(RASTER_PREFIX)) && source.id !in sources) style.removeSource(source)
    var below = BACKGROUND
    for (w in wanted) {
        val layer = style.getLayer(w.id) ?: run {
            w.source?.let { (id, make) -> if (style.getSource(id) == null) style.addSource(make()) }
            w.make().also { style.addLayerAbove(it, below) }
        }
        if (w.properties.isNotEmpty()) layer.setProperties(*w.properties.toTypedArray())
        below = w.id
    }
}

private fun shown(visible: Boolean) = PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE)

private fun rasterSource(id: String, raster: RasterInfo, file: File): Source {
    RasterTiles.draw(raster.id, file)
    val (min, max) = zoomsOf(raster)
    val tiles = TileSet("2.2.0", RasterTiles.url(raster.id, RasterTiles.version(file))).apply {
        raster.extent?.let { (west, south, east, north) -> setBounds(west.toFloat(), south.toFloat(), east.toFloat(), north.toFloat()) }
        setMinZoom(min)
        setMaxZoom(max)
    }
    return RasterSource(id, tiles, 256)
}

// The style's own layer under everything (MapStyles).
private const val BACKGROUND = "bg"

// Map sources and layers of rasters: the prefix, then the raster's id and its file's version.
private const val RASTER_PREFIX = "geocrew-raster-"
