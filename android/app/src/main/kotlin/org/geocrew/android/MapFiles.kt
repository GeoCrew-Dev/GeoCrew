package org.geocrew.android

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.TilePack
import org.geocrew.storage.TilePacks

/** A file (or, in a GeoPackage, a table) of tiles to show under the layers: [path] as [BaseFiles.path] writes it. */
internal data class MapFile(val path: String, val table: String?, val name: String, val bytes: Long)

/** Finds the offline maps on the phone, and makes the user's maps of them. */
interface MapFiles {
    class Found internal constructor(internal val files: List<MapFile>, val more: Boolean)

    /** What is there, blocking. */
    fun found(): Found

    /** The file at [path] as a map; an [IOException] when it is gone, [TilePack.Unusable] when it is no map. */
    suspend fun map(id: String, name: String, path: String, table: String?): MapSource
}

/** Those in the GeoCrew folder [root], rasters read by [probe]. */
class PhoneMaps(private val root: () -> File, private val probe: suspend (File) -> JsonObject) : MapFiles {
    override fun found(): MapFiles.Found {
        val folder = root()
        val out = ArrayList<MapFile>()
        var looked = 0
        var more = false
        // By folder, the files of each by name. A folder with a dot before its name is the phone's or a program's own.
        for (file in folder.walkTopDown().maxDepth(DEEPEST).onEnter { it == folder || !it.name.startsWith(".") }) {
            val kind = file.extension.lowercase()
            if (kind !in KINDS || file.name.startsWith(".") || !file.isFile) continue
            if (out.size >= MOST || ++looked > MOST_LOOKED) {
                more = true
                break
            }
            val path = BaseFiles.path(folder, file)
            if (kind != "gpkg") {
                out += MapFile(path, null, file.nameWithoutExtension, file.length())
                continue
            }
            // A project's own file and its snapshots, and what was exported, hold features: only those with tiles are maps.
            val tables = try {
                TilePacks.tables(file)
            } catch (e: IOException) {
                continue
            }
            for (t in tables.filterNotNull()) out += MapFile(path, t.first, if (tables.size == 1) file.nameWithoutExtension else file.nameWithoutExtension + " " + t.second, file.length())
        }
        return MapFiles.Found(out.sortedBy { it.path }, more)
    }

    override suspend fun map(id: String, name: String, path: String, table: String?): MapSource {
        val file = BaseFiles.at(root(), path)
        if (!file.isFile) throw IOException("${file.name} has gone")
        val at = BaseFiles.path(root(), file)
        if (file.extension.lowercase() in RASTERS) {
            val info = try {
                probe(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw TilePack.Unusable(TilePack.Wrong.DAMAGED, e.message ?: "it cannot be read")
            }
            val extent = (info["extent"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 && it.all(Double::isFinite) }
            if (info["crs"] !is JsonObject || extent == null) throw TilePack.Unusable(TilePack.Wrong.GRID, "it does not say where it is")
            return MapSource(id, name, "", MapSource.USUAL_ZOOM, emptyList(), bounds = extent, file = at, raster = info)
        }
        return TilePacks.open(file, table).use { pack ->
            val a = pack.about
            // Tiles that name none of their layers could not be drawn: nothing would show, and nobody would know why.
            if (a.vector && a.layers.isEmpty()) throw TilePack.Unusable(TilePack.Wrong.KIND, "its vector tiles name no layers")
            MapSource(id, name, "", a.maxZoom.coerceIn(MapSource.ZOOMS), a.credit, minZoom = a.minZoom.coerceAtMost(a.maxZoom), bounds = a.bounds, file = at, table = table)
        }
    }

    private companion object {
        val RASTERS = setOf("tif", "tiff")
        val KINDS = RASTERS + TilePacks.EXTENSIONS
        const val DEEPEST = 8
        const val MOST = 300
        const val MOST_LOOKED = 3_000
    }
}

internal fun listedMapFiles(output: JsonObject): List<MapFile> = (output["files"] as? JsonArray).orEmpty().mapNotNull { f ->
    val o = f as? JsonObject ?: return@mapNotNull null
    fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    MapFile(text("file") ?: return@mapNotNull null, text("table"), text("name").orEmpty(), (o["bytes"] as? JsonPrimitive)?.longOrNull ?: 0)
}

/** Picks one of the offline maps in the GeoCrew folder and names it; [onAdded] gets the map's kind. */
@Composable
internal fun MapFileDialog(graph: AppGraph, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failures = failures()
    val reasons = mapOf(
        MapSourceActions.FILE_DAMAGED to stringResource(R.string.map_file_damaged),
        MapSourceActions.FILE_NO_TILES to stringResource(R.string.map_file_no_tiles),
        MapSourceActions.FILE_KIND to stringResource(R.string.map_file_kind),
        MapSourceActions.FILE_GRID to stringResource(R.string.map_file_grid),
        MapSourceActions.FILE_GONE to stringResource(R.string.map_file_gone),
        MapSourceActions.NOT_KEPT to stringResource(R.string.map_source_not_kept),
    )
    var found by remember { mutableStateOf<List<MapFile>?>(null) }
    var more by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<MapFile?>(null) }
    var name by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun said(outcome: Outcome) = (outcome as? Outcome.Failed)?.code?.let(reasons::get) ?: failures.of(outcome)
    LaunchedEffect(Unit) {
        val listed = graph.invoke(MapSourceActions.FILES)
        val output = (listed as? Outcome.Done)?.output as? JsonObject
        found = output?.let(::listedMapFiles).orEmpty()
        more = (output?.get("more") as? JsonPrimitive)?.booleanOrNull == true
        if (output == null) failure = said(listed)
    }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.map_file_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val files = found
                if (files == null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text(stringResource(R.string.map_file_looking))
                    }
                    return@Column
                }
                if (files.isEmpty() && failure == null) Text(stringResource(R.string.map_file_none, graph.root.path))
                for (file in files) {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            // The name follows the file until the user writes one of their own.
                            if (name.isBlank() || name == picked?.name) name = file.name
                            picked = file
                            failure = null
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioButton(selected = file == picked, onClick = null)
                        Column(Modifier.weight(1f)) {
                            Text(file.name)
                            Text(
                                file.path + " · " + Formatter.formatShortFileSize(context, file.bytes),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (more) Text(stringResource(R.string.map_file_more), style = MaterialTheme.typography.bodySmall)
                if (picked != null) {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_map_name)) }, singleLine = true)
                    Text(stringResource(R.string.map_file_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val file = picked ?: return@TextButton
                    val id = UUID.randomUUID().toString()
                    adding = true
                    scope.launch {
                        try {
                            val added = graph.invoke(MapSourceActions.ADD, buildJsonObject { put("id", id); put("name", name.trim()); put("file", file.path); file.table?.let { put("table", it) } })
                            if (added is Outcome.Done) onAdded(MapSource.PREFIX + id) else failure = said(added)
                        } finally {
                            adding = false
                        }
                    }
                },
                enabled = picked != null && name.isNotBlank() && !adding,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
