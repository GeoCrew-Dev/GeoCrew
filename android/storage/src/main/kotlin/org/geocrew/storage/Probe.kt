package org.geocrew.storage

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.project.KmlLinks
import org.geocrew.nativelib.GeoCrewNative

/** A file the probe could not read: GDAL does not know it, it is broken, or it stopped the reader. */
class ProbeFailed(message: String) : Exception(message)

/**
 * What GDAL makes of a file, read in a process of its own (ADR 0003): a file
 * that makes GDAL crash stops [ProbeService]'s process, not the app's.
 */
object Probe {
    /**
     * The file at [path], summed up (see [summarize]); throws [ProbeFailed]
     * when it cannot be read, or nothing comes in [timeoutMs].
     */
    suspend fun inspect(context: Context, path: String, timeoutMs: Long = 30_000): JsonObject {
        var bound: ServiceConnection? = null
        var watched: Pair<IBinder, IBinder.DeathRecipient>? = null
        try {
            return withTimeout(timeoutMs) {
                suspendCancellableCoroutine { done ->
                    fun fail(message: String) {
                        if (done.isActive) done.resumeWithException(ProbeFailed(message))
                    }
                    val replies = Messenger(
                        Handler(Looper.getMainLooper()) { reply ->
                            val json = reply.data.getString(JSON)
                            val parsed = json?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
                            if (parsed != null) {
                                if (done.isActive) done.resume(parsed)
                            } else {
                                fail(reply.data.getString(ERROR) ?: "no answer")
                            }
                            true
                        },
                    )
                    val connection = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                            // The reader dying while it reads means the file broke it.
                            val death = IBinder.DeathRecipient { fail("the file stopped the reader") }
                            if (runCatching { binder.linkToDeath(death, 0) }.isSuccess) watched = binder to death
                            val ask = Message.obtain(null, PROBE).apply {
                                data = Bundle().apply { putString(PATH, path) }
                                replyTo = replies
                            }
                            runCatching { Messenger(binder).send(ask) }.onFailure { fail("the reader is gone") }
                        }

                        override fun onServiceDisconnected(name: ComponentName) = fail("the file stopped the reader")
                    }
                    bound = connection
                    if (!context.bindService(Intent(context, ProbeService::class.java), connection, Context.BIND_AUTO_CREATE)) fail("no reader")
                }
            }
        } finally {
            watched?.let { (binder, death) -> runCatching { binder.unlinkToDeath(death, 0) } }
            bound?.let { runCatching { context.unbindService(it) } }
        }
    }

    /**
     * What [path] holds, as GDAL reads it, short enough to pass between
     * processes. A raster: {"kind": "raster", "driver", "format", "width",
     * "height", "bands": [{"type", "color"}], "palette", "overviews", "crs"
     * (as crs.describe gives it, or null), "pixel": [x, y] in the CRS's unit,
     * "extent": [west, south, east, north] in WGS84}. Vector data: {"kind":
     * "vector", "driver", "format", "layers": [{"name", "geometry", "features",
     * "crs"}]}. A KMZ is read through the KMLs in it, as this GDAL opens no KMZ:
     * its layers say which one they are from ("kml", its path in the KMZ) and what
     * they are called there ("in_kml"), and it adds "links_on_web" and
     * "links_left_out", the links to other KMLs not followed ([KmzPhotos.Kmls]).
     * A zip's Shapefiles say which folder of it they are in ("folder", as GDAL
     * names it) and what GDAL calls them there ("in_zip", [ZippedShapefiles]).
     * Runs in the probe's process; throws when GDAL cannot read it.
     */
    internal fun summarize(path: String): JsonObject {
        val file = File(path)
        if (KmzPhotos.isKmz(file)) return KmzPhotos.withKmls(file) { _, kmls, _ -> ofKmls(file, kmls) }
        val folders = if (ImportActions.isZip(file)) ZippedShapefiles.folders(file) else emptyList()
        if (folders.isNotEmpty()) return ofFolders(file, folders)
        // One in GBK, which GDAL cannot read, through a copy.
        val scratch = File.createTempFile("geocrew-probe", "").also { it.delete() }
        return try {
            read(ImportActions.gdalPath(XmlText.inUtf8(file, scratch) ?: file))
        } finally {
            scratch.deleteRecursively()
        }
    }

    // The Shapefiles in a zip's folders together, no two called alike.
    private fun ofFolders(file: File, folders: List<ZippedShapefiles.Folder>): JsonObject {
        val parts = folders.map { folder -> folder to read(folder.gdalPath(file)) }
        val layers = parts.map { (folder, read) -> (read["layers"] as? JsonArray).orEmpty().map { it.jsonObject }.map { it to it.text("name").orEmpty() }.map { (layer, own) -> Triple(layer, own, folder.layers[own] ?: own) } }
        val names = KmlLinks.names(parts.zip(layers) { (folder, _), found -> folder.label to found.map { it.third } })
        return buildJsonObject {
            for ((key, value) in parts.first().second) if (key != "layers") put(key, value)
            putJsonArray("layers") {
                parts.forEachIndexed { i, (folder, _) ->
                    layers[i].forEachIndexed { j, (layer, own, _) ->
                        add(JsonObject(layer + mapOf("name" to JsonPrimitive(names[i][j]), "folder" to JsonPrimitive(folder.path), "in_zip" to JsonPrimitive(own))))
                    }
                }
            }
        }
    }

    // The layers of a KMZ's KMLs together. A linked KML GDAL cannot read is left out, as one that is not there.
    private fun ofKmls(file: File, kmls: KmzPhotos.Kmls): JsonObject {
        val main = read(kmls.all.first().file.path)
        val linked = kmls.all.drop(1).map { kml -> kml to runCatching { read(kml.file.path) }.getOrNull() }
        val parts = (listOf(kmls.all.first() to main) + linked).mapNotNull { (kml, read) -> read?.let { r -> kml to (r["layers"] as? JsonArray).orEmpty().map { it.jsonObject } } }
        // A KML alone keeps its layers' names as GDAL gives them; of several, no two may be alike.
        val names = if (parts.size == 1) null else KmlLinks.names(parts.mapIndexed { i, (kml, layers) -> (if (i == 0) file.nameWithoutExtension else File(kml.entry.name).nameWithoutExtension) to layers.map { it.text("name").orEmpty() } })
        return buildJsonObject {
            for ((key, value) in main) if (key != "layers") put(key, value)
            putJsonArray("layers") {
                parts.forEachIndexed { i, (kml, layers) ->
                    layers.forEachIndexed { j, layer ->
                        val own = layer.text("name").orEmpty()
                        add(JsonObject(layer + mapOf("name" to JsonPrimitive(names?.get(i)?.get(j) ?: own), "kml" to JsonPrimitive(kml.entry.name), "in_kml" to JsonPrimitive(own))))
                    }
                }
            }
            put("links_on_web", kmls.onWeb)
            put("links_left_out", kmls.leftOut + linked.count { it.second == null })
        }
    }

    // What GDAL reads at [path], as it is to open it.
    private fun read(path: String): JsonObject {
        val info = Json.parseToJsonElement(GeoCrewNative.run(arrayOf("info", "--format", "json", path))).jsonObject
        val bands = info["bands"] as? JsonArray
        return buildJsonObject {
            put("driver", info.text("driverShortName"))
            put("format", info.text("driverLongName"))
            if (bands != null && bands.isNotEmpty()) {
                put("kind", "raster")
                val size = info["size"] as? JsonArray
                put("width", (size?.getOrNull(0) as? JsonPrimitive)?.longOrNull)
                put("height", (size?.getOrNull(1) as? JsonPrimitive)?.longOrNull)
                putJsonArray("bands") {
                    for (b in bands) addJsonObject {
                        val band = b.jsonObject
                        put("type", band.text("type"))
                        put("color", band.text("colorInterpretation"))
                    }
                }
                val first = bands.first().jsonObject
                put("palette", first["colorTable"] != null || first.text("colorInterpretation") == "Palette")
                put("overviews", (first["overviews"] as? JsonArray)?.size ?: 0)
                put("crs", crsOf((info["coordinateSystem"] as? JsonObject)?.text("wkt")) ?: JsonNull)
                val transform = (info["geoTransform"] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }
                if (transform != null && transform.size == 6 && transform[1] != null && transform[5] != null) {
                    putJsonArray("pixel") { add(transform[1]); add(-transform[5]!!) }
                }
                boundsOf(info["wgs84Extent"])?.let { e -> putJsonArray("extent") { e.forEach { add(it) } } }
            } else {
                put("kind", "vector")
                putJsonArray("layers") {
                    // GeoCrew's own tables in a project's GeoPackage are not data of their own; others' layers so named are. A layer
                    // exported with its photos has the attachments' tables alone, and one with records under it what says whose they are.
                    val all = (info["layers"] as? JsonArray).orEmpty().map { it.jsonObject }
                    fun bare(name: String) = all.any { it.text("name") == name && (it["geometryFields"] as? JsonArray).isNullOrEmpty() }
                    val project = all.any { it.text("name") == "geocrew_project" }
                    val photos = bare(AttachmentTables.TABLE)
                    val layers = all.filterNot { l ->
                        val name = l.text("name").orEmpty()
                        project && name.startsWith("geocrew_") || name.startsWith(Children.PREFIX) && bare(name) || photos && name.startsWith(AttachmentTables.TABLE) && bare(name)
                    }
                    for (layer in layers) addJsonObject {
                        val geometry = (layer["geometryFields"] as? JsonArray)?.firstOrNull() as? JsonObject
                        put("name", layer.text("name"))
                        put("geometry", geometry?.text("type") ?: "None")
                        put("features", (layer["featureCount"] as? JsonPrimitive)?.longOrNull)
                        put("crs", crsOf((geometry?.get("coordinateSystem") as? JsonObject)?.text("wkt")) ?: JsonNull)
                    }
                }
            }
        }
    }

    // A CRS's name and code, as crs.describe gives them; null for none or one PROJ does not know.
    private fun crsOf(wkt: String?): JsonElement? =
        wkt?.takeIf { it.isNotBlank() }?.let { runCatching { Crs.describe(it) }.getOrNull() }

    // The bounding box [west, south, east, north] of a GeoJSON polygon.
    private fun boundsOf(e: JsonElement?): List<Double>? {
        val ring = (((e as? JsonObject)?.get("coordinates") as? JsonArray)?.firstOrNull() as? JsonArray) ?: return null
        val xy = ring.mapNotNull { p -> (p as? JsonArray)?.let { (it.getOrNull(0) as? JsonPrimitive)?.doubleOrNull to (it.getOrNull(1) as? JsonPrimitive)?.doubleOrNull } }
            .filter { it.first != null && it.second != null }
        if (xy.isEmpty()) return null
        return listOf(xy.minOf { it.first!! }, xy.minOf { it.second!! }, xy.maxOf { it.first!! }, xy.maxOf { it.second!! })
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    internal const val PROBE = 1
    internal const val PATH = "path"
    internal const val JSON = "json"
    internal const val ERROR = "error"
}

/**
 * Where [Probe] reads files: a service in a process of its own (":probe"),
 * one file at a time on a thread of its own.
 */
class ProbeService : Service() {
    private val thread = HandlerThread("probe").apply { start() }

    private val messenger = Messenger(
        Handler(thread.looper) { ask ->
            val answer = Bundle()
            try {
                NativeData.setup(applicationContext)
                answer.putString(Probe.JSON, Probe.summarize(ask.data.getString(Probe.PATH).orEmpty()).toString())
            } catch (e: Exception) {
                answer.putString(Probe.ERROR, e.message ?: e.toString())
            }
            runCatching { ask.replyTo?.send(Message.obtain(null, Probe.PROBE).apply { data = answer }) }
            true
        },
    )

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }
}
