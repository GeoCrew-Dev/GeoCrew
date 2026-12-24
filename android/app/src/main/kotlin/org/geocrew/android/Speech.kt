package org.geocrew.android

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.geocrew.core.ai.ModelError
import org.geocrew.core.ai.ModelSet
import org.geocrew.core.ai.Transcriber

/** How much of what the assistant answers is read out. */
enum class Aloud { NOTHING, RESULT, ALL }

/** Who turns speech into words, and how much is read out: kept on this phone. */
class SpeechSettings(app: Application) {
    private val prefs = app.getSharedPreferences("geocrew-speech", Context.MODE_PRIVATE)

    /** The user's own service for speech, by its address, name and key; null for the phone's own recogniser. */
    var service by mutableStateOf(prefs.getString(SERVICE, null)?.let(ModelSet::read)?.firstOrNull())
        private set

    var aloud by mutableStateOf(Aloud.entries.firstOrNull { it.name == prefs.getString(ALOUD, null) } ?: Aloud.NOTHING)
        private set

    /** What is heard, in place of the microphone: for tests, on a phone that has none. */
    var instead: (() -> String)? = null

    /** The page of these settings is open. */
    var asking by mutableStateOf(false)

    fun use(service: ModelSet?) {
        this.service = service
        prefs.edit { if (service == null) remove(SERVICE) else putString(SERVICE, ModelSet.write(listOf(service))) }
    }

    fun read(aloud: Aloud) {
        this.aloud = aloud
        prefs.edit { putString(ALOUD, aloud.name) }
    }

    // Whose service the sound goes to: said, and agreed to, before the first goes there.
    private fun to(stays: Boolean): String = service?.let { "service:" + it.baseUrl } ?: if (stays) "phone-offline" else ONLINE
    var agreed by mutableStateOf(prefs.getStringSet(AGREED, null).orEmpty().toSet())
        private set

    /** Whether it may begin: with the phone's own recogniser, that the sound [stays] on the phone was no yes to its going out. */
    fun ready(stays: Boolean): Boolean = to(stays) in agreed || (service == null && ONLINE in agreed)

    fun agree(stays: Boolean) {
        agreed = agreed + to(stays)
        prefs.edit { putStringSet(AGREED, agreed) }
    }

    private companion object {
        const val SERVICE = "service"
        const val ALOUD = "aloud"
        const val AGREED = "agreed"
        const val ONLINE = "phone-online"
    }
}

/**
 * Speech to words while a button is held (ADR 0011): by the phone's own recogniser, the one that works without a network
 * where it has one, or by the user's own model service. Only [begin] turns the microphone on, and [end] turns it off.
 * Used on the main thread; [close] when the page goes.
 */
internal class Ears(private val context: Context, private val settings: SpeechSettings) {
    enum class Phase { READY, LISTENING, READING }

    var phase by mutableStateOf(Phase.READY)
        private set

    /** The words so far, where the recogniser gives them while it listens. */
    var sofar by mutableStateOf("")
        private set

    /** What was said, or null and why there are no words. */
    var onWords: (words: String?, why: Int?) -> Unit = { _, _ -> }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var recogniser: SpeechRecognizer? = null
    private var recorder: VoiceRecorder? = null
    private var round = 0

    // The recogniser that needs no network knows not every language: then the other, from the next time on.
    private var offline = true

    /** Whether there is anything to listen with. */
    val able: Boolean get() = settings.instead != null || settings.service != null || SpeechRecognizer.isRecognitionAvailable(context) || stays

    /** Whether what is said stays on the phone. */
    val stays: Boolean get() = settings.service == null && offline && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    // What a service is told with the sound.
    private var inChinese = false
    private var likely = emptyList<String>()

    /** Listens, until [end]; [words] that are likely help a service with them, and go there with the sound. */
    fun begin(chinese: Boolean, words: List<String> = emptyList()) {
        if (phase != Phase.READY) return
        round++
        inChinese = chinese
        likely = words
        sofar = ""
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return onWords(null, R.string.speech_no_mic)
        if (settings.instead != null) {
            phase = Phase.LISTENING
            return
        }
        if (settings.service != null) {
            val r = VoiceRecorder(context, MOST_MS).also { recorder = it }
            if (!r.start()) return onWords(null, R.string.chat_mic_failed)
            phase = Phase.LISTENING
            // At its longest the recorder stops by itself, and the page with it: nobody is to speak on to nothing.
            val mine = round
            scope.launch {
                delay(MOST_MS)
                if (mine == round) end()
            }
            return
        }
        if (!able) return onWords(null, R.string.speech_none)
        val r = (if (stays) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)).also { recogniser = it }
        r.setRecognitionListener(Listening(round))
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (chinese) "zh-CN" else "en-US")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // Someone who looks at the rock between two words is not done yet.
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4_000),
        )
        phase = Phase.LISTENING
    }

    /** The button is let go: what was said is read. */
    fun end() {
        if (phase != Phase.LISTENING) return
        phase = Phase.READING
        settings.instead?.let { return done(round, it(), null) }
        val service = settings.service
        if (service == null) {
            recogniser?.stopListening()
            return
        }
        val taken = recorder?.stop()
        recorder = null
        if (taken == null) return done(round, null, R.string.speech_too_short)
        val mine = round
        val (language, words) = (if (inChinese) "zh" else "en") to likely
        scope.launch {
            val (said, why) = withContext(Dispatchers.IO) {
                try {
                    Transcriber(service.baseUrl, service.key, service.model).words(taken.first.readBytes(), "speech.m4a", "audio/mp4", language, words) to null
                } catch (e: ModelError) {
                    null to if (e.status == 429) R.string.ai_too_often else if (e.status >= 500) R.string.ai_service_down else R.string.speech_refused
                } catch (e: IOException) {
                    null to R.string.ai_offline
                } finally {
                    taken.first.delete()
                }
            }
            done(mine, said, why)
        }
    }

    private fun done(of: Int, words: String?, why: Int?) {
        if (of != round || phase == Phase.READY) return
        phase = Phase.READY
        recogniser?.destroy()
        recogniser = null
        val said = words?.trim().orEmpty()
        if (said.isNotEmpty()) onWords(said, null) else onWords(null, why ?: R.string.speech_nothing)
    }

    fun cancel() {
        round++
        recogniser?.destroy()
        recogniser = null
        recorder?.cancel()
        recorder = null
        phase = Phase.READY
    }

    fun close() = cancel()

    private inner class Listening(private val of: Int) : RecognitionListener {
        private fun words(b: Bundle?): String? = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

        override fun onResults(results: Bundle?) = done(of, words(results), null)

        override fun onPartialResults(partialResults: Bundle?) {
            if (of == round) words(partialResults)?.takeIf { it.isNotBlank() }?.let { sofar = it }
        }

        override fun onError(error: Int) {
            if (of != round) return
            // What was heard before it gave up is better than nothing: the user sees it, and hears it, before it counts.
            if (sofar.isNotBlank() && error !in NO_LANGUAGE) return done(of, sofar, null)
            val why = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.speech_nothing
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> R.string.speech_offline
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.speech_no_mic
                in NO_LANGUAGE -> if (stays) R.string.speech_no_language.also { offline = false } else R.string.speech_none
                else -> R.string.speech_failed
            }
            done(of, null, why)
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        private const val MOST_MS = 60_000L
        private val NO_LANGUAGE = setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
    }
}

/** Reads words out with the phone's own voice; quiet on a phone that has none ([silent]). */
internal class Mouth(private val context: Context) {
    private var voice: TextToSpeech? = null
    private var begun = false
    private var waiting: Pair<String, Boolean>? = null

    /** The phone has no voice, or none for the language asked for. */
    var silent by mutableStateOf(false)
        private set

    /** Reads [text] at once, in place of what is being read. */
    fun say(text: String, chinese: Boolean) {
        if (text.isBlank()) return
        val v = voice
        if (v == null) {
            waiting = text to chinese
            voice = TextToSpeech(context.applicationContext) { status ->
                begun = status == TextToSpeech.SUCCESS
                silent = !begun
                waiting?.takeIf { begun }?.let { (t, c) -> say(t, c) }
                waiting = null
            }
            return
        }
        if (!begun) {
            waiting = text to chinese
            return
        }
        silent = v.setLanguage(if (chinese) Locale.SIMPLIFIED_CHINESE else Locale.US) < TextToSpeech.LANG_AVAILABLE
        if (!silent) v.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), TextToSpeech.QUEUE_FLUSH, null, "geocrew")
    }

    fun hush() {
        waiting = null
        voice?.stop()
    }

    fun close() {
        waiting = null
        voice?.shutdown()
        voice = null
        begun = false
    }
}
