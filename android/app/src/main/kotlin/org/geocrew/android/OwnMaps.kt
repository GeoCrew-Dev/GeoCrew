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
import java.net.URI
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/**
 * A map service the user added by its address (ADR 0015): Web Mercator tiles
 * from [url], which has {z}, {x} and {y} (or {-y}, rows counted from the
 * south) where a tile's numbers go, and {s} for servers a, b and c; or, for a
 * WMS server, {bbox-epsg-3857} where its corners do. [credit] is who the map
 * is by, shown on it.
 */
data class OwnMap(val id: String, val name: String, val url: String, val maxZoom: Int, val credit: String) {
    /** What the project's setting for its basemap says when it is this one. */
    val kind: String get() = PREFIX + id

    /** The addresses as MapLibre takes them. */
    fun tiles(): List<String> = url.replace("{-y}", "{y}").let { u -> if ("{s}" in u) listOf("a", "b", "c").map { u.replace("{s}", it) } else listOf(u) }

    /** Whether rows are counted from the south, as TMS services have it. */
    val fromSouth: Boolean get() = "{-y}" in url

    companion object {
        const val PREFIX = "own:"
        val ZOOMS = 1..22
        const val USUAL_ZOOM = 18

        /** [typed] with its places as this app writes them: {z} for ${z} and {Z}, no space round it. */
        fun tidy(typed: String): String = Regex("""\$?\{(-?[A-Za-z]+)\}""").replace(typed.trim()) { "{" + it.groupValues[1].lowercase() + "}" }

        /** What is wrong with the address [url] ([tidy]), as a string resource: one thing at a time; null when it will do. */
        fun problem(url: String): Int? {
            // Android lets no app send what is not encrypted unless it asks to; this one does not.
            if (!url.startsWith("https://", ignoreCase = true)) return R.string.own_map_not_https
            val places = Regex("""\{([^}]*)\}""").findAll(url).map { it.groupValues[1] }.toList()
            if (places.any { it !in PLACES }) return R.string.own_map_other_places
            if (BBOX in places) return if (server(url)) null else R.string.own_map_no_server
            if ("z" !in places || "x" !in places || ("y" !in places && "-y" !in places)) return R.string.own_map_no_places
            return if (server(url)) null else R.string.own_map_no_server
        }

        private fun server(url: String): Boolean = !runCatching { URI(Regex("""\{[^}]*\}""").replace(url, "0")).host }.getOrNull().isNullOrBlank()

        /** Where MapLibre writes a tile's corners in Web Mercator metres, as WMS servers ask for a picture. */
        private const val BBOX = "bbox-epsg-3857"
        private val PLACES = setOf("z", "x", "y", "-y", "s", BBOX)
    }
}

/** The user's own maps, in the app's own files out of backups, as the Tianditu key is: an address may have a key in it. */
object OwnMaps {
    private fun file(context: Context) = File(context.noBackupFilesDir, "keys/maps.json")

    fun read(context: Context): List<OwnMap> = file(context).takeIf { it.isFile }?.let { f -> runCatching { listed(f.readText()) }.getOrNull() }.orEmpty()

    fun write(context: Context, maps: List<OwnMap>) {
        val f = file(context)
        f.parentFile?.mkdirs()
        f.writeText(text(maps))
    }

    internal fun text(maps: List<OwnMap>): String = JsonArray(
        maps.map { m -> buildJsonObject { put("id", m.id); put("name", m.name); put("url", m.url); put("max_zoom", m.maxZoom); put("credit", m.credit) } },
    ).toString()

    /** The maps in [text]; one that is not whole is left out, and the others stay. */
    internal fun listed(text: String): List<OwnMap> = (Json.parseToJsonElement(text) as? JsonArray).orEmpty().mapNotNull { m ->
        val o = m as? JsonObject ?: return@mapNotNull null
        fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        val url = text("url")?.takeIf { OwnMap.problem(it) == null } ?: return@mapNotNull null
        OwnMap(text("id") ?: return@mapNotNull null, text("name").orEmpty(), url, text("max_zoom")?.toIntOrNull()?.takeIf { it in OwnMap.ZOOMS } ?: OwnMap.USUAL_ZOOM, text("credit").orEmpty())
    }
}

/** A map being added, as typed so far. */
internal data class OwnMapForm(val name: String = "", val url: String = "", val maxZoom: String = OwnMap.USUAL_ZOOM.toString(), val credit: String = "") {
    val urlProblem: Int? get() = if (url.isBlank()) null else OwnMap.problem(OwnMap.tidy(url))
    val zoomWrong: Boolean get() = maxZoom.trim().toIntOrNull() !in OwnMap.ZOOMS

    /** The map, [id] its id; null while something is missing or wrong. */
    fun map(id: String): OwnMap? {
        if (name.isBlank() || url.isBlank() || credit.isBlank() || urlProblem != null || zoomWrong) return null
        return OwnMap(id, name.trim(), OwnMap.tidy(url), maxZoom.trim().toInt(), credit.trim())
    }
}

private const val OWN_MAP = "own-map"

/**
 * Has the map show [map] as its base, under everything of the project's, [opacity]
 * opaque and [visible] or not; none with null. Its tiles are asked for anew only when it is another map.
 */
internal fun showOwnMap(style: Style, map: OwnMap?, visible: Boolean, opacity: Float) {
    val id = map?.let { "$OWN_MAP-${it.id}" }
    for (layer in style.layers.filter { it.id.startsWith(OWN_MAP) && it.id != id }) style.removeLayer(layer)
    for (source in style.sources.filter { it.id.startsWith(OWN_MAP) && it.id != id }) style.removeSource(source)
    if (map == null || id == null) return
    if (style.getSource(id) == null) {
        val tiles = TileSet("2.2.0", *map.tiles().toTypedArray()).apply {
            setMaxZoom(map.maxZoom.toFloat())
            if (map.fromSouth) scheme = "tms"
        }
        style.addSource(RasterSource(id, tiles, 256))
    }
    val properties = arrayOf(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE), PropertyFactory.rasterOpacity(opacity))
    val shown = style.getLayer(id)
    if (shown != null) shown.setProperties(*properties) else style.addLayerAbove(RasterLayer(id, id).withProperties(*properties), "bg")
}

/** Adds a map by its address; [onAdd] gets it once it is whole. */
@Composable
internal fun OwnMapDialog(onDismiss: () -> Unit, onAdd: (OwnMap) -> Unit) {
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
        confirmButton = { TextButton(onClick = { map?.let(onAdd) }, enabled = map != null) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
