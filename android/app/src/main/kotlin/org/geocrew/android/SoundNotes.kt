package org.geocrew.android

import android.content.Context
import android.media.MediaPlayer
import android.os.SystemClock
import android.widget.VideoView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The longest voice note on a feature: an hour, some 30 MB. */
const val MAX_NOTE_MS = 3_600_000L

/** A time in a recording as players show it: 0:05, 12:34, 1:02:03. */
fun clockText(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s < 3600) String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60) else String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
}

/**
 * A voice note being taken with [recorder], for the form of a feature: started,
 * ended, listened to, then kept ([take]) or thrown away ([drop]), when no file of
 * it is left. [clock] tells the time in milliseconds.
 */
class NoteTaking(private val recorder: SoundRecorder, private val clock: () -> Long, private val maxMs: Long = MAX_NOTE_MS) {
    /** [BUSY]: the microphone could not be had. [SHORT]: ended too soon to be anything. */
    enum class Phase { READY, RECORDING, DONE, BUSY, SHORT }

    var phase by mutableStateOf(Phase.READY)
        private set

    /** What was recorded and how long it is, once ended. */
    var taken by mutableStateOf<Pair<File, Long>?>(null)
        private set
    private var began = 0L

    /** How long it has recorded so far, or did. */
    val elapsed: Long get() = if (phase == Phase.RECORDING) (clock() - began).coerceIn(0, maxMs) else taken?.second ?: 0L

    /** Starts anew; what was recorded before goes. */
    fun begin() {
        drop()
        phase = if (recorder.start()) Phase.RECORDING else Phase.BUSY
        began = clock()
    }

    fun end() {
        if (phase != Phase.RECORDING) return
        taken = recorder.stop()
        phase = if (taken == null) Phase.SHORT else Phase.DONE
    }

    /** Looked at every so often: at its longest, a note ends by itself. */
    fun tick() {
        if (phase == Phase.RECORDING && elapsed >= maxMs) end()
    }

    /** The file recorded, the caller's from now on; null when there is none. */
    fun take(): File? {
        val file = taken?.first
        taken = null
        phase = Phase.READY
        return file
    }

    fun drop() {
        recorder.cancel()
        taken?.first?.delete()
        taken = null
        phase = Phase.READY
    }
}

/**
 * Records a voice note for a feature: it starts at once, ends with a tap (or
 * when the app leaves the screen, as Android gives it no sound there), and is kept with another, given to
 * [onTaken] as a file in the cache with what goes in the attachment's meta. The
 * caller has the permission for the microphone.
 */
@Composable
internal fun RecordDialog(onTaken: (File, JsonObject) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val prefix = stringResource(R.string.note_name)
    val note = remember { NoteTaking(VoiceRecorder(context, MAX_NOTE_MS, bits = 64_000, rate = 44_100), SystemClock::elapsedRealtime) }
    var began by remember { mutableStateOf(Instant.now()) }
    var shown by remember { mutableLongStateOf(0L) }
    fun begin() {
        began = Instant.now()
        note.begin()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) note.end() }
        lifecycle.addObserver(observer)
        val wasOn = view.keepScreenOn
        view.keepScreenOn = true
        begin()
        onDispose {
            lifecycle.removeObserver(observer)
            view.keepScreenOn = wasOn
            note.drop()
        }
    }
    LaunchedEffect(note.phase) {
        shown = note.elapsed
        while (note.phase == NoteTaking.Phase.RECORDING) {
            delay(200)
            note.tick()
            shown = note.elapsed
        }
    }
    AppDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(if (note.phase == NoteTaking.Phase.RECORDING) R.string.note_recording else R.string.note_title)) },
        text = {
            when (note.phase) {
                NoteTaking.Phase.BUSY -> Text(stringResource(R.string.chat_mic_failed), color = MaterialTheme.colorScheme.error)
                NoteTaking.Phase.SHORT -> Text(stringResource(R.string.note_too_short), color = MaterialTheme.colorScheme.error)
                NoteTaking.Phase.DONE -> note.taken?.let { (file, _) -> SoundBar(file) }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Mic, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(32.dp))
                    Text(clockText(shown), style = MaterialTheme.typography.displaySmall)
                }
            }
        },
        confirmButton = {
            when (note.phase) {
                NoteTaking.Phase.RECORDING, NoteTaking.Phase.READY -> TextButton(onClick = { note.end() }) { Text(stringResource(R.string.note_stop)) }
                NoteTaking.Phase.DONE -> TextButton(onClick = {
                    note.take()?.let { onTaken(named(context, it, prefix), JsonObject(mapOf("taken" to JsonPrimitive(began.truncatedTo(ChronoUnit.SECONDS).toString())))) }
                }) { Text(stringResource(R.string.note_keep)) }
                else -> TextButton(onClick = { begin() }) { Text(stringResource(R.string.note_again)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(if (note.phase == NoteTaking.Phase.DONE) R.string.note_drop else R.string.cancel)) } },
    )
}

// [file] under the name its attachment is to have: when it was recorded, after [prefix].
private fun named(context: Context, file: File, prefix: String): File {
    val folder = File(context.cacheDir, "incoming").apply { mkdirs() }
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
    val to = File(folder, "${prefix}_$stamp.m4a")
    return if (file.renameTo(to)) to else file
}

/** Plays the sound or [video] attachment at [path], called [name]; [onOpenWith] hands it to another app, null where that may not be. */
@Composable
internal fun PlayDialog(path: String, video: Boolean, name: String, onOpenWith: (() -> Unit)?, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = { if (video) VideoPlayer(File(path)) else SoundBar(File(path)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        dismissButton = onOpenWith?.let { open -> { TextButton(onClick = open) { Text(stringResource(R.string.attachment_open_with)) } } },
    )
}

// A button to play and pause [file], and where it is in it, which can be dragged; or that the phone cannot play it.
@Composable
private fun SoundBar(file: File) {
    val player = remember(file) {
        MediaPlayer().let { p ->
            runCatching {
                p.setDataSource(file.path)
                p.prepare()
                p
            }.getOrElse {
                p.release()
                null
            }
        }
    }
    if (player == null) {
        Text(stringResource(R.string.note_unplayable), color = MaterialTheme.colorScheme.error)
        return
    }
    val length = remember(player) { player.duration.toLong().coerceAtLeast(1) }
    var playing by remember(player) { mutableStateOf(false) }
    var at by remember(player) { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        player.setOnCompletionListener {
            playing = false
            at = 0
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && playing) {
                player.pause()
                playing = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    LaunchedEffect(player, playing) {
        while (playing) {
            at = player.currentPosition.toLong()
            delay(200)
        }
    }
    PlayBar(
        playing, at, length,
        onToggle = {
            if (playing) player.pause() else player.start()
            playing = !playing
        },
        onSeek = {
            at = it
            player.seekTo(it.toInt())
        },
    )
}

// The picture of video [file], paused at its start, with the same controls; or that the phone cannot play it.
@Composable
private fun VideoPlayer(file: File) {
    var length by remember(file) { mutableLongStateOf(0L) }
    var playing by remember(file) { mutableStateOf(false) }
    var at by remember(file) { mutableLongStateOf(0L) }
    var failed by remember(file) { mutableStateOf(false) }
    var shape by remember(file) { mutableFloatStateOf(16f / 9) }
    var player by remember(file) { mutableStateOf<VideoView?>(null) }
    if (failed) {
        Text(stringResource(R.string.film_unplayable), color = MaterialTheme.colorScheme.error)
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && playing) {
                player?.pause()
                playing = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playing) {
        while (playing) {
            at = player?.currentPosition?.toLong() ?: at
            delay(200)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        AndroidView(
            factory = { context ->
                VideoView(context).apply {
                    setOnPreparedListener { p ->
                        length = p.duration.toLong().coerceAtLeast(1)
                        if (p.videoWidth > 0 && p.videoHeight > 0) shape = p.videoWidth.toFloat() / p.videoHeight
                        // The first picture shows, not a black square; and after a while away, where it was.
                        seekTo(at.toInt().coerceAtLeast(1))
                    }
                    setOnCompletionListener {
                        playing = false
                        at = 0
                    }
                    setOnErrorListener { _, _, _ ->
                        failed = true
                        true
                    }
                    setVideoPath(file.path)
                    player = this
                }
            },
            onRelease = { it.stopPlayback() },
            // A tall one is kept short enough for the controls to show under it.
            modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(max = 360.dp).aspectRatio(shape, matchHeightConstraintsFirst = shape < 1),
        )
        if (length > 0) {
            PlayBar(
                playing, at, length,
                onToggle = {
                    if (playing) player?.pause() else player?.start()
                    playing = !playing
                },
                onSeek = {
                    at = it
                    player?.seekTo(it.toInt())
                },
            )
        }
    }
}

// The button to play and pause, and where [at] of [length] milliseconds it is, which can be dragged.
@Composable
private fun PlayBar(playing: Boolean, at: Long, length: Long, onToggle: () -> Unit, onSeek: (Long) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(onClick = onToggle) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, stringResource(if (playing) R.string.note_pause else R.string.note_play)) }
            Slider(
                value = at.toFloat().coerceIn(0f, length.toFloat()),
                onValueChange = { onSeek(it.toLong()) },
                valueRange = 0f..length.toFloat(),
                modifier = Modifier.weight(1f).named("${clockText(at)} / ${clockText(length)}"),
            )
        }
        Text("${clockText(at)} / ${clockText(length)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
