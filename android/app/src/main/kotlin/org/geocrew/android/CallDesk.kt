package org.geocrew.android

import android.location.Location
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.storage.CallActions
import org.geocrew.storage.ChatActions

/**
 * The team's calls for help, roll calls and outings (protocol v1 11.6) as the
 * whole app has them, not one screen: whatever is shown, a call for help is
 * told, and one's own is sent until it has gone. Everything goes through the
 * call actions (ADR 0010). [scope] lives as long as the app.
 */
class CallDesk(private val graph: AppGraph, private val scope: CoroutineScope) {
    /** The calls as call.list gives them for the open team project; null for any other project. */
    var list by mutableStateOf<JsonObject?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    /** What did not work, by its code; said where the user is. */
    var failure by mutableStateOf<String?>(null)

    /** The team's server knows no calls: they reach no one. */
    var oldServer by mutableStateOf(false)
        private set

    /** A call for help of the user's has not gone out yet, whatever project is open, or none. */
    var helpUnsent by mutableStateOf(false)
        private set

    /** Why a call for help of the user's was refused for good: it reaches no one, and is not tried on. */
    var helpFailed by mutableStateOf<String?>(null)
        private set

    // Those that rang since the app started: each once, before the phone has even noted it.
    private val rung = HashSet<String>()

    /** The call that rings now, by id, until the user has done something about it. */
    var ringing by mutableStateOf<String?>(null)

    val calls: List<JsonObject> get() = (list?.get("calls") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val alarms: List<String> get() = (list?.get("alarms") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val canRoll: Boolean get() = list?.text("can_roll") == "true"
    val offline: Boolean get() = list?.text("offline") == "true"

    /** The user's own call for help that is not over. */
    val mine: JsonObject? get() = calls.firstOrNull { it.text("kind") == "help" && it.text("by_me") == "true" && it.text("open") == "true" }

    fun call(id: String?): JsonObject? = calls.firstOrNull { it.text("id") == id }

    /** The next call to ring, if any. */
    fun next(): String? = alarms.firstOrNull { it !in rung }

    fun ring(id: String) {
        rung += id
        ringing = id
    }

    /** No team project is open. */
    fun clear() {
        list = null
        oldServer = false
        ringing = null
    }

    /** Reads the calls, from the server or ([cached]) as this phone has them. False when there is no team to have any. */
    suspend fun load(cached: Boolean = false): Boolean = read(buildJsonObject { if (cached) put("cached", true) })

    /** Takes [message] as the realtime channel brought it. */
    suspend fun heard(message: JsonObject) = read(buildJsonObject { putJsonArray("heard") { add(message) } })

    private suspend fun read(params: JsonObject): Boolean {
        val done = graph.invoke(CallActions.LIST, params)
        val code = (done as? Outcome.Failed)?.code
        val none = code == ChatActions.NO_PROJECT || code == ChatActions.NOT_LINKED
        if (done is Outcome.Done) list = done.output.jsonObject else if (none) list = null
        if ("cached" !in params) oldServer = code == CallActions.OLD_SERVER
        return !none
    }

    private var trying: Job? = null

    /** Sends what waits, again and again until nothing does: a call for help is not given up on. */
    fun keepTrying() {
        if (trying?.isActive == true) return
        trying = scope.launch {
            while (true) {
                val done = graph.invoke(CallActions.FLUSH)
                val out = (done as? Outcome.Done)?.output as? JsonObject
                out?.let {
                    helpUnsent = it.text("help") == "true"
                    helpFailed = it.text("help_failed")
                    // That help is no longer needed, or that the user is coming, did not get through for good: they must know.
                    it.text("refused")?.let { code -> failure = if (code == "forbidden") NOT_YOURS else code }
                }
                load(cached = true)
                val left = out?.text("waiting")?.toIntOrNull() ?: 1
                if (left == 0) break
                delay(TRY_AGAIN_MS)
            }
        }
    }

    // Shown at once, as it waits: how long the server takes to answer, or not to, is no reason to show nothing.
    private fun act(action: String, params: JsonObject, onDone: () -> Unit = {}) = scope.launch {
        busy = true
        val shown = launch {
            delay(SHOW_SOON_MS)
            load(cached = true)
        }
        val done = graph.invoke(action, params)
        shown.cancel()
        load(cached = true)
        busy = false
        if (done is Outcome.Done) {
            onDone()
        } else if (!overtaken(done)) {
            val code = (done as? Outcome.Failed)?.code.orEmpty().ifEmpty { "error" }
            failure = if (action == CallActions.END && code == "forbidden") NOT_YOURS else code
        }
        keepTrying()
    }

    fun help(text: String, at: Location?) = act(CallActions.HELP, buildJsonObject { words(text); place(at) })

    fun roll(text: String, due: Instant, onDone: () -> Unit) = act(CallActions.ROLL, buildJsonObject { words(text); put("due", due.toString()) }, onDone)

    fun outing(text: String, due: Instant, at: Location?, onDone: () -> Unit) = act(CallActions.OUTING, buildJsonObject { put("text", text.trim()); put("due", due.toString()); place(at) }, onDone)

    fun answer(id: String, state: String, at: Location? = null) = act(CallActions.ANSWER, buildJsonObject { put("call", id); put("state", state); place(at) })

    fun end(id: String) = act(CallActions.END, buildJsonObject { put("call", id) })

    /** The user is at [at] now, for those coming to help: the action holds back what is no news. */
    suspend fun move(id: String, at: Location) {
        graph.invoke(CallActions.MOVE, buildJsonObject { put("call", id); place(at) })
        load(cached = true)
    }

    /** The alarm of [id] is on the screen: it rings no second time, and whoever calls for help learns that it was seen. */
    suspend fun told(id: String) {
        graph.invoke(CallActions.TOLD, buildJsonObject { put("call", id) })
        load(cached = true)
    }

    private fun JsonObjectBuilder.words(text: String) {
        if (text.isNotBlank()) put("text", text.trim())
    }

    private fun JsonObjectBuilder.place(at: Location?) {
        at ?: return
        putJsonObject("place") {
            put("lon", at.longitude)
            put("lat", at.latitude)
            if (at.hasAccuracy()) put("accuracy", at.accuracy.toDouble())
            // By the clock since the phone started: GNSS time and the phone's own clock differ when that is wrong.
            put("at", Instant.now().minusMillis(at.ageMs().coerceAtLeast(0)).toString())
        }
    }

    companion object {
        /** The code of ending a call that is another's to end. */
        const val NOT_YOURS = "not_yours"
        private const val TRY_AGAIN_MS = 10_000L
        private const val SHOW_SOON_MS = 400L
    }
}

/** What did not work with calls, in the user's words. */
@Composable
internal fun callFailure(code: String): String = when (code) {
    CallActions.OLD_SERVER -> stringResource(R.string.call_fail_old_server)
    CallActions.IN_THE_WAY -> stringResource(R.string.call_fail_in_the_way)
    "forbidden" -> stringResource(R.string.call_fail_forbidden)
    CallDesk.NOT_YOURS -> stringResource(R.string.call_fail_ended)
    "archived" -> stringResource(R.string.call_fail_archived)
    "invalid" -> stringResource(R.string.call_fail_invalid)
    else -> syncTexts().of(Outcome.Failed(code, code))
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
