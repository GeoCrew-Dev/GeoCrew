package org.geocrew.android

import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.edit.toGeoJson
import org.geocrew.core.style.LABEL_TEXT
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.RULE
import org.geocrew.core.style.mapColor
import org.geocrew.core.style.ruleOf

// What the map draws of the project's [layers] (as the layer list gives them), from [collections] (each layer as
// layer.features gives it, by name): worked out here, put in the map's sources by the map screen.

/**
 * What the map screen holds by layer name, equal to nothing but itself: the
 * screen compares what it holds each time it is drawn, and that would go
 * through every vertex of layers that have hundreds of thousands.
 */
internal class Held<V>(private val byName: Map<String, V>) : Map<String, V> by byName

/** [now] to hold in place of [before]: [before] itself when each layer is the very same, so that nothing is drawn again. */
internal fun heldNow(before: Map<String, JsonObject>, now: Map<String, JsonObject>): Map<String, JsonObject> =
    if (before.keys.toList() == now.keys.toList() && now.all { (name, layer) -> before[name] === layer }) before else Held(now)

/** From which map zoom on layer [l] (as the layer list gives it) is drawn, by its style: 0 for always. */
internal fun shownFrom(l: JsonObject): Int = ((l["style"] as? JsonObject)?.get("zoom") as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0

/** [layers] as the map has them at [zoom]: those whose style has them drawn only closer in are hidden, as if switched off. */
internal fun atZoom(layers: List<JsonObject>, zoom: Int): List<JsonObject> =
    layers.map { l -> if (shownFrom(l) > zoom) JsonObject(l + ("visible" to JsonPrimitive(false))) else l }

/** The nearest zoom at or below [zoom] at which what is drawn of [layers] changes: the map is worked out anew only when it is another. */
internal fun lastChange(layers: List<JsonObject>, zoom: Int): Int = layers.map(::shownFrom).filter { it <= zoom }.maxOrNull() ?: 0

/**
 * Every layer's features for the one source of points, lines and areas,
 * each with its layer's colour and an id that names its layer. Bottom of the
 * list first, so the first layer is drawn on top; hidden layers left out.
 * Points are labelled ([mapPictures] makes the label pictures), with who last
 * edited them under the name where [editors] says. Worked out one by one as
 * they are taken: a big layer's all at once would take as much memory again.
 */
internal fun mapFeatures(layers: List<JsonObject>, collections: Map<String, JsonObject>, editors: Map<String, Map<Long, String>>, stack: MapStack = MapStack.EMPTY): Sequence<JsonObject> {
    val drawn = PointPictures.wanted(layers)
    return layers.reversed().asSequence().flatMap { l ->
        if ((l["visible"] as? JsonPrimitive)?.contentOrNull == "false") return@flatMap emptySequence()
        val opacity = (l["opacity"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
        val collection = collections[l.name()] ?: return@flatMap emptySequence()
        val own = collection["features"] as? JsonArray ?: return@flatMap emptySequence()
        val point = (l["geometry"] as? JsonPrimitive)?.contentOrNull == "POINT"
        val look = styleOf(l, layerColor(madeIndex(l)))
        val field = labelField(look, collection)
        // Under its name, who last edited it, while that shows.
        val who = editors[l.name()].orEmpty()
        val labelled = if (point && (field != null || look.labelExpr != null || who.isNotEmpty())) MapLabels.label(own, field, look.labelLook(collection)) { fidOf(it)?.let(who::get) } else own
        // A point with an attitude symbol has no dot under it, and its name clear of it.
        val attitude = if (point && look.attitude) attitudeFields(formFields(collection)) else null
        labelled.asSequence().map { it.jsonObject }.map { f ->
            val mark = attitude?.let { a -> MapLabels.attitudeOf(f["properties"] as? JsonObject, a.dipDirection.name, a.dip.name) }
            tagged(f, mapKey(l), look, opacity, mark?.let { m -> MapLabels.attitudeReach(m.first) }, drawn, stack.band(l.name()))
        }
    }
}

/** The names of lines and areas, as points of their own: in the middle of a line, turned with it; in an area's centre. */
internal fun shapeLabels(layers: List<JsonObject>, collections: Map<String, JsonObject>, editors: Map<String, Map<Long, String>>, stack: MapStack = MapStack.EMPTY): Sequence<JsonObject> = layers.reversed().asSequence().flatMap { l ->
    if ((l["visible"] as? JsonPrimitive)?.contentOrNull == "false") return@flatMap emptySequence()
    if ((l["geometry"] as? JsonPrimitive)?.contentOrNull == "POINT") return@flatMap emptySequence()
    val collection = collections[l.name()] ?: return@flatMap emptySequence()
    val look = styleOf(l, layerColor(madeIndex(l)))
    val field = labelField(look, collection)
    val who = editors[l.name()].orEmpty()
    if (field == null && look.labelExpr == null && who.isEmpty()) return@flatMap emptySequence()
    val opacity = (l["opacity"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
    val features = collection["features"] as? JsonArray ?: return@flatMap emptySequence()
    MapLabels.shapes(features, field, look.labelLook(collection), second = { f -> fidOf(f)?.let(who::get) }) { label ->
        JsonObject(label + ("properties" to JsonObject((label["properties"] as JsonObject) + (OPACITY to JsonPrimitive(opacity)) + bandOf(stack.band(l.name())))))
    }
}

/** The attitude symbols of point layers whose style asks for them. */
internal fun attitudeMarks(layers: List<JsonObject>, collections: Map<String, JsonObject>, stack: MapStack = MapStack.EMPTY): Sequence<JsonObject> = layers.reversed().asSequence().flatMap { l ->
    if ((l["visible"] as? JsonPrimitive)?.contentOrNull == "false") return@flatMap emptySequence()
    if ((l["geometry"] as? JsonPrimitive)?.contentOrNull != "POINT") return@flatMap emptySequence()
    val look = styleOf(l, layerColor(madeIndex(l)))
    if (!look.attitude) return@flatMap emptySequence()
    val collection = collections[l.name()] ?: return@flatMap emptySequence()
    val fields = attitudeFields(formFields(collection)) ?: return@flatMap emptySequence()
    val opacity = (l["opacity"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
    val features = collection["features"] as? JsonArray ?: return@flatMap emptySequence()
    MapLabels.attitudes(features, fields.dipDirection.name, fields.dip.name, { look.colorFor(it["properties"] as? JsonObject, ruleOf(it)).toArgb() }) { mark ->
        JsonObject(mark + ("properties" to JsonObject((mark["properties"] as JsonObject) + (OPACITY to JsonPrimitive(opacity)) + bandOf(stack.band(l.name())))))
    }
}

/**
 * The pictures that what [mapTexts] works out of the same layers names, put
 * in [pictures]: on the main thread and before it, for the map leaves out a
 * label whose picture it has not got.
 */
internal fun mapPictures(layers: List<JsonObject>, collections: Map<String, JsonObject>, editors: Map<String, Map<Long, String>>, pictures: Pictures, density: Float) {
    val drawn = PointPictures.wanted(layers)
    for (l in layers) {
        if ((l["visible"] as? JsonPrimitive)?.contentOrNull == "false") continue
        val collection = collections[l.name()] ?: continue
        val features = collection["features"] as? JsonArray ?: continue
        val look = styleOf(l, layerColor(madeIndex(l)))
        if (drawn) PointPictures.add(look, pictures, density)
        LinePictures.add(l, look, pictures, density)
        PatternPictures.add(l, look, pictures, density)
        MarkPictures.add(l, look, pictures, density)
        val field = labelField(look, collection)
        val who = editors[l.name()].orEmpty()
        if (field != null || look.labelExpr != null || who.isNotEmpty()) MapLabels.pictures(features, field, pictures, density, look.labelLook(collection)) { fidOf(it)?.let(who::get) }
        if (!look.attitude || (l["geometry"] as? JsonPrimitive)?.contentOrNull != "POINT") continue
        val fields = attitudeFields(formFields(collection)) ?: continue
        MapLabels.attitudePictures(features, fields.dipDirection.name, fields.dip.name, pictures, density) { look.colorFor(it["properties"] as? JsonObject, ruleOf(it)).toArgb() }
    }
}

/** What the map's sources hold of the layers, as GeoJSON: the features, the names of lines and areas, the attitude symbols, and the marks and other places of conflicts. */
internal class MapTexts(val features: String, val shapeLabels: String, val attitudes: String, val conflictMarks: String, val conflictPlaces: String)

/**
 * The [MapTexts] of [layers], worked out off the main thread: seconds of work
 * for contours of hundreds of thousands of vertices. Stopped at the next
 * feature once whoever asked for it no longer wants it, a newer change having
 * come: then it gives nothing, so that an old map never covers a new one.
 */
internal suspend fun mapTexts(
    layers: List<JsonObject>,
    collections: Map<String, JsonObject>,
    editors: Map<String, Map<Long, String>>,
    conflicts: Map<String, Map<Long, List<JsonObject>>>,
    stack: MapStack = MapStack.EMPTY,
): MapTexts = withContext(Dispatchers.Default) {
    fun Sequence<JsonObject>.text() = onEach { ensureActive() }.toGeoJson()
    MapTexts(
        mapFeatures(layers, collections, editors, stack).text(),
        shapeLabels(layers, collections, editors, stack).text(),
        attitudeMarks(layers, collections, stack).text(),
        conflictMarks(layers, collections, conflicts).asSequence().text(),
        conflictPlaces(layers, collections, conflicts).asSequence().text(),
    )
}

/** A mark above each feature with a conflict to settle ([conflicts], by layer and fid): over a point, over a line's or an area's label place. */
internal fun conflictMarks(layers: List<JsonObject>, collections: Map<String, JsonObject>, conflicts: Map<String, Map<Long, List<JsonObject>>>): List<JsonObject> = layers.flatMap { l ->
    if ((l["visible"] as? JsonPrimitive)?.contentOrNull == "false") return@flatMap emptyList()
    val fids = conflicts[l.name()]?.keys ?: return@flatMap emptyList()
    val point = (l["geometry"] as? JsonPrimitive)?.contentOrNull == "POINT"
    val size = styleOf(l, layerColor(madeIndex(l))).let { it.size * it.shape.up }
    val opacity = (l["opacity"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
    (collections[l.name()]?.get("features") as? JsonArray).orEmpty().mapNotNull { feature ->
        val f = feature as? JsonObject ?: return@mapNotNull null
        if (fidOf(f) !in fids) return@mapNotNull null
        val geometry = f["geometry"] as? JsonObject ?: return@mapNotNull null
        val at = if (point) coordinatesOf(f) else MapLabels.anchor(geometry)?.first
        at ?: return@mapNotNull null
        buildJsonObject {
            put("type", "Feature")
            putJsonObject("properties") {
                put(MapLabels.PROPERTY, CONFLICT_MARK)
                put(OPACITY, opacity)
                // Clear of the point, or of the label in a line's or an area's middle.
                putJsonArray(MARK_OFFSET) { add(0); add(if (point) -(size + 2) else -12) }
            }
            putJsonObject("geometry") {
                put("type", "Point")
                putJsonArray("coordinates") { add(at.first); add(at.second) }
            }
        }
    }
}

/** The other place of each feature whose geometry is in conflict, and from a point a line to it. */
internal fun conflictPlaces(layers: List<JsonObject>, collections: Map<String, JsonObject>, conflicts: Map<String, Map<Long, List<JsonObject>>>): List<JsonObject> = layers.flatMap { l ->
    if ((l["visible"] as? JsonPrimitive)?.contentOrNull == "false") return@flatMap emptyList()
    val byFid = conflicts[l.name()] ?: return@flatMap emptyList()
    val size = styleOf(l, layerColor(madeIndex(l))).size
    val opacity = (l["opacity"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
    (collections[l.name()]?.get("features") as? JsonArray).orEmpty().flatMap { feature ->
        val f = feature as? JsonObject ?: return@flatMap emptyList()
        val here = coordinatesOf(f)
        fidOf(f)?.let(byFid::get).orEmpty().flatMap { other ->
            val there = coordinatesOf(buildJsonObject { put("geometry", other) })
            listOfNotNull(
                buildJsonObject {
                    put("type", "Feature")
                    putJsonObject("properties") { put(SIZE, size); put(OPACITY, opacity) }
                    put("geometry", other)
                },
                if (here == null || there == null) {
                    null
                } else {
                    buildJsonObject {
                        put("type", "Feature")
                        putJsonObject("properties") { put(OPACITY, opacity) }
                        putJsonObject("geometry") {
                            put("type", "LineString")
                            putJsonArray("coordinates") {
                                addJsonArray { add(here.first); add(here.second) }
                                addJsonArray { add(there.first); add(there.second) }
                            }
                        }
                    }
                },
            )
        }
    }
}

// A feature for the shared source: an id that names its layer, and its layer's colour. A point drawn as an attitude
// symbol reaching [reach] dp right of it has a clear dot, which a tap still finds; so has any other when points are
// [drawn] as pictures ([PointPictures.wanted]), and it names its own.
internal fun tagged(feature: JsonObject, layer: String, style: LayerStyle, opacity: Double, reach: Double? = null, drawn: Boolean = false, band: Int = 0): JsonObject {
    val properties = feature["properties"] as? JsonObject ?: JsonObject(emptyMap())
    val fid = (feature["id"] as? JsonPrimitive)?.contentOrNull
    val rule = ruleOf(feature)
    val look = style.drawnFor(properties, rule)
    val size = look.size
    val picture = if (drawn && reach == null && isPoint(feature)) PointPictures.name(look) else null
    val shown = properties + (FEATURE_COLOR to JsonPrimitive(mapColor(look.color))) + (OPACITY to JsonPrimitive(opacity)) +
        (SIZE to JsonPrimitive(size)) + (WIDTH to JsonPrimitive(look.width)) + (FILL to JsonPrimitive(style.fill)) +
        (DOT_OPACITY to JsonPrimitive(if (reach == null && picture == null) opacity else 0.0)) +
        // The name label starts just right of the point, however big the point is, or of its attitude symbol.
        (LABEL_OFFSET to JsonArray(listOf(JsonPrimitive((if (reach == null) (size * look.shape.right + 2).toDouble() else reach + 3) + style.labelOffset.first), JsonPrimitive(style.labelOffset.second)))) +
        (if (picture == null) emptyMap() else mapOf(PointPictures.PROPERTY to JsonPrimitive(picture))) +
        (if (isPoint(feature)) emptyMap() else LinePictures.name(look, isArea(feature))?.let { mapOf(LinePictures.PROPERTY to JsonPrimitive(it)) } ?: emptyMap()) +
        (if (isArea(feature)) PatternPictures.name(look)?.let { mapOf(PatternPictures.PROPERTY to JsonPrimitive(it)) } ?: emptyMap() else emptyMap()) +
        (if (isPoint(feature) || isArea(feature)) emptyMap() else MarkPictures.name(look)?.let { mapOf(MarkPictures.PROPERTY to JsonPrimitive(it), MarkPictures.WIDTH to JsonPrimitive(MarkPictures.strip(look))) } ?: emptyMap()) +
        (look.stroke?.let { mapOf(STROKE to JsonPrimitive(mapColor(it))) } ?: emptyMap()) + bandOf(band)
    return JsonObject(feature - RULE - LABEL_TEXT + ("id" to JsonPrimitive(mapId(layer, fid.orEmpty()))) + ("properties" to JsonObject(shown)))
}

// What says that a feature is drawn in band [band] ([MapStack]): nothing for the one on top, where all are in most projects.
private fun bandOf(band: Int): Map<String, JsonPrimitive> = if (band == 0) emptyMap() else mapOf(BAND to JsonPrimitive(band))

private fun isPoint(feature: JsonObject): Boolean = typeOf(feature).let { it == "Point" || it == "MultiPoint" }

private fun isArea(feature: JsonObject): Boolean = typeOf(feature).let { it == "Polygon" || it == "MultiPolygon" }

private fun typeOf(feature: JsonObject): String? = ((feature["geometry"] as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull

/**
 * What names layer [l] in its features' ids on the map: its id, not its place
 * in the list, for the map may still show the layers as they were before one
 * was added above the others.
 */
internal fun mapKey(l: JsonObject): String = (l["id"] as? JsonPrimitive)?.contentOrNull ?: l.name().orEmpty()

/** The id on the map of feature [fid] of the layer [mapKey] names. */
internal fun mapId(layer: String, fid: String): String = "$layer/$fid"

/** The layer of [layers] and the fid that [id] ([mapId]) names; null when it is none, or the layer has gone. */
internal fun namedOnMap(id: String, layers: List<JsonObject>): Pair<JsonObject, Long>? {
    val fid = id.substringAfterLast('/', "").toLongOrNull() ?: return null
    val key = id.substringBeforeLast('/')
    return layers.firstOrNull { mapKey(it) == key }?.let { it to fid }
}

// A feature's fid, as layer.features gives it (before it is tagged for the map).
internal fun fidOf(feature: JsonObject): Long? = (feature["id"] as? JsonPrimitive)?.longOrNull

/** How many features the layer of [collection] has: those the map shows, and those its filter leaves out, which are not read. */
internal fun countIn(collection: JsonObject?): Int = featuresIn(collection, "features").size + hiddenIn(collection)

/** Feature [fid] of [collection]; null when it has gone, and when the layer's filter leaves it out ([MapEdits.find] reads that one too). */
internal fun featureOf(collection: JsonObject?, fid: Long): JsonObject? = featuresIn(collection, "features").firstOrNull { fidOf(it) == fid }

/** Whether the layer's filter leaves feature [fid] of [collection], one the layer has, off the map. */
internal fun isFilteredOut(collection: JsonObject?, fid: Long): Boolean = hiddenIn(collection) > 0 && featureOf(collection, fid) == null

/** How many features the filter of the layer of [collection] leaves out. */
internal fun hiddenIn(collection: JsonObject?): Int = (collection?.get("hidden") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0

private fun featuresIn(collection: JsonObject?, key: String) = (collection?.get(key) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun JsonObject.name(): String? = (this["name"] as? JsonPrimitive)?.contentOrNull
