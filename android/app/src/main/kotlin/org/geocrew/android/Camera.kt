package org.geocrew.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.location.Location
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ZoomState
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A photo just taken: its file in the app's cache, and what [photoMeta] says of it. */
data class Shot(val file: File, val meta: JsonObject)

/** Whether the app may use the camera. */
fun mayUseCamera(context: Context): Boolean = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/**
 * What a photo's attachment keeps besides the file (protocol v1 9.1 "meta"):
 * where the camera looked, in degrees clockwise from true north when the
 * phone's position gives the declination, else from magnetic north; where the
 * phone was, how sure that was and when that position was found ([located]);
 * and when it was taken, in UTC.
 */
fun photoMeta(
    magneticHeading: Float?,
    declination: Float?,
    longitude: Double?,
    latitude: Double?,
    accuracy: Float?,
    taken: Instant,
    located: Instant? = null,
): JsonObject =
    buildJsonObject {
        if (magneticHeading != null) {
            // To a tenth of a degree, in 0 to 360: 359.97 is 0.0, not 360.0.
            fun degrees(d: Float) = (Math.round(((d % 360 + 360) % 360) * 10) % 3600) / 10.0
            if (declination != null) put("azimuth", degrees(magneticHeading + declination)) else put("magneticAzimuth", degrees(magneticHeading))
        }
        if (longitude != null && latitude != null) {
            put("longitude", longitude)
            put("latitude", latitude)
            accuracy?.let { put("accuracy", Math.round(it * 10) / 10.0) }
            located?.let { put("located", it.truncatedTo(ChronoUnit.SECONDS).toString()) }
        }
        put("taken", taken.toString())
    }

/** When the camera's flash fires. */
enum class Flash(val mode: Int, val label: Int, val icon: ImageVector) {
    OFF(ImageCapture.FLASH_MODE_OFF, R.string.camera_flash_off, Icons.Rounded.FlashOff),
    AUTO(ImageCapture.FLASH_MODE_AUTO, R.string.camera_flash_auto, Icons.Rounded.FlashAuto),
    ON(ImageCapture.FLASH_MODE_ON, R.string.camera_flash_on, Icons.Rounded.FlashOn);

    /** What a tap on the button turns it to. */
    val next: Flash get() = entries[(ordinal + 1) % entries.size]
}

/** How far the camera is zoomed in, as shown over the picture: "2.5×"; null when it is not. */
fun zoomText(ratio: Float?): String? {
    if (ratio == null || !ratio.isFinite() || ratio <= 0) return null
    val tenths = Math.round(ratio * 10)
    if (tenths == 10) return null
    return (if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}") + "×"
}

/** The longest video for a feature: five minutes, some 400 MB at most. */
const val MAX_FILM_MS = 300_000L

/**
 * Whether a video that ended with [error] (of [VideoRecordEvent.Finalize])
 * after [ms] is one to keep: ended by the shutter, at its longest, when the
 * phone was full, or as the app left the screen, its file is whole. One of
 * under a second is a slip of the finger.
 */
fun filmKept(error: Int, ms: Long): Boolean = ms >= 1_000 && error in setOf(
    VideoRecordEvent.Finalize.ERROR_NONE, VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED, VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
    VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE, VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
)

/**
 * The app's own camera (ADR 0011, CameraX): the back camera's picture over the
 * whole screen, zoomed with two fingers, a shutter, a close button and, on a
 * camera that has one, the flash: off, by itself in the dark, or on. A photo is written to the app's
 * cache, with the phone's position in its EXIF too, and handed to [onTaken];
 * the heading and position are read while the camera is open, the position
 * falling back to the phone's last one of the past two minutes. With [video]
 * it takes a video instead, from one tap on the shutter to the next, with
 * sound where the app may use the microphone. The caller has the camera
 * permission.
 */
@Composable
fun CameraScreen(video: Boolean = false, onTaken: (Shot) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val heading by rememberHeading(true)
    val position by rememberPhonePosition(mayLocate(context))
    val view = LocalView.current
    var taking by remember { mutableStateOf(false) }
    // The video being taken and how long it is so far.
    var film by remember { mutableStateOf<Recording?>(null) }
    var filmed by remember { mutableLongStateOf(0L) }
    // Closed while a photo was being written: that photo is not wanted.
    var closed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // Whether the camera is on: it takes a second or more on a slow phone, and asked for a photo before that, CameraX throws.
    var ready by remember { mutableStateOf(false) }
    val controller = remember {
        LifecycleCameraController(context).apply {
            if (video) {
                setEnabledUseCases(CameraController.VIDEO_CAPTURE)
                // 720 lines show an outcrop well, and sync over a weak signal; else the nearest the phone has.
                videoCaptureQualitySelector = QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD))
            } else {
                setEnabledUseCases(CameraController.IMAGE_CAPTURE)
                imageCaptureMode = ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            }
            isPinchToZoomEnabled = true
        }
    }
    var flash by rememberSaveable { mutableStateOf(Flash.OFF) }
    var hasFlash by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(flash) { if (!video) controller.imageCaptureFlashMode = flash.mode }
    DisposableEffect(lifecycle) {
        controller.bindToLifecycle(lifecycle)
        // A phone or tablet with only a front camera uses that one.
        controller.initializationFuture.addListener({
            if (!controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) && controller.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                controller.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
            }
        }, context.mainExecutor)
        // Told once a camera is on, the first time and after a change of camera, and at every step of a pinch.
        val zoomed = Observer<ZoomState> {
            ready = true
            zoom = it.zoomRatio
            hasFlash = controller.cameraInfo?.hasFlashUnit() == true
        }
        controller.zoomState.observe(lifecycle, zoomed)
        onDispose {
            controller.zoomState.removeObserver(zoomed)
            closed = true
            film?.stop()
            controller.unbind()
        }
    }

    // Shot soon after the camera opened, before GNSS has given anything: the phone's last position, if recent.
    fun here(): Location? = position ?: lastLocation(context, maxAgeMs = 120_000)

    fun metaAt(at: Location?) = photoMeta(
        magneticHeading = heading,
        declination = at?.let { GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), it.time).declination },
        longitude = at?.longitude,
        latitude = at?.latitude,
        accuracy = at?.takeIf { it.hasAccuracy() }?.accuracy,
        taken = Instant.now().truncatedTo(ChronoUnit.SECONDS),
        located = at?.let { Instant.ofEpochMilli(it.time) },
    )

    fun shoot() {
        if (taking) return
        taking = true
        failed = false
        val at = here()
        val file = cameraFile(context, "IMG", "jpg")
        val metadata = ImageCapture.Metadata().apply { location = at }
        val meta = metaAt(at)
        fun notTaken() {
            taking = false
            failed = true
            file.delete()
        }
        runCatching {
            controller.takePicture(
                ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build(),
                context.mainExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        taking = false
                        if (closed) file.delete() else onTaken(Shot(file, meta))
                    }

                    override fun onError(exception: ImageCaptureException) = notTaken()
                },
            )
        }.onFailure { notTaken() }
    }

    // Without the permission it is not asked for sound.
    @SuppressLint("MissingPermission")
    fun startFilm() {
        if (film != null || taking) return
        failed = false
        filmed = 0
        val at = here()
        val file = cameraFile(context, "VID", "mp4")
        val meta = metaAt(at)
        val output = FileOutputOptions.Builder(file).setDurationLimitMillis(MAX_FILM_MS).setLocation(at).build()
        film = runCatching {
            controller.startRecording(output, if (mayRecord(context)) AudioConfig.create(true) else AudioConfig.AUDIO_DISABLED, context.mainExecutor) { event ->
                filmed = event.recordingStats.recordedDurationNanos / 1_000_000
                if (event is VideoRecordEvent.Finalize) {
                    film = null
                    taking = false
                    val kept = filmKept(event.error, filmed)
                    if (kept && !closed) onTaken(Shot(file, meta)) else file.delete()
                    failed = !kept
                }
            }
        }.getOrElse {
            // The camera is not on yet.
            file.delete()
            failed = true
            null
        }
    }

    fun endFilm() {
        // Written out until the last event comes.
        taking = true
        film?.stop()
    }

    // A phone that dims its screen would end the video.
    DisposableEffect(film != null) {
        val wasOn = view.keepScreenOn
        if (film != null) view.keepScreenOn = true
        onDispose { view.keepScreenOn = wasOn }
    }

    fun close() {
        closed = true
        onDismiss()
    }

    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { PreviewView(it).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    this.controller = controller
                } },
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                IconButton(onClick = ::close, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = Color.White)
                }
                if (video) {
                    // How long it is so far; before it starts, that it will have no sound.
                    val said = if (film != null) clockText(filmed) else stringResource(R.string.film_silent).takeIf { !mayRecord(context) }
                    said?.let {
                        Text(
                            it, color = Color.White,
                            modifier = Modifier.align(Alignment.TopEnd).padding(20.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
                if (hasFlash && !video) {
                    TextButton(onClick = { flash = flash.next }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                        Icon(flash.icon, null, tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(flash.label), color = Color.White)
                    }
                }
                zoomText(zoom)?.let {
                    Text(
                        it,
                        color = Color.White,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 124.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                if (failed) {
                    Text(
                        stringResource(if (video) R.string.film_failed else R.string.camera_failed),
                        color = Color.White,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 20.dp).background(Color.Black.copy(alpha = 0.6f)).padding(8.dp),
                    )
                }
                val shutter = stringResource(if (!video) R.string.attachment_camera else if (film == null) R.string.film_start else R.string.note_stop)
                Box(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp).size(76.dp).clip(CircleShape)
                        .border(4.dp, Color.White, CircleShape).clickable(enabled = ready && !taking) { if (!video) shoot() else if (film == null) startFilm() else endFilm() }
                        .semantics { contentDescription = shutter; role = Role.Button },
                    contentAlignment = Alignment.Center,
                ) {
                    if (taking || !ready) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp))
                    } else if (video) {
                        // As cameras have it: red to begin, a square to stop.
                        Box(if (film == null) Modifier.size(60.dp).clip(CircleShape).background(Color.Red) else Modifier.size(30.dp).background(Color.Red))
                    } else {
                        Box(Modifier.size(60.dp).clip(CircleShape).background(Color.White))
                    }
                }
            }
        }
    }
}

// A file for a new photo or video in the app's cache, named as cameras name them.
private fun cameraFile(context: Context, prefix: String, extension: String): File {
    val folder = File(context.cacheDir, "incoming").apply { mkdirs() }
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
    var file = File(folder, "${prefix}_$stamp.$extension")
    var n = 2
    while (file.exists()) file = File(folder, "${prefix}_${stamp}_${n++}.$extension")
    return file
}
