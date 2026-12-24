package org.geocrew.android

import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * The map's own sources and layers, put on [style] once it has loaded, in
 * the order they draw: the project's areas, lines and points, the other
 * places of conflicts, attitude symbols, names, conflict marks, the
 * measurement or drawing, then the track, the team and this phone's place.
 * Line names start turned for the map's [bearing]; the map turns them as it turns.
 */
internal fun addMapLayers(style: Style, bearing: Double) {
    for (source in listOf(POINT_SOURCE, ATTITUDE_MARKS, SHAPE_LABELS)) style.addSource(GeoJsonSource(source))
    shapeLayers(0).forEach(style::addLayer)
    // The other place of a feature whose geometry is in conflict (protocol v1 6.5), in the marks' colour: a ring for a
    // point with a line from the point to it, a line or an area's outline. Under the points, which keep their look.
    // Solid: MapLibre drew no line with a dash array on the emulator.
    style.addSource(GeoJsonSource(CONFLICT_PLACES))
    style.addLayer(
        LineLayer("$CONFLICT_PLACES-line", CONFLICT_PLACES).withProperties(
            PropertyFactory.lineColor(CONFLICT_COLOR),
            PropertyFactory.lineWidth(2f),
            PropertyFactory.lineOpacity(Expression.get(OPACITY)),
        ).withFilter(Expression.any(isType("LineString"), isType("Polygon"))),
    )
    style.addLayer(
        CircleLayer("$CONFLICT_PLACES-point", CONFLICT_PLACES).withProperties(
            PropertyFactory.circleRadius(Expression.get(SIZE)),
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleStrokeColor(CONFLICT_COLOR),
            PropertyFactory.circleStrokeWidth(2f),
            PropertyFactory.circleStrokeOpacity(Expression.get(OPACITY)),
        ).withFilter(isType("Point")),
    )
    (pointLayers(0) + nameLayers(0, bearing)).forEach(style::addLayer)
    // Features with conflicts to settle (protocol v1 6.5): a mark above each, over the labels and clear of them.
    // Its image and opacity come from the feature, as a label's do: with constant ones MapLibre drew no icon.
    style.addSource(GeoJsonSource(CONFLICT_MARKS))
    style.addLayer(
        SymbolLayer(CONFLICT_MARKS, CONFLICT_MARKS).withProperties(
            PropertyFactory.iconImage(Expression.get(MapLabels.PROPERTY)),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconOffset(Expression.get(MARK_OFFSET)),
            PropertyFactory.iconOpacity(Expression.get(OPACITY)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ),
    )
    // The measurement on top of everything: its line or polygon, and its points.
    style.addSource(GeoJsonSource(MEASURE_SOURCE))
    style.addLayer(
        FillLayer("$MEASURE_SOURCE-fill", MEASURE_SOURCE).withProperties(
            PropertyFactory.fillColor(MEASURE_COLOR),
            PropertyFactory.fillOpacity(0.2f),
        ).withFilter(Expression.eq(Expression.geometryType(), Expression.literal("Polygon"))),
    )
    style.addLayer(
        LineLayer("$MEASURE_SOURCE-line", MEASURE_SOURCE).withProperties(
            PropertyFactory.lineColor(MEASURE_COLOR),
            PropertyFactory.lineWidth(3f),
        ).withFilter(Expression.eq(Expression.geometryType(), Expression.literal("LineString"))),
    )
    style.addLayer(
        // A drawing's vertices are marked by role: the picked one bigger and blue, the middles of sides small and hollow.
        CircleLayer("$MEASURE_SOURCE-points", MEASURE_SOURCE).withProperties(
            PropertyFactory.circleRadius(
                Expression.match(
                    Expression.get("role"), Expression.literal(5f),
                    Expression.stop("picked", 9f), Expression.stop("middle", 4f), Expression.stop("snap", 12f),
                ),
            ),
            PropertyFactory.circleColor(
                Expression.toColor(
                    Expression.match(
                        Expression.get("role"), Expression.literal(MEASURE_COLOR),
                        Expression.stop("picked", PICKED_COLOR), Expression.stop("middle", "#ffffff"), Expression.stop("snap", "rgba(0, 0, 0, 0)"),
                    ),
                ),
            ),
            PropertyFactory.circleStrokeColor(
                Expression.toColor(
                    Expression.match(Expression.get("role"), Expression.literal("#ffffff"), Expression.stop("middle", MEASURE_COLOR), Expression.stop("snap", SNAP_COLOR)),
                ),
            ),
            PropertyFactory.circleStrokeWidth(Expression.match(Expression.get("role"), Expression.literal(2f), Expression.stop("snap", 3f))),
        ).withFilter(Expression.eq(Expression.geometryType(), Expression.literal("Point"))),
    )
    // The place on the map under the finger on a profile's chart.
    style.addSource(GeoJsonSource(PROFILE_MARK))
    style.addLayer(
        CircleLayer(PROFILE_MARK, PROFILE_MARK).withProperties(
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleColor(MEASURE_COLOR),
            PropertyFactory.circleStrokeColor("#ffffff"),
            PropertyFactory.circleStrokeWidth(3f),
        ),
    )
    addTrackLayers(style)
    addMarkedLayers(style)
    addGuideLayer(style)
    addTeamLayers(style)
    addMyLocationLayers(style)
}

/** The map's layers that draw band [band] of the vector layers ([MapStack]), bottom first; the band on top has the marks of conflicts in between ([addMapLayers]). */
internal fun bandLayers(band: Int, bearing: Double): List<Layer> = shapeLayers(band) + pointLayers(band) + nameLayers(band, bearing)

private fun shapeLayers(band: Int): List<Layer> = buildList {
    fun within(filter: Expression) = Expression.all(inBand(band), filter)
    // Areas under lines under points, each in its layer's colour.
    add(
        FillLayer(bandId(FEATURE_FILL, band), POINT_SOURCE).withProperties(
            PropertyFactory.fillColor(Expression.get(FEATURE_COLOR)),
            PropertyFactory.fillOpacity(Expression.product(Expression.get(OPACITY), Expression.get(FILL))),
        ).withFilter(within(isType("Polygon"))),
    )
    // A rock's pattern over the colour, where the style asks for one.
    add(
        FillLayer(bandId(FEATURE_PATTERN, band), POINT_SOURCE).withProperties(
            PropertyFactory.fillPattern(Expression.get(PatternPictures.PROPERTY)),
            PropertyFactory.fillOpacity(Expression.get(OPACITY)),
        ).withFilter(within(Expression.all(isType("Polygon"), Expression.has(PatternPictures.PROPERTY)))),
    )
    add(
        LineLayer(bandId(FEATURE_LINE, band), POINT_SOURCE).withProperties(
            // An area's edge may have a colour of its own; a line is in its own only.
            PropertyFactory.lineColor(Expression.switchCase(isType("Polygon"), Expression.coalesce(Expression.get(STROKE), Expression.get(FEATURE_COLOR)), Expression.get(FEATURE_COLOR))),
            PropertyFactory.lineOpacity(Expression.get(OPACITY)),
            PropertyFactory.lineWidth(Expression.get(WIDTH)),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        ).withFilter(within(Expression.all(Expression.any(isType("LineString"), isType("Polygon")), Expression.not(Expression.has(LinePictures.PROPERTY))))),
    )
    // Broken ones, over the others: a layer of their own, for a line without a picture is not drawn by a layer that has them.
    add(
        LineLayer(bandId(FEATURE_DASHES, band), POINT_SOURCE).withProperties(
            PropertyFactory.linePattern(Expression.get(LinePictures.PROPERTY)),
            PropertyFactory.lineOpacity(Expression.get(OPACITY)),
            PropertyFactory.lineWidth(Expression.get(WIDTH)),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ).withFilter(within(Expression.all(Expression.any(isType("LineString"), isType("Polygon")), Expression.has(LinePictures.PROPERTY)))),
    )
    // Teeth and the like along lines, as a line as wide as they reach.
    add(
        LineLayer(bandId(FEATURE_MARKS, band), POINT_SOURCE).withProperties(
            PropertyFactory.linePattern(Expression.get(MarkPictures.PROPERTY)),
            PropertyFactory.lineOpacity(Expression.get(OPACITY)),
            PropertyFactory.lineWidth(Expression.get(MarkPictures.WIDTH)),
        ).withFilter(within(Expression.all(isType("LineString"), Expression.has(MarkPictures.PROPERTY)))),
    )
}

private fun pointLayers(band: Int): List<Layer> = buildList {
    fun within(filter: Expression) = Expression.all(inBand(band), filter)
    add(
        CircleLayer(bandId(POINT_SOURCE, band), POINT_SOURCE).withProperties(
            PropertyFactory.circleRadius(Expression.get(SIZE)),
            PropertyFactory.circleColor(Expression.get(FEATURE_COLOR)),
            PropertyFactory.circleOpacity(Expression.get(DOT_OPACITY)),
            PropertyFactory.circleStrokeOpacity(Expression.get(DOT_OPACITY)),
            PropertyFactory.circleStrokeColor(Expression.coalesce(Expression.get(STROKE), Expression.literal("#ffffff"))),
            PropertyFactory.circleStrokeWidth(2f),
        ).withFilter(within(isType("Point"))),
    )
    // Points as pictures of their layers' shapes, when not all are circles ([PointPictures]): one over another in the
    // features' order, as the circles are, which are clear then and still found by a tap.
    add(
        SymbolLayer(bandId(POINT_SHAPES, band), POINT_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(PointPictures.PROPERTY)),
            PropertyFactory.iconOpacity(Expression.get(OPACITY)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.symbolZOrder(Property.SYMBOL_Z_ORDER_SOURCE),
        ).withFilter(within(Expression.all(Expression.has(PointPictures.PROPERTY), isType("Point")))),
    )
}

private fun nameLayers(band: Int, bearing: Double): List<Layer> = buildList {
    fun within(filter: Expression) = Expression.all(inBand(band), filter)
    // Attitude symbols over the points of layers whose style asks for them, drawn for north up and turned with the map.
    // Their images and opacity come from the features, as the labels' do.
    add(
        SymbolLayer(bandId(ATTITUDE_MARKS, band), ATTITUDE_MARKS).withProperties(
            PropertyFactory.iconImage(Expression.get(MapLabels.PROPERTY)),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconOpacity(Expression.get(OPACITY)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ).withFilter(inBand(band)),
    )
    // Point names to the right of the points; MapLibre keeps them from piling up. A layer for each zoom labels
    // can be set to show from (MapLabels.ZOOMS), so the map hides them below it without the labels being made again.
    for (zoom in MapLabels.ZOOMS) {
        add(
            SymbolLayer(bandId(labelLayer(POINT_LABELS, zoom), band), POINT_SOURCE).withProperties(
                PropertyFactory.iconImage(Expression.get(MapLabels.PROPERTY)),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_LEFT),
                PropertyFactory.iconOffset(Expression.get(LABEL_OFFSET)),
                PropertyFactory.iconOpacity(Expression.get(OPACITY)),
            ).withFilter(within(Expression.all(Expression.has(MapLabels.PROPERTY), isType("Point"), labelZoomIs(zoom)))).apply { minZoom = zoom.toFloat() },
        )
    }
    // Names of lines (turned with them, so they turn with the map) and of areas (upright on the screen).
    for ((kind, alignment) in listOf("line" to Property.ICON_ROTATION_ALIGNMENT_MAP, "area" to Property.ICON_ROTATION_ALIGNMENT_VIEWPORT)) {
        for (zoom in MapLabels.ZOOMS) {
            add(
                SymbolLayer(bandId(labelLayer("$SHAPE_LABELS-$kind", zoom), band), SHAPE_LABELS).withProperties(
                    PropertyFactory.iconImage(Expression.get(MapLabels.PROPERTY)),
                    PropertyFactory.iconRotate(if (kind == "line") MapLabels.upright(bearing) else Expression.literal(0f)),
                    PropertyFactory.iconRotationAlignment(alignment),
                    // Turned with the label: along a line for a line's.
                    PropertyFactory.iconOffset(Expression.get(LABEL_OFFSET)),
                    PropertyFactory.iconOpacity(Expression.get(OPACITY)),
                ).withFilter(within(Expression.all(Expression.eq(Expression.get(MapLabels.KIND), Expression.literal(kind)), labelZoomIs(zoom)))).apply { minZoom = zoom.toFloat() },
            )
        }
    }
}

// Features drawn in band [band]: those in the one on top do not say.
private fun inBand(band: Int): Expression = if (band == 0) Expression.not(Expression.has(BAND)) else Expression.eq(Expression.get(BAND), Expression.literal(band))

// The map layers that draw the lines and areas of the features source.
internal const val FEATURE_LINE = "geocrew-points-line"
internal const val FEATURE_FILL = "geocrew-points-fill"

// Features of geometry [type] (Point, LineString, Polygon), single or multi.
internal fun isType(type: String): Expression =
    Expression.any(Expression.eq(Expression.geometryType(), Expression.literal(type)), Expression.eq(Expression.geometryType(), Expression.literal("Multi$type")))

// The map layer that draws broken lines and edges.
internal const val FEATURE_DASHES = "geocrew-feature-dashes"
internal const val FEATURE_PATTERN = "geocrew-feature-pattern"
internal const val FEATURE_MARKS = "geocrew-feature-marks"

// The map layer that draws the points of the features source as pictures.
internal const val POINT_SHAPES = "geocrew-point-shapes"

// Where the names of lines and areas are shown, as points.
internal const val SHAPE_LABELS = "geocrew-shape-labels"

// The label layer [base] for labels that show from map zoom [zoom] on: the base itself for those always shown.
internal fun labelLayer(base: String, zoom: Int) = if (zoom == 0) base else "$base-z$zoom"

// Labels set to show from map zoom [zoom] on (one of MapLabels.ZOOMS); a label that does not say shows always.
internal fun labelZoomIs(zoom: Int): Expression =
    Expression.eq(Expression.coalesce(Expression.get(MapLabels.ZOOM), Expression.literal(0)), Expression.literal(zoom))

// The marks of the features with conflicts to settle, and the image they show.
internal const val CONFLICT_MARKS = "geocrew-conflict-marks"
internal const val ATTITUDE_MARKS = "geocrew-attitude-marks"
internal const val CONFLICT_MARK = "geocrew-conflict"

// The other places of geometries in conflict, in the marks' colour.
internal const val CONFLICT_PLACES = "geocrew-conflict-places"
internal const val CONFLICT_COLOR = "#ff8f00"

// How far above its place a conflict mark sits.
internal const val MARK_OFFSET = "_mark_offset"

// The measuring tool's source on the map, and its colour.
internal const val MEASURE_SOURCE = "geocrew-measure"
internal const val MEASURE_COLOR = "#ff6d00"

// The place a profile's chart points at.
internal const val PROFILE_MARK = "geocrew-profile"

// A drawing's picked vertex.
internal const val PICKED_COLOR = "#1565c0"

// Where drawing snaps: the layers it snaps to, and the ring that shows it.
internal val SNAP_LAYERS = arrayOf(POINT_SOURCE, FEATURE_LINE, FEATURE_DASHES, FEATURE_FILL)
internal const val SNAP_COLOR = "#d500f9"

// Feature properties the map reads: the band its layer is drawn in when it is not the one on top ([MapStack]), and the colour of its layer.
internal const val BAND = "_band"
internal const val FEATURE_COLOR = "_color"

// The point's layer's opacity, and its dot's: 0 under an attitude symbol.
internal const val OPACITY = "_opacity"
internal const val DOT_OPACITY = "_dot_opacity"

// The layer's style: a point's radius, a line's width, an area's fill opacity.
internal const val SIZE = "_size"
internal const val WIDTH = "_width"
internal const val FILL = "_fill"

// The colour round a point or an area, where its style says one.
internal const val STROKE = "_stroke"
internal const val LABEL_OFFSET = "_label_offset"
