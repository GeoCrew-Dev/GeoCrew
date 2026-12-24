package org.geocrew.android

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.ai.Answered
import org.geocrew.core.ai.Conversation
import org.geocrew.core.ai.CutOff
import org.geocrew.core.ai.HttpModelTransport
import org.geocrew.core.ai.LayerTold
import org.geocrew.core.ai.LayersTold
import org.geocrew.core.ai.ModelClient
import org.geocrew.core.ai.ModelConfig
import org.geocrew.core.ai.ModelError
import org.geocrew.core.ai.ModelTransport
import org.geocrew.core.ai.OfflineCommands
import org.geocrew.core.ai.Plan
import org.geocrew.core.ai.Planner
import org.geocrew.core.ai.QuickButton
import org.geocrew.core.ai.Ran
import org.geocrew.core.ai.Step
import org.geocrew.core.ai.Stop
import org.geocrew.core.ai.Stopped
import org.geocrew.core.ai.Turn
import org.geocrew.storage.QuestionAction
import org.geocrew.storage.Workspace

/** Where the words would go, to be agreed to first: the service's [host], and whether it is the team's. */
internal data class WordsGo(val host: String, val viaTeam: Boolean)

/**
 * The conversation with the assistant about the open project (ADR 0011, 0028): what was said, what came of it, and the
 * question on its way. It outlives the page that shows it, so the phone may turn, or turn dark, in the middle of a reply.
 * Each project has its own, kept in the app's own files, not in the project; an online project's is not kept (ADR 0018).
 */
class Assistant(private val app: Application, private val graph: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val files = Dispatchers.IO.limitedParallelism(1)
    private val folder = File(app.noBackupFilesDir, "talks")

    /** The page is open. */
    var open by mutableStateOf(false)
    var turns by mutableStateOf<List<Turn>>(emptyList())
        private set

    /** The feature chosen on the map behind, by its layer and fid. */
    var chosen: Pair<String, Long>? = null

    /** Words for why a step did not go; set by the page. */
    var reason: (Outcome) -> String = { "" }

    /** What is being typed. */
    var draft by mutableStateOf("")

    /** The model's words so far, while it writes. */
    var writing by mutableStateOf<String?>(null)
        private set
    internal var notice by mutableStateOf<WordsGo?>(null)

    /** The leader began to keep what is said here while the page was open (protocol v1 13.3): for how many days, to be told at once. */
    var recordNow by mutableStateOf<Int?>(null)
    internal var team by mutableStateOf<TeamService?>(null)
        private set

    /** Goes up each time an action of the assistant's has run, for the page behind to look again. */
    var ran by mutableIntStateOf(0)
        private set

    val busy: Boolean get() = turns.lastOrNull()?.state.let { it == Turn.State.ASKING || it == Turn.State.RUNNING }

    // The project the conversation is about, by its id, and whether it may be kept on the phone.
    internal var project: String? = null
        private set
    internal var kept = false
        private set
    private var lookup: Deferred<TeamService?>? = null
    private var stopping: Stop? = null

    // Services that refused to send a reply as it is written, or broke off time after time as they do (some never say that
    // it is the end): not tried again until the app starts anew.
    private val wholeOnly = HashSet<String>()
    private val brokeOff = HashMap<String, Int>()

    /** The page opens on the open project: its conversation is read, and its team's model service looked for. */
    suspend fun show() {
        val about = (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject
        val id = (about?.get("id") as? JsonPrimitive)?.contentOrNull
        val name = (about?.get("name") as? JsonPrimitive)?.contentOrNull
        if (id != project) {
            stop()
            project = id
            turns = emptyList()
            draft = ""
            notice = null
            kept = id != null && name != null && !graph.isOnline(name)
            if (id != null && kept) {
                val read = withContext(files) { runCatching { file(id).takeIf { it.isFile }?.readText()?.let(Conversation::read) }.getOrNull() }.orEmpty()
                if (project == id) turns = read + turns
            }
        }
        // In the background, as a server out of reach would keep the offline commands waiting. One that fails is no team
        // service: the user's own model, or the offline commands, still answer.
        lookup = scope.async(Dispatchers.IO) { runCatching { teamService(graph) }.getOrNull() }.also { l -> scope.launch { team = l.await() } }
    }

    private fun file(id: String) = File(folder, id.replace(Regex("[^A-Za-z0-9-]"), "_") + ".json")

    private fun keep() {
        val id = project ?: return
        if (!kept) return
        val now = turns
        scope.launch(files) {
            runCatching {
                if (now.isEmpty()) return@launch file(id).delete().let {}
                folder.mkdirs()
                val part = File(folder, "part").apply { writeText(Conversation.write(now)) }
                if (!part.renameTo(file(id))) part.delete()
            }.onFailure { Log.w("GeoCrew", "conversation not kept", it) }
        }
    }

    /** The conversations of projects that are no longer there ([ids]: those that are) go, a day after they were last added to. */
    suspend fun tidy(ids: suspend () -> Set<String>?) = withContext(files) {
        val old = folder.listFiles().orEmpty().filter { it.lastModified() < System.currentTimeMillis() - 24 * 3_600_000L }
        if (old.isEmpty()) return@withContext
        val there = ids()?.map { file(it).name }?.toSet() ?: return@withContext
        old.filter { it.name !in there }.forEach { it.delete() }
    }

    /** Forgets all that was said about this project. */
    fun clear() {
        stop()
        turns = emptyList()
        keep()
    }

    private fun last(change: (Turn) -> Turn) {
        turns = turns.dropLast(1) + change(turns.last())
    }

    /** Asks what is typed, or [words] a button says, once the user has agreed to where it goes; [where] is what they are looking at. */
    fun ask(where: String, words: String? = null) {
        val said = (words ?: draft).trim()
        if (said.isEmpty() || busy) return
        // A few short commands need no model: no signal, no service, nothing sent (ADR 0011).
        val command = OfflineCommands.match(said, graph.registry.specs())
        scope.launch {
            if (command == null && !agreed()) {
                waiting = words
                return@launch
            }
            if (busy) return@launch
            // Steps that still waited for a yes are not wanted any more.
            if (turns.lastOrNull()?.state == Turn.State.WAITING) last { it.copy(state = Turn.State.DECLINED) }
            if (words == null) draft = ""
            turns = (turns + Turn(said, System.currentTimeMillis())).takeLast(Conversation.MOST_TURNS)
            if (command != null) {
                last { it.copy(state = Turn.State.WAITING, steps = command.steps) }
                keep()
            } else {
                send(where)
            }
        }
    }

    /** Asks the last question again: the connection broke, or the user stopped it. */
    fun again(where: String) {
        if (busy || turns.isEmpty()) return
        scope.launch {
            if (!agreed() || busy) return@launch
            last { Turn(it.said, System.currentTimeMillis()) }
            send(where)
        }
    }

    // Whether there is a model to ask that the user agreed to; if not, the page says or asks what is missing.
    private suspend fun agreed(): Boolean {
        val settings = graph.ai
        val t = lookup?.await()
        if (t == null && settings.config == null) {
            settings.asking = true
            return false
        }
        // Words go to a service only once the user agreed to that one (ADR 0011: data may leave the country),
        // and, through the team, agreed again each time the leader starts keeping them (protocol v1 13.3).
        if (settings.agreedTo { a -> if (t != null) t.agreedBy(a) else a == settings.agreement }) return true
        notice = WordsGo(t?.host ?: settings.host, t != null)
        return false
    }

    /** The user agreed to where their words go: what they typed is asked. */
    fun agree(where: String) {
        val to = notice ?: return
        graph.ai.agree(team?.takeIf { to.viaTeam }?.agreement() ?: graph.ai.agreement)
        notice = null
        val words = waiting
        waiting = null
        if (words != null) ask(where, words) else if (draft.isBlank()) again(where) else ask(where)
    }

    // A button's words that wait for the user to agree to where they go.
    private var waiting: String? = null

    /** What a button pressed on the map says, until the page is open on its project and asks it. */
    var toSay by mutableStateOf<String?>(null)

    /** A button pressed whose steps cannot all be undone: they are shown first. */
    var toConfirm by mutableStateOf<QuickButton?>(null)

    /** A button's steps just done, and what came of them, for the map to say. */
    var played by mutableStateOf<Pair<QuickButton, List<Ran>>?>(null)

    /** A button whose steps are for another project than the open one, for the map to say. */
    var elsewhere by mutableStateOf<QuickButton?>(null)

    // Steps of a button on their way: a second press meanwhile is not a second time.
    private var playing = false

    /** One of the user's own buttons was pressed. */
    fun press(button: QuickButton, reason: (Outcome) -> String?) {
        if (button.said != null) {
            // While something else is being answered it waits in the field, to be sent after.
            if (busy) draft = button.said.orEmpty() else toSay = button.said
            open = true
        } else if (button.project != null && button.project != graph.rules.project?.first) {
            elsewhere = button
        } else if (button.atOnce { id -> graph.registry.specs().firstOrNull { it.id == id }?.risk }) {
            play(button, reason)
        } else {
            toConfirm = button
        }
    }

    /** Does a button's steps, as the user's own doing: they made it, and pressed it. */
    fun play(button: QuickButton, reason: (Outcome) -> String? = { null }) {
        toConfirm = null
        if (playing) return
        playing = true
        scope.launch {
            try {
                played = button to steps(button.steps, Caller.USER, graph.rules.project?.first, reason)
                ran++
            } finally {
                playing = false
            }
        }
    }

    // Each step in order, stopping at the first that does not go, or once another project than [home] is open: what is left
    // was not meant for that one. [onStep] is told what is done so far.
    private suspend fun steps(steps: List<Step>, caller: Caller, home: String?, reason: (Outcome) -> String?, onStep: (List<Ran>) -> Unit = {}): List<Ran> {
        val results = ArrayList<Ran>()
        var here = home
        for (s in steps) {
            if (graph.rules.project?.first != here) {
                results += Ran(false, app.getString(R.string.ai_other_project))
                break
            }
            val o = graph.invokeAs(caller, s.action, s.params)
            results += when (o) {
                is Outcome.Done -> Ran(true, fid = ((o.output as? JsonObject)?.get("fid") as? JsonPrimitive)?.longOrNull)
                else -> Ran(false, reason(o), (o as? Outcome.Failed)?.code)
            }
            onStep(results.toList())
            // A step may open another itself: a new project, and then layers in it.
            if (s.action.startsWith("project.")) here = graph.rules.project?.first
            if (o !is Outcome.Done) break
        }
        return results
    }

    private suspend fun send(where: String) {
        val stop = Stop()
        stopping = stop
        writing = null
        keep()
        val asked = turns.last()
        val about = chosen
        val before = turns.dropLast(1)
        val settings = graph.ai
        val t = team
        val own = settings.config
        val host = settings.host
        var recorded = false
        val found = ArrayList<Answered>()
        var lost = false
        val plan = withContext(Dispatchers.IO) {
            runCatching {
                // The phone would refuse it in words that have the whole key in them.
                if (t == null && own != null && !keySigns(own.apiKey)) throw BadKey()
                val config = (own ?: ModelConfig("", "", "")).let { if (host in wholeOnly) it.copy(stream = false) else it }
                // The team's service through its server, whose model and key the server fills in, and which does not send a
                // reply as it is written (protocol v1 13.2); else the user's own.
                val client = if (t != null) {
                    ModelClient(ModelConfig(TEAM_URL, "", t.model, maxTokens = TEAM_REPLY), ModelTransport { _, _, body ->
                        graph.teamAIPost(t.project, body).also { recorded = recorded || it.kept }.let { it.status to it.body }
                    })
                } else {
                    ModelClient(config, HttpModelTransport(stop = stop))
                }
                // Sums, units and dates are worked out on the phone at once, for the model to go on with.
                val planner = Planner(
                    client,
                    look = { action, params -> runBlocking { lookedUp(graph.invokeAs(Caller.AI, action, params)) } },
                    ask = { action, params ->
                        // Where the phone is takes a while to find out: not with everything else waiting for this action.
                        val here = if (params["near_me"] == JsonPrimitive(true)) runBlocking { currentFix(app) } else null
                        val with = if (here == null) params else JsonObject(params - "near_me" + ("near" to buildJsonArray { add(here.longitude); add(here.latitude) }))
                        when (val o = runBlocking { graph.invokeAs(Caller.AI, action, with) }) {
                            is Outcome.Done -> null.also { found += Answered(action, params, o.output as? JsonObject ?: JsonObject(emptyMap())) }
                            is Outcome.Failed -> if (o.code == QuestionAction.NO_POSITION) null.also { lost = true } else o.message
                            else -> lookedUp(o)
                        }
                    },
                )
                val told = listOf(runBlocking { told(graph, where) }, graph.rules.told()).filter { it.isNotEmpty() }.joinToString("\n\n")
                planner.plan(asked.said, graph.registry.specs(), told, before, stop) { words -> scope.launch { if (stopping === stop && !stop.stopped) writing = words } }.also {
                    if (t == null && config.stream && !client.streams) wholeOnly += host
                    if (t == null) brokeOff -= host
                    // The team's use is counted by its server; the user's own here.
                    if (t == null) withContext(Dispatchers.Main) { settings.recordUse(planner.usage?.let { (p, r) -> p + r } ?: 0) }
                }
            }
        }
        // Stopped meanwhile: the page has gone on, perhaps to another question.
        if (stopping !== stop || stop.stopped) return
        stopping = null
        val words = writing
        writing = null
        val answers = found.distinct()
        fun failed(why: Int) = asked.copy(state = Turn.State.FAILED, text = words, answers = answers, failure = app.getString(why))
        val now = plan.fold(
            onSuccess = { p ->
                when (p) {
                    is Plan.Do -> asked.copy(state = Turn.State.WAITING, text = p.note, steps = p.steps)
                    is Plan.Say -> asked.copy(state = Turn.State.DONE, text = p.text)
                    is Plan.Shown -> asked.copy(state = Turn.State.DONE, text = p.note, failure = if (lost) app.getString(R.string.ai_no_position) else null)
                    is Plan.Cut -> failed(R.string.ai_cut).copy(text = p.text)
                    is Plan.TooLong -> failed(R.string.ai_too_long)
                    is Plan.Unclear -> failed(R.string.ai_unclear)
                }
            },
            onFailure = { e ->
                failed(
                    when {
                        e is Stopped -> return
                        e is BadKey -> R.string.ai_key_signs
                        e is ModelError && e.status == 429 -> if (t != null) R.string.ai_quota_used_up else R.string.ai_too_often
                        e is ModelError && e.status == 409 && t != null -> R.string.ai_team_off
                        e is ModelError && e.status >= 500 -> R.string.ai_service_down
                        e is ModelError -> R.string.ai_refused
                        e is CutOff -> R.string.ai_broke_off.also { if (t == null && (brokeOff.merge(host, 1, Int::plus) ?: 0) >= 2) wholeOnly += host }
                        e is IOException && !words.isNullOrEmpty() -> R.string.ai_broke_off
                        e is IOException -> R.string.ai_offline
                        // Not the network: said plainly. The log has what it was and where, not its words, which may quote what was sent.
                        else -> R.string.ai_unclear.also { Log.w("GeoCrew", "AI request failed: ${e.javaClass.name} at ${e.stackTrace.firstOrNull()}") }
                    },
                )
            },
        ).copy(answers = answers)
        // The plainest things, when the app itself reads the same in the words, are done and then told (ADR 0011).
        val alone = if (now.state == Turn.State.WAITING) withContext(Dispatchers.IO) { runCatching { Alone.of(graph, asked.said, now.steps, about) }.getOrNull() } else null
        if (turns.lastOrNull()?.at != asked.at) return
        if (alone == null) last { now } else {
            last { now.copy(state = Turn.State.WAITING, steps = alone.steps, back = alone.back, alone = true) }
            run(reason)
        }
        keep()
        // Kept by a record this page did not know of: look again, and say so.
        if (t != null && recorded && t.logDays == null) {
            val changed = withContext(Dispatchers.IO) { runCatching { teamService(graph) }.getOrNull() }
            team = changed
            changed?.logDays?.let { days ->
                recordNow = days
                graph.ai.agree(changed.agreement())
            }
        }
    }

    /** Stops the reply on its way; what came of it stays. Steps being done go on: each is whole. */
    fun stop() {
        val s = stopping ?: return
        stopping = null
        // Closing a connection is work for the network, not for the app's main thread.
        scope.launch(Dispatchers.IO) { s.stop() }
        if (turns.lastOrNull()?.state == Turn.State.ASKING) last { it.copy(state = Turn.State.STOPPED, text = writing) }
        writing = null
        keep()
    }

    fun decline() {
        if (turns.lastOrNull()?.state != Turn.State.WAITING) return
        last { it.copy(state = Turn.State.DECLINED) }
        keep()
    }

    /** Each step as the AI's; the reply says what was done. [reason] words a failure. */
    fun run(reason: (Outcome) -> String) {
        if (turns.lastOrNull()?.state != Turn.State.WAITING) return
        val at = turns.last().at
        last { it.copy(state = Turn.State.RUNNING) }
        // Were the app to end now, what was done is not known to be done, nor to be left.
        keep()
        scope.launch {
            val results = steps(turns.last().steps, Caller.AI, project, reason) { sofar ->
                // Kept step by step: were the app to end now, these are known to be done.
                if (turns.lastOrNull()?.at == at) {
                    last { it.copy(ran = sofar) }
                    keep()
                }
            }
            // Another project's page may be open by now.
            if (turns.lastOrNull()?.at == at) {
                last { it.copy(state = Turn.State.DONE, ran = results) }
                keep()
            }
            ran++
        }
    }

    private var undoing = false

    /** Puts back what the last steps did without asking, unless it has been changed since. */
    fun undo() {
        // Pressed twice, the second would find the values put back, and say that somebody had changed them.
        if (undoing) return
        val t = turns.lastOrNull()?.takeIf { it.alone && !it.undone && it.back.isNotEmpty() && it.state == Turn.State.DONE } ?: return
        undoing = true
        scope.launch {
            try {
                val still = withContext(Dispatchers.IO) { Alone.still(graph, t.steps) }
                val results = if (still) steps(t.back, Caller.USER, project, reason) else emptyList()
                if (turns.lastOrNull()?.at != t.at) return@launch
                val wrong = results.firstOrNull { !it.done }
                last { it.copy(undone = still && wrong == null, failure = if (!still) app.getString(R.string.ai_alone_changed) else wrong?.said) }
                keep()
                ran++
            } finally {
                undoing = false
            }
        }
    }

    private companion object {
        // The team's service has no address of the phone's: its server knows it. The client needs one all the same.
        const val TEAM_URL = "https://team.invalid/v1"

        // The server keeps it within what the leader set.
        const val TEAM_REPLY = 4_000
    }
}

// What the model is told of where the user is: the open project and its layers with their fields, no feature read, so
// that it names them as they are; and what they are looking at ([where]).
private suspend fun told(graph: AppGraph, where: String): String {
    fun JsonObject.said(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    val about = (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject
    val layers = (about?.get("layers") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { l ->
        val name = l.said("name") ?: return@mapNotNull null
        val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", name) }) as? Outcome.Done)?.output as? JsonObject
        val fields = (info?.get("fields") as? JsonArray).orEmpty().mapNotNull { f -> (f as? JsonObject)?.let { o -> o.said("name")?.let { n -> listOfNotNull(n, o.said("type")).joinToString(" ") } } }
        LayerTold(name, l.said("geometry"), fields, hidden = l.said("visible") == "false")
    }
    return buildString {
        about?.said("name")?.let { append("Open project: ").append(it).append('\n') }
        append(where).append('\n')
        append(LayersTold.of(layers))
    }
}

// A key with signs that cannot go in a request, such as a Chinese colon copied along with it.
private class BadKey : Exception()

/** Whether [key] has only the signs a key can have: letters, digits and marks as a keyboard without accents types them. */
internal fun keySigns(key: String): Boolean = key.all { it.code in 0x21..0x7e }

// What a sum, a unit or a date came to, as the model reads it.
private fun lookedUp(o: Outcome): String = when (o) {
    is Outcome.Done -> o.output.toString()
    is Outcome.Failed -> "Failed: ${o.message}"
    is Outcome.Invalid -> "Invalid: ${o.reason}"
    else -> "Not done"
}
