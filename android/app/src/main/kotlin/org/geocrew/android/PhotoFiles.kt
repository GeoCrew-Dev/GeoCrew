package org.geocrew.android

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.tracks.PhotoInfo
import org.geocrew.core.project.tracks.PhotoTracks
import org.geocrew.core.project.tracks.TrackGpx

/**
 * A photo the user picked: where it is ([id], an address), its [name] and [size],
 * and the [file] itself where the app may read it. That one is preferred: Android
 * takes the position out of a photo it hands to an app any other way.
 */
internal class PhotoFile(val id: String, val name: String, val size: Long, val file: File?) {
    val uri: Uri get() = Uri.parse(id)
}

/** The photo at [uri], looked up. Blocking. */
internal fun photoFile(context: Context, uri: Uri): PhotoFile {
    val file = fileOf(context, uri)
    var name = file?.name
    var size = file?.length() ?: -1
    if (file == null) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
    }
    return PhotoFile(uri.toString(), name ?: uri.lastPathSegment.orEmpty(), size, file)
}

// The file a picker's address is of, when it is one on this phone and may be read there.
private fun fileOf(context: Context, uri: Uri): File? {
    if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.path?.let(::File)
    if (!Environment.isExternalStorageManager()) return null
    return runCatching {
        when (uri.authority) {
            // "primary:DCIM/Camera/a.jpg", or a card's name in place of primary.
            "com.android.externalstorage.documents" -> documentPath(DocumentsContract.getDocumentId(uri))
            // "image:123": the media store knows the path.
            "com.android.providers.media.documents" -> mediaPath(context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI.buildUpon().appendPath(DocumentsContract.getDocumentId(uri).substringAfter(':')).build())
            MediaStore.AUTHORITY -> mediaPath(context, uri)
            else -> null
        }
    }.getOrNull()?.let(::File)?.takeIf { it.isFile && it.canRead() }
}

/** The path of the document the phone's own files app calls [id]; null for one that is on no storage of the phone. */
@Suppress("DEPRECATION") // with all-files access shared storage is read by path (ADR 0002)
@SuppressLint("SdCardPath")
internal fun documentPath(id: String, shared: String = Environment.getExternalStorageDirectory().path): String? {
    val (volume, path) = id.split(':', limit = 2).takeIf { it.size == 2 } ?: return null
    if (path.split('/').any { it == ".." }) return null
    return when {
        volume == "raw" -> path
        volume == "primary" -> "$shared/$path"
        Regex("[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}").matches(volume) -> "/storage/$volume/$path"
        else -> null
    }
}

@Suppress("DEPRECATION") // the path is what is wanted
private fun mediaPath(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }

/** What [photo] says of itself; null when it is no picture that can be read. Blocking. */
internal fun photoInfo(context: Context, photo: PhotoFile): PhotoInfo? = try {
    if (photo.file != null) photoInfo(photo.file) else context.contentResolver.openFileDescriptor(photo.uri, "r")?.use { info(ExifInterface(it.fileDescriptor)) }
} catch (_: Exception) {
    // Of the many kinds of files a camera or an app may leave, some make ExifInterface throw more than an IOException.
    null
}

internal fun photoInfo(file: File): PhotoInfo = info(ExifInterface(file))

private fun info(exif: ExifInterface): PhotoInfo = PhotoInfo.of(ZoneId.systemDefault()) { exif.getAttribute(it) }

/** A small picture of [photo], turned as it was taken; null when it cannot be read. Blocking. */
internal fun photoThumb(context: Context, photo: PhotoFile, side: Int): Bitmap? = runCatching {
    val source = photo.file?.let(ImageDecoder::createSource) ?: ImageDecoder.createSource(context.contentResolver, photo.uri)
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize((minOf(info.size.width, info.size.height) / side).coerceAtLeast(1))
    }
}.getOrNull()

/** What an attachment made from a photo says of it, as the app's own camera does (ADR 0004); [taken] by the right time. */
internal fun photoNote(info: PhotoInfo, taken: Long?): JsonObject? = buildJsonObject {
    info.azimuth?.let { put("azimuth", it) }
    info.magneticAzimuth?.let { put("magneticAzimuth", it) }
    if (info.placed) {
        put("longitude", info.longitude)
        put("latitude", info.latitude)
        info.accuracy?.let { put("accuracy", it) }
    }
    taken?.let { put("taken", Instant.ofEpochMilli(it).toString()) }
}.takeIf { it.isNotEmpty() }

/**
 * Where photos were taken, as an action, for the AI: it then has them imported
 * (attachment.import) and points added (feature.add.several). Files in the
 * GeoCrew folder ([root]) only, unless the user asks.
 */
class PhotoActions(private val root: () -> File) {
    val actions: List<Action> = listOf(
        object : Action {
            override val spec = ActionSpec(
                LOOK, "Where photos were taken",
                "Says of each photo in [paths] (in the GeoCrew folder) where it was taken, in WGS 84 degrees, by the position in the photo itself (by: photo), or else by the time it was taken from the recorded " +
                    "tracks in [tracks], paths of GPX files with times (by: track), as layer.attachments lists them. [camera_behind] is how many seconds the camera's clock is behind the right time, " +
                    "negative when ahead. One that is nowhere says why: no_position, no_time, outside (taken away seconds after the nearest track ended, before it began when negative), gap (in a pause), or unreadable",
                Json.parseToJsonElement(
                    """{"type": "object", "additionalProperties": false, "required": ["paths"], "properties": {"paths": {"type": "array", "items": {"type": "string"}, "minItems": 1},
                        "tracks": {"type": "array", "items": {"type": "string"}}, "camera_behind": {"type": "integer"}}}""",
                ).jsonObject,
                Risk.VIEW, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement("""{"paths": ["导入/露头.jpg"], "camera_behind": -28800}""").jsonObject),
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                fun files(key: String) = (params[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.map { File(it).takeIf(File::isAbsolute) ?: File(root(), it) }
                val inside = root().canonicalPath + File.separator
                val all = files("paths") + files("tracks")
                if (caller != Caller.USER) all.firstOrNull { !it.canonicalPath.startsWith(inside) }?.let { return ActionResult.Failed("outside", "$it is outside ${root()}") }
                all.firstOrNull { !it.isFile }?.let { return ActionResult.Failed("not_found", "$it is not there") }
                val tracks = try {
                    PhotoTracks(files("tracks").flatMap { f -> f.inputStream().use { TrackGpx.read(it) } })
                } catch (e: java.io.IOException) {
                    return ActionResult.Failed("bad_track", e.message ?: "a track cannot be read")
                }
                val behind = ((params["camera_behind"] as? JsonPrimitive)?.longOrNull ?: 0) * 1000
                return ActionResult.Done(
                    buildJsonObject {
                        putJsonArray("photos") {
                            for (file in files("paths")) addJsonObject {
                                put("path", file.path)
                                val info = runCatching { photoInfo(file) }.getOrNull()
                                val place = info?.let { tracks.place(it, behind) }
                                info?.taken?.let { put("taken", Instant.ofEpochMilli(it + behind).toString()) }
                                place?.spot?.let { s ->
                                    put("longitude", s.longitude)
                                    put("latitude", s.latitude)
                                    s.accuracy?.let { put("accuracy", it) }
                                    put("by", place.by!!.name.lowercase())
                                }
                                if (place?.spot == null) put("why", place?.why?.name?.lowercase() ?: "unreadable")
                                if (place != null && place.away != 0L) put("away", place.away / 1000)
                            }
                        }
                    },
                )
            }
        },
    )

    companion object {
        const val LOOK = "photo.look"
    }
}
