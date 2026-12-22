package org.geocrew.android

import android.location.Location
import android.os.SystemClock
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * A teammate's last shared position (protocol v1 10.3): who, where, when on the server's clock, and when this phone got
 * it ([got], elapsed realtime in ms). It leaves the map by when it came, as this phone's clock may not match the server's.
 */
data class TeamPosition(val member: String, val name: String, val lon: Double, val lat: Double, val at: Instant, val got: Long)

/** A position message of the realtime channel, come at [got] (elapsed realtime, ms), as a [TeamPosition]; null when it is not one. */
internal fun teamPosition(o: JsonObject, got: Long): TeamPosition? {
    fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    val member = text("member") ?: return null
    val lon = (o["lon"] as? JsonPrimitive)?.doubleOrNull ?: return null
    val lat = (o["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
    val at = text("at")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.now()
    return TeamPosition(member, text("nickname") ?: "", lon, lat, at, got)
}

/** What this phone sends to share its position (10.3): where, how well, and when, with its own clock to set against the server's. */
internal fun positionMessage(at: Location): String = buildJsonObject {
    put("type", "position")
    put("lon", at.longitude)
    put("lat", at.latitude)
    if (at.hasAltitude()) put("alt", at.altitude)
    if (at.hasAccuracy()) put("accuracy", at.accuracy.toDouble())
    if (at.hasBearing()) put("heading", at.bearing.toDouble())
    if (at.hasSpeed()) put("speed", at.speed.toDouble())
    // When the fix was taken on this phone's clock, as client_now is, for the server to set the two against each other:
    // the fix's own time comes from the satellites, and a phone clock that is off would shift it on the server.
    val now = Instant.now()
    val age = (SystemClock.elapsedRealtimeNanos() - at.elapsedRealtimeNanos).coerceAtLeast(0) / 1_000_000
    put("at", now.minusMillis(age).toString())
    put("client_now", now.toString())
}.toString()

/** Teammates' positions on the map: an orange dot each, grey once older than [STALE_MS], their name beside it. */
internal fun addTeamLayers(style: Style) {
    style.addSource(GeoJsonSource(TEAM_SOURCE))
    style.addLayer(
        CircleLayer("$TEAM_SOURCE-dot", TEAM_SOURCE).withProperties(
            PropertyFactory.circleRadius(7f),
            PropertyFactory.circleColor(Expression.get(COLOR)),
            PropertyFactory.circleStrokeColor("#ffffff"),
            PropertyFactory.circleStrokeWidth(2f),
        ),
    )
    style.addLayer(
        SymbolLayer("$TEAM_SOURCE-name", TEAM_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(MapLabels.PROPERTY)),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_LEFT),
            PropertyFactory.iconOffset(arrayOf(8f, 0f)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ),
    )
}

/** [positions] as the team source's features at [now] ([elapsed] in elapsed realtime, ms), the pictures of their names put in [pictures]. */
internal fun teamGeoJson(positions: Collection<TeamPosition>, now: Instant, elapsed: Long, pictures: Pictures, density: Float): JsonObject {
    val features = buildJsonArray {
        for (p in positions) {
            if (p.expired(elapsed)) continue
            addJsonObject {
                put("type", "Feature")
                putJsonObject("geometry") {
                    put("type", "Point")
                    putJsonArray("coordinates") { add(JsonPrimitive(p.lon)); add(JsonPrimitive(p.lat)) }
                }
                putJsonObject("properties") {
                    put(NAME, p.name)
                    put(COLOR, if (now.toEpochMilli() - p.at.toEpochMilli() > STALE_MS) STALE_COLOR else FRESH_COLOR)
                }
            }
        }
    }
    MapLabels.pictures(features, NAME, pictures, density)
    return buildJsonObject {
        put("type", "FeatureCollection")
        put("features", JsonArray(MapLabels.label(features, NAME)))
    }
}

const val TEAM_SOURCE = "geocrew-team"
private const val NAME = "name"
private const val COLOR = "_color"
private const val FRESH_COLOR = "#e8710a"
private const val STALE_COLOR = "#9aa0a6"

/** A position older than this shows grey: that teammate may have stopped sharing or lost signal. */
const val STALE_MS = 5 * 60 * 1000L

/** A position nothing came after for this long leaves the map, as the server lets it go after 15 minutes (protocol v1 10.3). */
const val EXPIRED_MS = 15 * 60 * 1000L

/**
 * Whether this position is too old to show at [now] (elapsed realtime, ms): nothing came from that teammate for
 * [EXPIRED_MS], who stopped sending or no longer may be seen.
 */
internal fun TeamPosition.expired(now: Long): Boolean = now - got > EXPIRED_MS

/** How often this phone shares its position while sharing is on. */
const val SHARE_EVERY_MS = 10_000L
