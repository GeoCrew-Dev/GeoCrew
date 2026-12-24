package org.geocrew.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.geocrew.core.project.Places
import org.geocrew.core.project.places.Pinyin

/** A place found on the map of [project], marked there until the user takes the mark away: its [name], what [kind] of place it is, and where. */
internal data class FoundPlace(val project: String, val name: String, val kind: String, val longitude: Double, val latitude: Double)

/** The map's search: what was typed stays while its page is closed, to look at the next one found. */
internal class SearchState {
    var open by mutableStateOf(false)
    var text by mutableStateOf("")
    var found by mutableStateOf<FoundPlace?>(null)
}

/** Feature [fid] of [layer]: what it is called, and the field and value [text] is in, when that is not its name. */
internal data class FeatureHit(val layer: String, val fid: Long, val name: String?, val field: String?, val value: String?)

/**
 * The features with [text] in a name or another text of theirs, or whose name
 * is typed so in pinyin: at most [most], those whose name it is or begins so
 * first; and how many there are in all. [layers] as the map has them, the
 * layers' names in their order with [collections] and the field that labels
 * each. Those a filter leaves off the map are found too: they were asked for.
 */
internal fun CoroutineScope.featuresCalled(text: String, layers: List<Pair<String, String?>>, collections: Map<String, JsonObject>, pinyin: Pinyin, most: Int): Pair<List<FeatureHit>, Int> {
    val wanted = text.trim().lowercase()
    if (wanted.isEmpty()) return emptyList<FeatureHit>() to 0
    // Letters alone may be pinyin.
    val typed = wanted.takeIf { t -> t.length > 1 && t.all { it in 'a'..'z' || it in '0'..'9' } }
    val fits = List(3) { ArrayList<FeatureHit>() }
    var count = 0
    for ((layer, label) in layers) {
        val collection = collections[layer] ?: continue
        val named = nameField(collection) ?: label
        for ((i, feature) in allFeatures(collection).withIndex()) {
            if (i % 1000 == 0) ensureActive()
            val properties = feature["properties"] as? JsonObject ?: continue
            val fid = fidOf(feature) ?: continue
            val name = featureName(properties, collection, label)
            val called = name?.lowercase()
            val spelled = if (typed != null && name != null) pinyin.of(name) else emptyList()
            val fit = when {
                called == wanted || wanted in spelled -> 0
                called?.startsWith(wanted) == true || spelled.any { it.startsWith(wanted) } -> 1
                called?.contains(wanted) == true -> 2
                else -> -1
            }
            if (fit >= 0) {
                count++
                if (fits[fit].size < most) fits[fit] += FeatureHit(layer, fid, name, null, null)
                continue
            }
            // The app's own keys begin with a line; numbers are looked for in the attribute table.
            val other = properties.entries.firstOrNull { (key, value) -> key != named && !key.startsWith("_") && (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase()?.contains(wanted) == true } ?: continue
            count++
            if (fits[2].size < most) fits[2] += FeatureHit(layer, fid, name, other.key, (other.value as JsonPrimitive).content)
        }
    }
    return fits.flatten().take(most) to count
}

/** The places in the output of [PlaceActions.FIND]. */
internal fun listedPlaces(output: JsonObject, project: String): List<FoundPlace> = (output["places"] as? JsonArray).orEmpty().mapNotNull { p ->
    val o = p as? JsonObject ?: return@mapNotNull null
    fun number(key: String) = (o[key] as? JsonPrimitive)?.doubleOrNull
    fun said(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    FoundPlace(project, said("name"), said("kind"), number("longitude") ?: return@mapNotNull null, number("latitude") ?: return@mapNotNull null)
}

/** What GeoNames' code [kind] stands for; [kind] itself for what is no such code, null for a code few would know. */
internal fun kindText(kind: String): Pair<Int?, String?> {
    if (!Regex("[A-Z]{1,5}[0-9]?[A-Z]?").matches(kind)) return null to kind.ifEmpty { null }
    val label = when {
        kind.startsWith("PPL") -> R.string.place_kind_settlement
        kind.startsWith("ADM") -> R.string.place_kind_district
        kind in setOf("MT", "MTS", "PK", "PKS", "HLL", "HLLS", "RDGE") -> R.string.place_kind_mountain
        kind.startsWith("STM") -> R.string.place_kind_river
        kind.startsWith("LK") || kind.startsWith("RSV") -> R.string.place_kind_lake
        kind == "PASS" -> R.string.place_kind_pass
        kind.startsWith("VAL") -> R.string.place_kind_valley
        else -> null
    }
    return label to null
}

/** How far [place] is from [near], in metres. */
internal fun away(near: Pair<Double, Double>?, longitude: Double, latitude: Double): Double? = near?.let { (x, y) -> Places.metresBetween(x, y, longitude, latitude) }
