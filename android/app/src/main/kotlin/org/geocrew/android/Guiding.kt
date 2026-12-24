package org.geocrew.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.GeomagneticField
import android.location.Location
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.WayTo
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/** A place the user asked the way to on the map of [project]: its [name] (empty for a bare place) and position, as they were when asked. */
data class Guide(val project: String, val name: String, val longitude: Double, val latitude: Double)

/** The way from the phone's [position] to the place. */
internal fun Guide.from(position: Location): WayTo = WayTo.of(
    Xy(position.longitude, position.latitude), Xy(longitude, latitude),
    if (position.hasAccuracy()) position.accuracy.toDouble() else null,
)

/** The map apps that take the user there by car (ADR 0015): given the true position, each shifts it to its own map's. */
internal enum class CarMap(val label: Int, val app: String) {
    AMAP(R.string.way_amap, "com.autonavi.minimap") {
        // dev=1: the position is a true one, for Amap to shift; t=0: by car. lbs.amap.com/api/amap-mobile/guide/android/route
        override fun link(name: String, longitude: Double, latitude: Double) =
            "amapuri://route/plan/?sourceApplication=GeoCrew&dlat=${plain(latitude)}&dlon=${plain(longitude)}&dname=${escaped(name)}&dev=1&t=0"
    },
    BAIDU(R.string.way_baidu, "com.baidu.BaiduMap") {
        // Going there by car from where the phone is: lbsyun.baidu.com/faq/api?title=webapi/uri/andriod
        override fun link(name: String, longitude: Double, latitude: Double) =
            "baidumap://map/navi?location=${plain(latitude)},${plain(longitude)}&query=${escaped(name)}&coord_type=wgs84&src=andr.geocrew.geocrew"
    }, ;

    abstract fun link(name: String, longitude: Double, latitude: Double): String

    internal companion object {
        // Never in the form 1.0E-5, nor with a comma.
        private fun plain(degrees: Double) = String.format(Locale.ROOT, "%.7f", degrees)

        private fun escaped(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    }
}

// Opens [map] with the way to [guide]; false when the phone does not have it.
private fun openCarMap(context: Context, map: CarMap, guide: Guide, name: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(map.link(name, guide.longitude, guide.latitude))).setPackage(map.app).addCategory(Intent.CATEGORY_DEFAULT))
    true
} catch (_: ActivityNotFoundException) {
    false
}

/** How to go to [guide]: on foot, led on this map ([onWalk]), or by car, with a map app on the phone. */
@Composable
internal fun WayDialog(guide: Guide, onWalk: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val name = guide.name.ifBlank { stringResource(R.string.way_place) }
    var missing by remember { mutableStateOf<CarMap?>(null) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.way_title, name)) },
        text = {
            Column {
                val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.way_walk)) },
                    supportingContent = { Text(stringResource(R.string.way_walk_body)) },
                    leadingContent = { Icon(Icons.AutoMirrored.Rounded.DirectionsWalk, null) },
                    modifier = Modifier.clickable(onClick = onWalk),
                )
                for (map in CarMap.entries) {
                    ListItem(
                        colors = clear,
                        headlineContent = { Text(stringResource(map.label)) },
                        supportingContent = if (missing == map) {
                            { Text(stringResource(R.string.way_not_installed), color = MaterialTheme.colorScheme.error) }
                        } else {
                            null
                        },
                        leadingContent = { Icon(Icons.Rounded.DirectionsCar, null) },
                        modifier = Modifier.clickable { if (openCarMap(context, map, guide, name)) onDismiss() else missing = map },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The way to [guide] as the phone goes ([position], null before it is known):
 * an arrow that points there as the phone is held ([heading], from magnetic
 * north; without a compass, as on a map with north up), how far, and the azimuth.
 */
@Composable
internal fun GuidePanel(guide: Guide, position: Location?, heading: Float?, modifier: Modifier = Modifier, onStop: () -> Unit) {
    val way = position?.let(guide::from)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp,
        modifier = modifier.widthIn(max = 560.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val turn = if (way?.stage == WayTo.Stage.AWAY) way.turn(position?.trueHeading(heading) ?: 0.0) else null
            if (turn != null) {
                Icon(Icons.Rounded.Navigation, null, modifier = Modifier.size(32.dp).rotate(turn.toFloat()))
            } else {
                Icon(Icons.Rounded.Place, null, modifier = Modifier.size(32.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val off = way?.accuracy?.roundToInt()
                Text(
                    when {
                        way == null -> stringResource(R.string.track_waiting)
                        way.stage == WayTo.Stage.HERE -> stringResource(R.string.way_here)
                        way.stage == WayTo.Stage.NEAR -> stringResource(R.string.way_near)
                        else -> distanceText(way.metres)
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                val winds = stringArrayResource(R.array.way_winds)
                val azimuth = way?.takeIf { it.stage == WayTo.Stage.AWAY }?.let { w ->
                    w.bearing?.let { stringResource(R.string.way_bearing, winds[w.wind!!], azimuthText(it)) }
                }
                Text(
                    listOfNotNull(guide.name.ifBlank { stringResource(R.string.way_place) }, azimuth, off?.let { "±$it m" }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onStop) { Icon(Icons.Rounded.Close, stringResource(R.string.way_stop)) }
        }
    }
}

// The compass gives magnetic north, the way is from true north.
internal fun Location.trueHeading(magnetic: Float?): Double? =
    magnetic?.let { it.toDouble() + GeomagneticField(latitude.toFloat(), longitude.toFloat(), 0f, System.currentTimeMillis()).declination }

/** Draws the straight line from the phone at [position] to [guide], while there are both; again on each new style ([styleLoads]). */
@Composable
internal fun GuideLine(mapView: MapView, styleLoads: Int, guide: Guide?, position: Location?) {
    LaunchedEffect(styleLoads, guide, position) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>(GUIDE_SOURCE)?.setGeoJson(guideGeoJson(guide, position?.let { LatLng(it.latitude, it.longitude) }))
    }
}

/** The line from [from] to [guide] as the map's source wants it; empty without either. */
internal fun guideGeoJson(guide: Guide?, from: LatLng?): String = buildJsonObject {
    put("type", "FeatureCollection")
    putJsonArray("features") {
        if (guide == null || from == null) return@putJsonArray
        // The short way round: over the 180° meridian the line goes on past 180.
        val end = from.longitude + Math.IEEEremainder(guide.longitude - from.longitude, 360.0)
        addJsonObject {
            put("type", "Feature")
            putJsonObject("properties") {}
            putJsonObject("geometry") {
                put("type", "LineString")
                putJsonArray("coordinates") {
                    addJsonArray { add(from.longitude); add(from.latitude) }
                    addJsonArray { add(end); add(guide.latitude) }
                }
            }
        }
    }
}.toString()

/** Adds the layer that shows the way to a place to [style]: a whole line, as MapLibre 13.7.1 shows nothing of a dashed one on the emulator. */
internal fun addGuideLayer(style: Style) {
    style.addSource(GeoJsonSource(GUIDE_SOURCE))
    style.addLayer(
        LineLayer(GUIDE_SOURCE, GUIDE_SOURCE).withProperties(
            PropertyFactory.lineColor(MEASURE_COLOR),
            PropertyFactory.lineWidth(4f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        ),
    )
}

private const val GUIDE_SOURCE = "geocrew-guide"
