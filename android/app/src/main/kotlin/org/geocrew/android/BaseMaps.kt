package org.geocrew.android

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.TilePack
import org.geocrew.core.project.maps.VectorStyle
import org.geocrew.storage.TilePacks
import org.geocrew.storage.fileVersion
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.Source
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.sources.VectorSource

/** A map of the user's as MapLibre takes it, whether it comes from a service or a file: where its tiles are asked for, and how they are drawn. */
internal data class ShownBase(
    /** Another when what it shows is another: another map, key, or file put in its place. */
    val id: String,
    val tiles: List<String>,
    val minZoom: Float,
    val maxZoom: Float,
    val tileSize: Int,
    val bounds: List<Double>?,
    val fromSouth: Boolean,
    /** How its shapes are drawn, for vector tiles; null for pictures. */
    val rules: List<VectorStyle.Rule>?,
    /** The fields names are written from. */
    val names: List<String> = emptyList(),
)

/** [map] ready to be shown, with [keys]; its file, if it is in one, found from the GeoCrew folder [root] and opened. Blocking; an [IOException] when the file cannot be read. */
internal fun baseOf(context: Context, root: File, map: MapSource, keys: List<String>): ShownBase {
    val path = map.file
    if (path == null) {
        // One in another grid, or drawn by the server for a box, has its tiles made by this app.
        val tiles = if (map.made) listOf(MadeTiles.url(map, keys)) else map.tiles(keys)
        return ShownBase("$OWN_MAP-${map.id}-${(map.json().toString() + keys).hashCode()}", tiles, map.minZoom.toFloat(), map.maxZoom.toFloat(), map.tileSize, map.bounds, map.fromSouth, null)
    }
    val file = BaseFiles.at(root, path)
    if (!file.isFile) throw IOException("${file.name} has gone")
    val raster = map.raster
    if (raster != null) {
        val info = RasterInfo("$OWN_MAP-${map.id}", map.name, file, missing = false, visible = true, opacity = 1f, info = raster)
        val drawn = RasterTiles.fileFor(context, info)
        RasterTiles.draw(info.id, drawn)
        val version = RasterTiles.version(drawn)
        val (min, max) = zoomsOf(info)
        return ShownBase("${info.id}-$version", listOf(RasterTiles.url(info.id, version)), min, max, 256, info.extent, false, null)
    }
    val pack = BaseFiles.open(map.id, file, map.table)
    val about = pack.about
    return ShownBase(
        "$OWN_MAP-${map.id}-${fileVersion(file)}", listOf(BaseFiles.url(map.id, file)), about.minZoom.toFloat(), about.maxZoom.toFloat(), about.tileSize, about.bounds, false,
        if (about.vector) VectorStyle.rules(about.layers) else null,
        VectorStyle.nameFields(AppLanguage.speaking(context) == "zh"),
    )
}

/** The files of tiles shown now, and the tiles in them as MapLibre asks for them, through [RasterTiles]' interceptor. */
internal object BaseFiles {
    const val PATH = "pack"

    private val open = ConcurrentHashMap<String, Triple<String, String?, TilePack>>()

    /** Where the file written as [path] is: from the GeoCrew folder [root], or by its whole path when outside. */
    fun at(root: File, path: String): File = File(path).takeIf { it.isAbsolute } ?: File(root, path)

    /** How [file] is written: from [root] when inside, so that it is found again when the folder moves. */
    fun path(root: File, file: File): String = if (file.startsWith(root)) file.relativeTo(root).invariantSeparatorsPath else file.path

    /** Opens [file] for the map [id], once for each version of it; the one there before is let go. */
    @Synchronized
    fun open(id: String, file: File, table: String?): TilePack {
        val version = file.path + fileVersion(file)
        open[id]?.let { (v, t, pack) -> if (v == version && t == table) return pack else pack.close() }
        return TilePacks.open(file, table).also { open[id] = Triple(version, table, it) }
    }

    fun url(id: String, file: File) = "https://${RasterTiles.HOST}/$PATH/$id/${fileVersion(file)}/{z}/{x}/{y}"

    /** The tile pack/<id>/<version>/<z>/<x>/<y>; null when there is none. */
    fun tile(parts: List<String>): ByteArray? {
        val pack = open[parts.getOrNull(1)]?.third ?: return null
        val (z, x, y) = (3..5).map { parts.getOrNull(it)?.toIntOrNull() ?: return null }
        val grid = pack.about.grid ?: return pack.tile(z, x, y)
        return MadeTiles.fromPack(pack, grid, z, x, y)
    }
}

internal const val OWN_MAP = "own-map"

/**
 * Has the map show [bases] under everything of the project's, the first at the
 * bottom, each shown or not and as opaque as said; no others. The tiles of one
 * are asked for anew only when it is another one, not when it is moved.
 */
internal fun showBases(style: Style, bases: List<Triple<ShownBase, Boolean, Float>>) {
    val wanted = bases.flatMap { (base, _, _) -> layerIds(base) }
    val there = style.layers.map { it.id }.filter { it.startsWith(OWN_MAP) }
    // In another order, or with one in between: all its layers go and come back in place; the sources, and so the tiles, stay.
    val keep = there.filter { it in wanted }.takeIf { it == wanted }.orEmpty().toSet()
    for (id in there) if (id !in keep) style.removeLayer(id)
    val sources = bases.map { it.first.id }.toSet()
    for (source in style.sources.filter { it.id.startsWith(OWN_MAP) && it.id !in sources }) style.removeSource(source)
    var below = "bg"
    for ((base, visible, opacity) in bases) {
        if (style.getSource(base.id) == null) style.addSource(sourceOf(base))
        val shown = PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE)
        for ((i, id) in layerIds(base).withIndex()) {
            val rule = base.rules?.get(i)
            val layer = style.getLayer(id) ?: (if (rule == null) RasterLayer(id, base.id) else vectorLayer(id, base.id, rule, base.names)).also { style.addLayerAbove(it, below) }
            below = id
            layer.setProperties(
                shown,
                when (rule?.shape) {
                    null -> PropertyFactory.rasterOpacity(opacity)
                    VectorStyle.Shape.AREA -> PropertyFactory.fillOpacity(rule.opacity * opacity)
                    VectorStyle.Shape.LINE -> PropertyFactory.lineOpacity(rule.opacity * opacity)
                    VectorStyle.Shape.POINT -> PropertyFactory.circleOpacity(rule.opacity * opacity)
                    VectorStyle.Shape.NAME -> PropertyFactory.textOpacity(rule.opacity * opacity)
                },
            )
        }
    }
}

/** The map's layers that draw [base], bottom first. */
internal fun layerIds(base: ShownBase): List<String> = base.rules?.indices?.map { "${base.id}/$it" } ?: listOf(base.id)

private fun sourceOf(base: ShownBase): Source {
    val tiles = TileSet("2.2.0", *base.tiles.toTypedArray()).apply {
        setMinZoom(base.minZoom)
        setMaxZoom(base.maxZoom)
        base.bounds?.let { (west, south, east, north) -> setBounds(west.toFloat(), south.toFloat(), east.toFloat(), north.toFloat()) }
        if (base.fromSouth) scheme = "tms"
    }
    return if (base.rules == null) RasterSource(base.id, tiles, base.tileSize) else VectorSource(base.id, tiles)
}

// The layer that draws [rule] from the vector tiles of [source].
private fun vectorLayer(id: String, source: String, rule: VectorStyle.Rule, names: List<String>): Layer {
    fun sized() = Expression.interpolate(Expression.linear(), Expression.zoom(), *rule.width.map { (zoom, w) -> Expression.stop(zoom, w) }.toTypedArray())
    val kind = Expression.geometryType()
    fun shaped(vararg names: String) = Expression.any(*names.map { Expression.eq(kind, Expression.literal(it)) }.toTypedArray())
    val chosen = if (rule.kinds.isEmpty()) null else Expression.any(
        *VectorStyle.KIND_FIELDS.flatMap { field -> rule.kinds.map { Expression.eq(Expression.get(field), Expression.literal(it)) } }.toTypedArray(),
    )
    fun filter(shape: Expression) = if (chosen == null) shape else Expression.all(shape, chosen)
    val layer = when (rule.shape) {
        VectorStyle.Shape.AREA -> FillLayer(id, source).apply {
            sourceLayer = rule.from
            setFilter(filter(shaped("Polygon", "MultiPolygon")))
            setProperties(PropertyFactory.fillColor(rule.color))
        }
        VectorStyle.Shape.LINE -> LineLayer(id, source).apply {
            sourceLayer = rule.from
            setFilter(filter(shaped("LineString", "MultiLineString")))
            setProperties(PropertyFactory.lineColor(rule.color), PropertyFactory.lineWidth(sized()), PropertyFactory.lineCap(Property.LINE_CAP_ROUND), PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND))
        }
        VectorStyle.Shape.POINT -> CircleLayer(id, source).apply {
            sourceLayer = rule.from
            setFilter(filter(shaped("Point", "MultiPoint")))
            setProperties(PropertyFactory.circleColor(rule.color), PropertyFactory.circleRadius(sized()))
        }
        VectorStyle.Shape.NAME -> SymbolLayer(id, source).apply {
            sourceLayer = rule.from
            setProperties(
                PropertyFactory.textField(Expression.toString(Expression.coalesce(*names.map { Expression.get(it) }.toTypedArray(), Expression.literal("")))),
                PropertyFactory.textFont(arrayOf(Fonts.NAME)), PropertyFactory.textSize(sized()), PropertyFactory.textColor(rule.color),
                PropertyFactory.textHaloColor("#ffffff"), PropertyFactory.textHaloWidth(1.4f), PropertyFactory.textMaxWidth(8f),
                // The names of roads and rivers are drawn along them; the schemas keep those in layers of their own.
                PropertyFactory.symbolPlacement(if (rule.along) Property.SYMBOL_PLACEMENT_LINE else Property.SYMBOL_PLACEMENT_POINT),
            )
        }
    }
    if (rule.minZoom > 0) layer.minZoom = rule.minZoom.toFloat()
    return layer
}
