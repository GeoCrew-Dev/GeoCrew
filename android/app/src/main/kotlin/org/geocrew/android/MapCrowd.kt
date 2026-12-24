package org.geocrew.android

import android.graphics.Bitmap
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.edit.toGeoJson
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.sources.GeoJsonSource

// Layers of very many features. Each name on the map is a picture (MapLabels), and a layer of a hundred thousand points with
// names of their own would take as many: minutes of drawing on the main thread, and more memory than an app may have. So a
// crowded layer has its names and attitude symbols made only for what is in sight, as many as there is room for on the
// screen, and others as the map comes to rest elsewhere. Its features themselves are all drawn, as any layer's.

/** A layer with more features than this is crowded. */
internal const val CROWD = 2_000

/** What the map shows once it is at rest: [box] is its west, south, east and north, in degrees. */
internal data class InSight(val box: List<Double>, val zoom: Double)

/** The names of those of [layers] that are crowded, by what is in them ([collections]). */
internal fun crowded(layers: List<JsonObject>, collections: Map<String, JsonObject>): Set<String> =
    layers.mapNotNull { l -> l.text("name")?.takeIf { countOf(collections[it]) > CROWD } }.toSet()

private fun countOf(collection: JsonObject?): Int = (collection?.get("features") as? JsonArray)?.size ?: 0

/** [layers] with nothing but the features of those of [crowd] to draw: no names unless [names], no attitude symbols unless [symbols]. */
internal fun quiet(layers: List<JsonObject>, crowd: Set<String>, names: Boolean = false, symbols: Boolean = false): List<JsonObject> = if (crowd.isEmpty()) layers else layers.map { l ->
    if (l.text("name") !in crowd) return@map l
    val less = (l["style"] as? JsonObject).orEmpty().toMutableMap()
    if (!names) less["label"] = JsonPrimitive("")
    if (!symbols) less["attitude"] = JsonPrimitive(false)
    JsonObject(l + ("style" to JsonObject(less)))
}

/** Where the features of a layer stand that may have a name or a symbol: worked out once, to be asked each time the map comes to rest. */
internal class Standing private constructor(private val features: JsonArray, private val x: DoubleArray, private val y: DoubleArray, private val which: IntArray) {
    /**
     * The features [within] sight, and a little round it, that [wanted] says have something to show, one to each stretch of the
     * map as [wide] and [high] in dp as what they show: what more there were would lie on one another. The stretches stay
     * where they are on the ground while the map is moved, and so do the names in them.
     */
    fun inSight(within: InSight, wide: Double, high: Double, wanted: (JsonObject) -> Boolean): List<JsonObject> {
        val (west, south, east, north) = within.box
        val (beyondX, beyondY) = (east - west) * BEYOND to (north - south) * BEYOND
        // In quarter steps, as a pinch never ends where it began.
        val world = TILE_DP * 2.0.pow(Math.round(within.zoom * 4) / 4.0)
        val taken = HashSet<Long>()
        val found = LinkedHashSet<Int>()
        for (i in x.indices) {
            if (y[i] < south - beyondY || y[i] > north + beyondY) continue
            // Across the 180th meridian the map counts on.
            val at = when {
                x[i] < west - beyondX -> x[i] + 360
                x[i] > east + beyondX -> x[i] - 360
                else -> x[i]
            }
            if (at < west - beyondX || at > east + beyondX) continue
            val column = floor((at + 180) / 360 * world / wide).toLong()
            val row = floor((1 - ln(tan(PI / 4 + Math.toRadians(y[i].coerceIn(-85.0, 85.0)) / 2)) / PI) / 2 * world / high).toLong()
            val place = column shl 32 xor (row and 0xffffffffL)
            if (place in taken) continue
            if (which[i] in found || wanted(features[which[i]] as JsonObject)) {
                taken += place
                found += which[i]
                if (found.size >= MOST) break
            }
        }
        return found.map { features[it] as JsonObject }
    }

    companion object {
        // How much further than the screen, as a share of it: names are there already as the map is moved a little.
        private const val BEYOND = 0.25
        private const val TILE_DP = 512.0

        // More than any screen has room for at the smallest names.
        private const val MOST = 1_500

        fun of(features: JsonArray, look: () -> Unit = {}): Standing {
            var x = DoubleArray(features.size)
            var y = DoubleArray(features.size)
            var which = IntArray(features.size)
            var n = 0
            fun put(at: Pair<Double, Double>, i: Int) {
                if (n == x.size) {
                    x = x.copyOf(n * 2 + 1)
                    y = y.copyOf(n * 2 + 1)
                    which = which.copyOf(n * 2 + 1)
                }
                x[n] = at.first
                y[n] = at.second
                which[n++] = i
            }
            for ((i, feature) in features.withIndex()) {
                look()
                val f = feature as? JsonObject ?: continue
                val point = coordinatesOf(f)
                if (point != null) put(point, i) else for ((at) in MapLabels.anchors(f["geometry"] as? JsonObject)) put(at, i)
            }
            return Standing(features, x.copyOf(n), y.copyOf(n), which.copyOf(n))
        }
    }
}

/**
 * The crowded [layers] of a map, with what is in them ([collections]) and who last edited it ([editors]); and what the other
 * layers have of [names] and symbols ([attitudes]), as text. What stood where is taken from [before] for a layer that is still the same.
 */
internal class Crowded(
    val layers: List<JsonObject>,
    private val collections: Map<String, JsonObject>,
    val editors: Map<String, Map<Long, String>>,
    val names: String,
    val attitudes: String,
    before: Crowded? = null,
) {
    // One sight may still be worked out, to be thrown away, as the next is.
    private val standing: ConcurrentHashMap<String, Standing> = ConcurrentHashMap()

    init {
        if (before != null) for ((name, stand) in before.standing) if (collections[name] != null && collections[name] === before.collections[name]) standing[name] = stand
    }

    /** What of the crowded layers has a name, and what an attitude symbol, [within] sight: as [mapPictures] and [mapTexts] take them. */
    suspend fun inSight(within: InSight): Shown = withContext(Dispatchers.Default) {
        val named = LinkedHashMap<String, JsonObject>()
        val marked = LinkedHashMap<String, JsonObject>()
        for (l in layers) {
            if (l.text("visible") == "false") continue
            val name = l.text("name") ?: continue
            val collection = collections[name] ?: continue
            val features = collection["features"] as? JsonArray ?: continue
            val stand = standing.getOrPut(name) { Standing.of(features) { ensureActive() } }
            val look = styleOf(l, layerColor(madeIndex(l)))
            val field = labelField(look, collection)
            val who = editors[name].orEmpty()
            val size = look.labelLook().size.toDouble()
            if (field != null || who.isNotEmpty()) {
                named[name] = only(collection, stand.inSight(within, NAME_WIDE * size, NAME_HIGH * size) { f -> MapLabels.has(f, field) || fidOf(f)?.let(who::get) != null })
            }
            val fields = if (look.attitude) attitudeFields(formFields(collection)) else null
            if (fields != null) {
                marked[name] = only(collection, stand.inSight(within, SYMBOL, SYMBOL) { f -> MapLabels.attitudeOf(f["properties"] as? JsonObject, fields.dipDirection.name, fields.dip.name) != null })
            }
        }
        Shown(named, marked)
    }

    private fun only(collection: JsonObject, features: List<JsonObject>) = JsonObject(collection + ("features" to JsonArray(features)))

    class Shown(val named: Map<String, JsonObject>, val marked: Map<String, JsonObject>)

    private companion object {
        // About how much of the screen a name takes, for a type size of 1, and a symbol, in dp.
        const val NAME_WIDE = 5.0
        const val NAME_HIGH = 1.6
        const val SYMBOL = 26.0
    }
}

/** The names of the points of [layers] among [collections], as places of their own beside those of lines and areas ([shapeLabels]). */
internal fun pointNames(layers: List<JsonObject>, collections: Map<String, JsonObject>, editors: Map<String, Map<Long, String>>): Sequence<JsonObject> =
    mapFeatures(layers.filter { it.text("geometry") == "POINT" }, collections, editors).mapNotNull { f ->
        val properties = f["properties"] as JsonObject
        if (MapLabels.PROPERTY !in properties) return@mapNotNull null
        JsonObject(f - "id" + ("properties" to JsonObject(properties.filterKeys { it in NAME_PARTS } + (MapLabels.KIND to JsonPrimitive("point")))))
    }

private val NAME_PARTS = setOf(MapLabels.PROPERTY, MapLabels.ZOOM, LABEL_OFFSET, OPACITY)

/** Two GeoJSON collections as [toGeoJson] writes them, as one. */
internal fun joined(a: String, b: String): String = if (a.length <= EMPTY_JSON.length) b else if (b.length <= EMPTY_JSON.length) a else
    StringBuilder(a.length + b.length).append(a, 0, a.length - END.length).append(',').append(b, EMPTY_JSON.length - END.length, b.length).toString()

private const val END = "]}"
private const val EMPTY_JSON = """{"type":"FeatureCollection","features":[$END"""

/**
 * The pictures of crowded layers' names: given to the map beside those it has ([all]), and taken from it again once there are
 * [most] of them and they are no longer in sight.
 */
internal class CrowdPictures(private val all: StylePictures, private val most: Int = 4_000) {
    private val own = LinkedHashSet<String>()

    /** Gives the map what [draw] says it needs for what is in sight now. */
    fun show(draw: (Pictures) -> Unit) {
        val now = HashSet<String>()
        draw(object : Pictures {
            override fun add(name: String, draw: () -> Bitmap) {
                now += name
                if (all.lend(name, draw)) own += name
            }
        })
        if (own.size <= most) return
        for (name in own.filter { it !in now }) {
            all.takeBack(name)
            own -= name
        }
    }
}

/** Keeps the names and symbols of [crowd] on the map: those in sight, worked out anew each time that is another ([sight]), in the sources of the others' ([MapContents]). */
@Composable
internal fun CrowdNames(mapView: MapView, crowd: Crowded?, sight: InSight?, pictures: StylePictures, density: Float) {
    val own = remember(pictures) { CrowdPictures(pictures) }
    // The phone turned: more is in sight, though the map did not move.
    var size by remember { mutableStateOf(mapView.width to mapView.height) }
    DisposableEffect(mapView) {
        val laid = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> size = v.width to v.height }
        mapView.addOnLayoutChangeListener(laid)
        onDispose { mapView.removeOnLayoutChangeListener(laid) }
    }
    LaunchedEffect(crowd, sight, size) {
        if (crowd == null) return@LaunchedEffect
        val map = mapView.awaitMap()
        val style = map.style ?: return@LaunchedEffect
        val box = viewOf(map, mapView.width, mapView.height)
        val shown = if (box == null) Crowded.Shown(emptyMap(), emptyMap()) else crowd.inSight(InSight(box, map.cameraPosition.zoom))
        pictures.on(style)
        own.show {
            mapPictures(quiet(crowd.layers, shown.named.keys, names = true), shown.named, crowd.editors, it, density)
            mapPictures(quiet(crowd.layers, shown.marked.keys, symbols = true), shown.marked, emptyMap(), it, density)
        }
        val (names, attitudes) = withContext(Dispatchers.Default) {
            val named = shapeLabels(crowd.layers, shown.named, crowd.editors) + pointNames(crowd.layers, shown.named, crowd.editors)
            joined(crowd.names, named.toGeoJson()) to joined(crowd.attitudes, attitudeMarks(crowd.layers, shown.marked).toGeoJson())
        }
        if (mapView.awaitMap().style !== style) return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>(SHAPE_LABELS)?.setGeoJson(names)
        style.getSourceAs<GeoJsonSource>(ATTITUDE_MARKS)?.setGeoJson(attitudes)
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
