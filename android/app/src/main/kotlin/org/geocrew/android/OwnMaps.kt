package org.geocrew.android

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.project.maps.Credit
import org.geocrew.core.project.maps.MapSource
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/**
 * The maps the user added on this phone and the keys they need, in [dir], each
 * in a file of its own: what is shown, logged or handed on is made from the
 * maps, where a key's place is {key}. A key is never read back onto the screen.
 */
class OwnMaps(private val dir: File) {
    /** The maps the user added on this phone, in the order they were added. */
    var list by mutableStateOf(emptyList<MapSource>())
        private set

    private var keys by mutableStateOf(emptyMap<String, List<String>>())

    // Keys typed but not known to be good: they are kept once the map they are for is added.
    private val offered = HashMap<String, List<String>>()

    init {
        val kept = File(dir, KEYS).takeIf { it.isFile }?.let { f -> runCatching { readKeys(f.readText()) }.getOrNull() }.orEmpty()
        val maps = File(dir, MAPS).takeIf { it.isFile }?.let { f -> runCatching { MapSource.list(f.readText()) }.getOrNull() }.orEmpty()
        // An earlier version kept the key in the address: it goes to the others. The keys are written first, so that
        // stopping in between leaves the address whole, to be done over.
        val lifted = maps.map { m -> MapSource.liftKeys(m.url).let { (url, keys) -> m.copy(url = url) to keys } }
        keys = kept + lifted.filter { it.second.isNotEmpty() }.associate { (m, k) -> m.keyName to k }
        list = lifted.map { it.first }
        if (list != maps) runCatching {
            writeKeys()
            writeMaps()
        }
    }

    /** Whether there is a key under [name]. */
    @Synchronized
    fun hasKey(name: String): Boolean = keysOf(name).isNotEmpty()

    /** The keys kept under [name]. */
    @Synchronized
    fun keysOf(name: String): List<String> = keys[name].orEmpty()

    /** The keys to try for [name]: those just typed, else those kept. */
    @Synchronized
    fun toTry(name: String): List<String> = offered[name] ?: keysOf(name)

    /** Has [typed] tried as the keys under [name]; [add] keeps them, [withdraw] forgets them. */
    @Synchronized
    fun offer(name: String, typed: List<String>) {
        offered[name] = typed
    }

    @Synchronized
    fun withdraw(name: String) {
        offered -= name
    }

    /** Keeps the keys offered under [name] in place of those there. */
    @Synchronized
    fun keep(name: String) {
        val typed = offered[name] ?: return
        keys = keys + (name to typed)
        writeKeys()
        offered -= name
    }

    /** Adds [map], keeping the keys offered for it. */
    @Synchronized
    fun add(map: MapSource) {
        keep(map.keyName)
        list = list.filter { it.id != map.id } + map
        writeMaps()
    }

    /** Takes off the map [id], and its key once no other map uses it. */
    @Synchronized
    fun remove(id: String) {
        val gone = list.firstOrNull { it.id == id } ?: return
        list = list - gone
        writeMaps()
        if (list.none { it.keyName == gone.keyName } && gone.keyName in keys) {
            keys = keys - gone.keyName
            writeKeys()
        }
    }

    private fun writeMaps() = write(MAPS, MapSource.text(list))

    private fun writeKeys() = write(KEYS, JsonObject(keys.mapValues { (_, k) -> JsonArray(k.map(::JsonPrimitive)) }).toString())

    // Whole or not at all: one cut short would take every map with it.
    private fun write(name: String, text: String) {
        dir.mkdirs()
        val part = File(dir, "$name.part")
        part.writeText(text)
        if (!part.renameTo(File(dir, name))) throw IOException("cannot write $name")
    }

    companion object {
        private const val MAPS = "maps.json"
        private const val KEYS = "map-keys.json"

        /** The folder for them: the app's own files, out of backups, beside the Tianditu key. */
        fun folder(context: Context) = File(context.noBackupFilesDir, "keys")

        internal fun readKeys(text: String): Map<String, List<String>> = (Json.parseToJsonElement(text) as? JsonObject).orEmpty()
            .mapValues { (_, v) -> (v as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.filterValues { it.isNotEmpty() }
    }
}

/** What is wrong with an address, as a string resource. */
internal fun MapSource.Problem.words(): Int = when (this) {
    MapSource.Problem.NOT_HTTPS -> R.string.own_map_not_https
    MapSource.Problem.OTHER_PLACES -> R.string.own_map_other_places
    MapSource.Problem.NO_PLACES -> R.string.own_map_no_places
    MapSource.Problem.NO_SERVER -> R.string.own_map_no_server
}

/** A map being added, as typed so far. */
internal data class OwnMapForm(val name: String = "", val url: String = "", val maxZoom: String = MapSource.USUAL_ZOOM.toString(), val credit: String = "", val key: String = "") {
    val urlProblem: Int? get() = if (url.isBlank()) null else MapSource.problem(MapSource.tidy(url))
        ?.let { if (it == MapSource.Problem.NO_PLACES && Regex("wmts|wms|capabilities", RegexOption.IGNORE_CASE).containsMatchIn(url)) R.string.own_map_is_service else it.words() } ?: R.string.own_map_other_places.takeIf { MapSource.keyPlaces(MapSource.tidy(url)) > 1 }
    /** Whether the address has a place for a key instead of one: [key] is asked for then. */
    val keyPlace: Boolean get() = MapSource.keyPlaces(MapSource.tidy(url)) == 1
    val zoomWrong: Boolean get() = maxZoom.trim().toIntOrNull() !in MapSource.ZOOMS

    /** The map, [id] its id, and the keys taken out of its address; null while something is missing or wrong. */
    fun map(id: String): Pair<MapSource, List<String>>? {
        if (name.isBlank() || url.isBlank() || credit.isBlank() || urlProblem != null || zoomWrong || (keyPlace && key.isBlank())) return null
        val (address, keys) = MapSource.liftKeys(MapSource.tidy(url))
        return MapSource(id, name.trim(), address, maxZoom.trim().toInt(), listOf(Credit(credit.trim()))) to if (keyPlace) listOf(key.trim()) + keys else keys
    }
}

internal const val OWN_MAP = "own-map"

/**
 * Has the map show [map] as its base, under everything of the project's, [opacity]
 * opaque and [visible] or not; none with null. Its tiles are asked for anew only when it is another map.
 */
internal fun showOwnMap(style: Style, map: MapSource?, keys: List<String>, visible: Boolean, opacity: Float) {
    val id = map?.let { "$OWN_MAP-${it.id}-${keys.hashCode()}" }
    for (layer in style.layers.filter { it.id.startsWith(OWN_MAP) && it.id != id }) style.removeLayer(layer)
    for (source in style.sources.filter { it.id.startsWith(OWN_MAP) && it.id != id }) style.removeSource(source)
    if (map == null || id == null) return
    if (style.getSource(id) == null) {
        // One in another grid, or drawn by the server for a box, has its tiles made by this app.
        val addresses = if (map.made) listOf(MadeTiles.url(map, keys)) else map.tiles(keys)
        val tiles = TileSet("2.2.0", *addresses.toTypedArray()).apply {
            map.bounds?.let { (west, south, east, north) -> setBounds(west.toFloat(), south.toFloat(), east.toFloat(), north.toFloat()) }
            setMinZoom(map.minZoom.toFloat())
            setMaxZoom(map.maxZoom.toFloat())
            if (map.fromSouth) scheme = "tms"
        }
        style.addSource(RasterSource(id, tiles, map.tileSize))
    }
    val properties = arrayOf(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE), PropertyFactory.rasterOpacity(opacity))
    val shown = style.getLayer(id)
    if (shown != null) shown.setProperties(*properties) else style.addLayerAbove(RasterLayer(id, id).withProperties(*properties), "bg")
}

/** Adds a map by its address; [onAdd] gets it once it is whole. */
@Composable
internal fun OwnMapDialog(onDismiss: () -> Unit, onAdd: (MapSource, keys: List<String>) -> Unit) {
    var form by remember { mutableStateOf(OwnMapForm()) }
    val id = remember { UUID.randomUUID().toString() }
    val map = form.map(id)
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.own_map_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(form.name, { form = form.copy(name = it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_map_name)) }, singleLine = true)
                val wrong = form.urlProblem
                OutlinedTextField(
                    form.url, { form = form.copy(url = it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_map_url)) }, isError = wrong != null,
                    supportingText = { Text(stringResource(wrong ?: R.string.own_map_url_hint)) }, maxLines = 4, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                if (form.keyPlace) KeyField(form.key, { form = form.copy(key = it) }, stringResource(R.string.map_key), had = false, wrong = null)
                OutlinedTextField(
                    form.maxZoom, { form = form.copy(maxZoom = it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_map_zoom)) }, isError = form.zoomWrong,
                    supportingText = if (form.zoomWrong) ({ Text(stringResource(R.string.own_map_zoom_range)) }) else null, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    form.credit, { form = form.copy(credit = it) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_map_credit)) },
                    supportingText = { Text(stringResource(R.string.own_map_credit_hint)) }, singleLine = true,
                )
                Text(stringResource(R.string.own_map_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { map?.let { (m, keys) -> onAdd(m, keys) } }, enabled = map != null) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
