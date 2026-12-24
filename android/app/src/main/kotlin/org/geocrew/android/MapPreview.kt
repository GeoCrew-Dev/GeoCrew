package org.geocrew.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/** Shows [places], longitude and latitude, on the map: what [PhotoFate]s would become, or what was searched for; again on each new style ([styleLoads]), and none once there are none. */
@Composable
internal fun MapPreview(mapView: MapView, styleLoads: Int, places: List<Pair<Double, Double>>) {
    LaunchedEffect(styleLoads, places) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        val features = buildJsonObject {
            put("type", "FeatureCollection")
            putJsonArray("features") { for ((x, y) in places) add(previewPoint(x, y)) }
        }
        style.getSourceAs<GeoJsonSource>(PREVIEW_SOURCE)?.setGeoJson(features.toString())
    }
}

internal fun previewPoint(longitude: Double, latitude: Double): JsonObject = buildJsonObject {
    put("type", "Feature")
    put("properties", JsonObject(emptyMap()))
    putJsonObject("geometry") {
        put("type", "Point")
        putJsonArray("coordinates") { add(longitude); add(latitude) }
    }
}

/** Adds the layer of what is not saved, or no part of the project, to [style]: in the measuring tool's colour, unlike any layer's points. */
internal fun addPreviewLayer(style: Style) {
    style.addSource(GeoJsonSource(PREVIEW_SOURCE))
    style.addLayer(
        CircleLayer(PREVIEW_SOURCE, PREVIEW_SOURCE).withProperties(
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleColor(MEASURE_COLOR),
            PropertyFactory.circleStrokeColor("#ffffff"),
            PropertyFactory.circleStrokeWidth(2f),
        ),
    )
}

private const val PREVIEW_SOURCE = "geocrew-preview"
