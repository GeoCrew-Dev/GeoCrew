package org.geocrew.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.PointNumbers
import org.geocrew.core.project.PositionField
import org.geocrew.core.project.tracks.PhotoInfo
import org.geocrew.core.project.tracks.PhotoPlace
import org.geocrew.core.project.tracks.PhotoTracks
import org.geocrew.core.project.tracks.RecordedTrack
import org.geocrew.core.project.tracks.TrackGpx
import org.geocrew.storage.AttachmentActions

/** Where the times of a track come from: a file kept with a line of the project ([file], as layer.attachments lists it), one just picked, or the one being recorded. */
internal class TrackSource(val id: String, val title: String, val file: JsonObject? = null, val read: List<RecordedTrack>? = null)

/** What becomes of a photo: where it goes, and whether the layer has it already. */
internal class PhotoFate(val photo: PhotoFile, val info: PhotoInfo?, val place: PhotoPlace?, val there: Boolean, val ticked: Boolean) {
    val goes: Boolean get() = ticked && place?.spot != null
}

/**
 * Photos on their way to becoming points of [project]: which, by which tracks
 * those without a position are found, how wrong the camera's clock was, and
 * which layer they go into. It is the app's, not the page's, for a page is made
 * anew when the phone goes dark, and the map shows the points in between.
 */
internal class PhotoPoints(val project: String) {
    var photos by mutableStateOf<List<PhotoFile>>(emptyList())

    /** What each photo says, once read; null for one that cannot be. */
    val read = mutableStateMapOf<String, PhotoInfo?>()

    /** The photos the user left out, or that are in the layer already. */
    var left by mutableStateOf<Set<String>>(emptySet())

    /** The photos the layer has already, by name and size, and those that [left] knows of. */
    var there by mutableStateOf<Set<String>>(emptySet())
    var tracks by mutableStateOf<List<TrackSource>?>(null)
    var using by mutableStateOf<Set<String>>(emptySet())

    /** The tracks in use, once read; empty for one that cannot be, or has no times. */
    val lines = mutableStateMapOf<String, List<RecordedTrack>>()
    var layer by mutableStateOf<String?>(null)

    /** Whether the points are named on from the layer's last, D013 say, or after their photos. */
    var numbered by mutableStateOf(true)

    /** The camera's clock is this much ahead of the right time, or behind. */
    var ahead by mutableStateOf(false)
    var hours by mutableStateOf("")
    var minutes by mutableStateOf("")
    var seconds by mutableStateOf("")

    /** Whether the map shows the points, and not the page. */
    var onMap by mutableStateOf(false)

    /** How many photos are in the project by now, while they are put there. */
    var kept by mutableStateOf<Int?>(null)

    // Those put there already, should it be broken off and begun again.
    private val stored = HashMap<String, JsonObject>()

    /** How many milliseconds the camera's clock is behind; null for what is no time. */
    val behind: Long?
        get() {
            val parts = listOf(hours, minutes, seconds).map { it.trim().ifEmpty { "0" }.toIntOrNull()?.takeIf { n -> n in 0..9999 } ?: return null }
            return (parts[0] * 3600L + parts[1] * 60 + parts[2]) * 1000 * if (ahead) -1 else 1
        }

    fun setBehind(millis: Long) {
        ahead = millis < 0
        val s = abs(millis) / 1000
        hours = "${s / 3600}"
        minutes = "${s / 60 % 60}"
        seconds = "${s % 60}"
    }

    fun line(): PhotoTracks = PhotoTracks(using.flatMap { lines[it].orEmpty() })

    /** When [info] was taken by the right time: the camera's clock is put right for photos without a position of their own, others being a phone's. */
    private fun time(info: PhotoInfo?): Long? = info?.taken?.plus(if (info.placed) 0 else behind ?: 0)

    /** Every photo with what becomes of it, in the order they were taken, as their points are numbered; those that do not say when last, by their names. */
    fun fates(line: PhotoTracks): List<PhotoFate> {
        val shift = behind ?: 0
        return photos.sortedWith(compareBy<PhotoFile, Long?>(nullsLast()) { time(read[it.id]) }.thenBy { it.name }).map { p -> read[p.id].let { info -> PhotoFate(p, info, info?.let { line.place(it, shift) }, p.id in there, p.id !in left) } }
    }

    /** Puts the files of [going] into the open project, each once; what each point then gets, or null when one could not be kept. */
    suspend fun store(context: Context, graph: AppGraph, going: List<PhotoFate>): List<JsonObject>? {
        try {
            return going.mapIndexed { i, fate ->
                kept = i
                val file = stored[fate.photo.id] ?: keep(context, graph, fate.photo)?.also { stored[fate.photo.id] = it } ?: return null
                val note = fate.info?.let { photoNote(it, time(it)) }
                if (note == null) file else JsonObject(file + ("meta" to note))
            }
        } finally {
            kept = null
        }
    }

    private suspend fun keep(context: Context, graph: AppGraph, photo: PhotoFile): JsonObject? {
        val file = photo.file ?: return importAttachment(context, graph, photo.uri)
        val params = buildJsonObject {
            put("path", file.path)
            put("name", photo.name)
        }
        return (graph.invoke(AttachmentActions.IMPORT, params) as? Outcome.Done)?.output?.jsonObject
    }
}

/** The tracks with times the project has: kept with its lines, and [now], the one being recorded. */
internal suspend fun projectTracks(context: Context, graph: AppGraph, now: Track?, nameOf: (layer: String, fid: Long) -> String?): List<TrackSource> {
    val listed = graph.invoke(AttachmentActions.ALL, buildJsonObject { put("type", TrackGpx.TYPE) }) as? Outcome.Done
    val kept = (listed?.output?.jsonObject?.get("attachments") as? JsonArray).orEmpty().map { it.jsonObject }.map { a ->
        fun text(key: String) = (a[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val title = nameOf(text("layer"), (a["fid"] as? JsonPrimitive)?.longOrNull ?: 0) ?: text("name").removeSuffix(".gpx")
        TrackSource(text("id"), title, a)
    }
    return listOfNotNull(now?.let { TrackSource("now", context.getString(R.string.photos_track_now), read = listOf(it.recorded(null))) }) + kept
}

/** Those of [photos] that features of [layer] have attached already: the same name and size. */
internal suspend fun attachedAlready(graph: AppGraph, layer: String, photos: List<PhotoFile>): Set<String> {
    val listed = graph.invoke(AttachmentActions.ALL, buildJsonObject { put("layer", layer) }) as? Outcome.Done
    val had = (listed?.output?.jsonObject?.get("attachments") as? JsonArray).orEmpty().map { it.jsonObject }.map { a -> (a["name"] as? JsonPrimitive)?.contentOrNull to (a["size"] as? JsonPrimitive)?.longOrNull }.toSet()
    return photos.filter { (it.name to it.size) in had }.map { it.id }.toSet()
}

/** The values of the points of [going] in the layer of [collection]: names on from its last or their photos', and how each was found, in the words [how] gives, where it has fields for that ([PositionField]). */
internal fun photoValues(collection: JsonObject?, going: List<PhotoFate>, numbered: Boolean, how: (PhotoPlace.By) -> String): List<JsonObject> {
    val fields = formFields(collection).map { it.field() }
    val name = nameField(collection)?.let { n -> fields.firstOrNull { it.name == n } }
    val position = PositionField.found(fields)
    val names = allFeatures(collection).mapTo(ArrayList<String?>()) { f -> name?.let { ((f["properties"] as? JsonObject)?.get(it.name) as? JsonPrimitive)?.contentOrNull } }
    var last: String? = null
    return going.map { fate ->
        val called = if (numbered) {
            // The first looks through the whole layer, each other only at the one before.
            PointNumbers.next(last?.let(::listOf) ?: names).also { last = it }
        } else {
            fate.photo.name.substringBeforeLast('.').ifEmpty { fate.photo.name }
        }
        val values = LinkedHashMap<String, JsonPrimitive>()
        name?.let { f -> values[f.name] = JsonPrimitive(called) }
        val spot = fate.place?.spot
        spot?.accuracy?.let { off -> position[PositionField.ERROR]?.let { values[it] = JsonPrimitive(Math.round(off * 100) / 100.0) } }
        position[PositionField.SOURCE]?.let { field -> fate.place?.by?.let { values[field] = JsonPrimitive(how(it)) } }
        JsonObject(values.filter { (n, v) -> fields.any { it.name == n && it.accepts(v) } })
    }
}

/** What the first photo's point is named when they are numbered on in the layer of [collection]; null when its points have no names. */
internal fun firstNumber(collection: JsonObject?): String? {
    val name = nameField(collection) ?: return null
    return PointNumbers.next(allFeatures(collection).map { f -> ((f["properties"] as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull })
}

/** The points of [going], for the map to show before they are saved. */
internal fun previewFeatures(going: List<PhotoFate>): List<JsonObject> = going.mapNotNull { it.place?.spot }.map { spot -> previewPoint(spot.longitude, spot.latitude) }

/** The tracks in [source], read from its file; empty when it cannot be read or none has times. [fetch] brings a teammate's file here first, or says why not. */
internal suspend fun readTracks(source: TrackSource, fetch: suspend (JsonObject) -> String?): List<RecordedTrack> {
    val all = source.read ?: run {
        val path = (source.file?.get("path") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
        if (!java.io.File(path).isFile && fetch(source.file) != null) return emptyList()
        withContext(Dispatchers.IO) { runCatching { java.io.File(path).inputStream().use { TrackGpx.read(it) } }.getOrDefault(emptyList()) }
    }
    return all.filter { t -> t.parts.any { p -> p.any { it.time != null } } }
}

/** [millis] on this phone's clock, to the second. */
internal fun photoClock(millis: Long, pattern: String = "MM-dd HH:mm:ss"): String = DateTimeFormatter.ofPattern(pattern, Locale.ROOT).format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
