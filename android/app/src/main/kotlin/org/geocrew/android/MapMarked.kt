package org.geocrew.android

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

// Features of a layer marked on the map together, as those a figure found: rings round points, a line along lines and round areas.

/** The features [marked] stands for, out of [collections], as the map's source takes them: only their shapes. */
internal fun markedGeoJson(marked: PickedRows?, collections: Map<String, JsonObject>): String {
    val features = if (marked == null) emptyList() else (collections[marked.layer]?.get("features") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { fidOf(it) in marked.fids }
    return JsonObject(
        mapOf(
            "type" to JsonPrimitive("FeatureCollection"),
            "features" to JsonArray(
                features.mapNotNull { f ->
                    (f["geometry"] as? JsonObject)?.let { JsonObject(mapOf("type" to JsonPrimitive("Feature"), "properties" to JsonObject(emptyMap()), "geometry" to it)) }
                },
            ),
        ),
    ).toString()
}

/** Marks [marked] on the map, again on each new style ([styleLoads]) and as the features change. */
@Composable
internal fun MarkedOnMap(mapView: MapView, styleLoads: Int, marked: PickedRows?, collections: Map<String, JsonObject>) {
    LaunchedEffect(styleLoads, marked, marked?.let { collections[it.layer] }) {
        val source = mapView.awaitMap().style?.getSourceAs<GeoJsonSource>(MARKED_SOURCE) ?: return@LaunchedEffect
        source.setGeoJson(withContext(Dispatchers.Default) { markedGeoJson(marked, collections) })
    }
}

/** Adds the layers that mark features to [style]: over the features, whole lines, as dashed ones show nothing on the emulator. */
internal fun addMarkedLayers(style: Style) {
    style.addSource(GeoJsonSource(MARKED_SOURCE))
    style.addLayer(
        LineLayer("$MARKED_SOURCE-line", MARKED_SOURCE).withProperties(PropertyFactory.lineColor(MEASURE_COLOR), PropertyFactory.lineWidth(4f), PropertyFactory.lineOpacity(0.85f))
            .withFilter(Expression.any(isType("LineString"), isType("Polygon"))),
    )
    style.addLayer(
        CircleLayer(MARKED_SOURCE, MARKED_SOURCE).withProperties(
            PropertyFactory.circleRadius(12f),
            PropertyFactory.circleColor("rgba(0, 0, 0, 0)"),
            PropertyFactory.circleStrokeColor(MEASURE_COLOR),
            PropertyFactory.circleStrokeWidth(3.5f),
        ).withFilter(isType("Point")),
    )
}

/** Says how many features are marked and of which layer, with its table opened at them ([onTable]) and an end to it ([onStop]). */
@Composable
internal fun MarkedPanel(marked: PickedRows, modifier: Modifier = Modifier, onTable: () -> Unit, onStop: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp,
        modifier = modifier.widthIn(max = 560.dp),
    ) {
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                pluralStringResource(R.plurals.geo_marked, marked.fids.size, marked.fids.size, marked.layer),
                Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onTable) { Text(stringResource(R.string.attribute_table)) }
            IconButton(onClick = onStop) { Icon(Icons.Rounded.Close, stringResource(R.string.geo_unmark)) }
        }
    }
}

private const val MARKED_SOURCE = "geocrew-marked"
