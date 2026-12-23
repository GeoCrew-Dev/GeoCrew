package org.geocrew.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.UUID

/** Whether the app may record from the microphone, for voice notes and messages. */
fun mayRecord(context: Context): Boolean = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** The longest voice message, as the server takes it (protocol v1 11.3). */
const val MAX_VOICE_MS = 120_000L

/** Shorter than this is a slip of the finger, not a message. */
const val MIN_VOICE_MS = 1_000L

/** What records sound: one recording at a time. */
interface SoundRecorder {
    /** Starts recording; false when the microphone cannot be had. */
    fun start(): Boolean

    /** Ends the recording: the file and how long it is, or null when too short or it failed. */
    fun stop(): Pair<File, Long>?

    /** Throws the recording under way away. */
    fun cancel()
}

/**
 * Records one voice message at a time into the app's cache, as AAC in MP4
 * (audio/mp4), small enough for a weak signal; or something longer ([maxMs]), or finer ([bits] a
 * second of [rate] samples).
 */
class VoiceRecorder(private val context: Context, private val maxMs: Long = MAX_VOICE_MS, private val bits: Int = 32_000, private val rate: Int = 16_000) : SoundRecorder {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var started = 0L

    /** When the recording under way began (elapsed realtime), or null. */
    val since: Long? get() = if (recorder != null) started else null

    override fun start(): Boolean {
        cancel()
        val target = File(context.cacheDir, "voice").apply { mkdirs() }.let { File(it, UUID.randomUUID().toString() + ".m4a") }
        val r = MediaRecorder(context)
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(bits)
            r.setAudioSamplingRate(rate)
            r.setAudioChannels(1)
            r.setMaxDuration(maxMs.toInt())
            r.setOutputFile(target)
            r.prepare()
            r.start()
            recorder = r
            file = target
            started = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            r.release()
            target.delete()
            false
        }
    }

    override fun stop(): Pair<File, Long>? {
        val r = recorder ?: return null
        val f = file ?: return null
        recorder = null
        file = null
        val ms = (SystemClock.elapsedRealtime() - started).coerceAtMost(maxMs)
        // At the cap the recorder has stopped on its own: what it wrote stands.
        val ok = runCatching { r.stop() }.isSuccess || (ms >= maxMs - 1_000 && f.length() > 0)
        r.release()
        if (!ok || ms < MIN_VOICE_MS || !f.exists()) {
            f.delete()
            return null
        }
        return f to ms
    }

    override fun cancel() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        r.release()
        file?.delete()
        file = null
    }
}

/** Plays one voice message at a time; [playing] is the one playing now (its hash), for the screen. */
class VoicePlayer {
    private var player: MediaPlayer? = null
    var playing by mutableStateOf<String?>(null)
        private set

    /** Plays [path] as message file [sha], or stops it when it is the one playing. */
    fun toggle(sha: String, path: String) {
        val again = playing == sha
        stop()
        if (again) return
        val p = MediaPlayer()
        try {
            p.setDataSource(path)
            p.setOnCompletionListener { stop() }
            p.prepare()
            p.start()
            player = p
            playing = sha
        } catch (e: Exception) {
            p.release()
        }
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        playing = null
    }
}
