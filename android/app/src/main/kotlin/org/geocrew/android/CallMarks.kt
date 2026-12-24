package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.core.graphics.createBitmap
import kotlin.math.ceil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

// Who calls for help and who is late back, on the map (protocol v1 11.6): a red mark with their name, over everything.

private const val CALL_SOURCE = "geocrew-calls"
private const val MARK = "_mark"
private const val NAME = "name"

internal fun addCallLayers(style: Style) {
    style.addSource(GeoJsonSource(CALL_SOURCE))
    // The picture comes from the feature: with a constant one MapLibre draws no icon (see CONFLICT_MARKS).
    style.addLayer(
        SymbolLayer("$CALL_SOURCE-mark", CALL_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(MARK)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ).withFilter(Expression.has(MARK)),
    )
    style.addLayer(
        SymbolLayer("$CALL_SOURCE-name", CALL_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(MapLabels.PROPERTY)),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_LEFT),
            PropertyFactory.iconOffset(arrayOf(20f, 0f)),
            PropertyFactory.iconAllowOverlap(true),
        ).withFilter(Expression.has(MapLabels.PROPERTY)),
    )
}

/** The [calls] whose place matters now: help called for by another, and where someone late back set out from. The user's own is where they are. */
internal fun callsOnMap(calls: List<JsonObject>): List<JsonObject> = calls.filter { c ->
    c.text("open") == "true" && c.text("by_me") != "true" && placeOf(c) != null && (c.text("kind") == "help" || c.text("kind") == "outing" && c.text("late") == "true")
}

internal fun callGeoJson(calls: List<JsonObject>, someone: String, pictures: Pictures, density: Float): JsonObject {
    pictures.add(MARK_PICTURE) { callMark(density) }
    val marks = buildJsonArray {
        for (c in callsOnMap(calls)) {
            val at = placeOf(c) ?: continue
            addJsonObject {
                put("type", "Feature")
                putJsonObject("geometry") {
                    put("type", "Point")
                    putJsonArray("coordinates") { add(JsonPrimitive(at.x)); add(JsonPrimitive(at.y)) }
                }
                putJsonObject("properties") {
                    put(NAME, c.text("by_name").orEmpty().ifEmpty { someone })
                    put(MARK, MARK_PICTURE)
                }
            }
        }
    }
    MapLabels.pictures(marks, NAME, pictures, density)
    return buildJsonObject {
        put("type", "FeatureCollection")
        put("features", MapLabels.label(marks, NAME))
    }
}

/** Those calling for help or late back, drawn on the map as they change. */
@Composable
internal fun CallsOnMap(mapView: MapView, desk: CallDesk, styleLoads: Int, pictures: StylePictures) {
    val density = LocalDensity.current.density
    val someone = stringResource(R.string.call_someone)
    LaunchedEffect(styleLoads, desk.list) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>(CALL_SOURCE)?.setGeoJson(callGeoJson(desk.calls, someone, pictures.on(style), density).toString())
    }
}

private const val MARK_PICTURE = "geocrew-call"

// A red ring with a red middle, rimmed in white: nothing else on the map is drawn so.
private fun callMark(density: Float): Bitmap {
    val size = ceil(40f * density).toInt()
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val c = size / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    for ((radius, color) in listOf(19f to Color.WHITE, 17f to RED, 11.5f to Color.WHITE, 9f to RED)) {
        paint.color = color
        canvas.drawCircle(c, c, radius * density, paint)
    }
    return bitmap
}

private const val RED = 0xFFD32F2F.toInt()

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
