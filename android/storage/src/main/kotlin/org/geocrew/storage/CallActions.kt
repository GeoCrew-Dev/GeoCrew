package org.geocrew.storage

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.sync.CallAnswer
import org.geocrew.core.sync.CallAnswers
import org.geocrew.core.sync.CallClient
import org.geocrew.core.sync.CallKind
import org.geocrew.core.sync.CallPlace
import org.geocrew.core.sync.CallQueue
import org.geocrew.core.sync.CallSend
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MAX_TASK_TEXT
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.TeamCall
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted

/**
 * Calls for help, roll calls and outings of the open team project (protocol
 * v1 11.6). What the user does is kept on the phone first and sent after, so
 * that a call for help without signal, or cut short by the phone going off,
 * still goes: [FLUSH] sends what waits, of every project, open or not. What
 * the team said is kept too, to find the way to someone without signal.
 */
class CallActions(
    private val workspace: Workspace,
    private val accountsDir: File,
    private val lock: Aside = Aside.DIRECT,
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)
    private val kept = TeamFile(workspace, accounts, accountsDir, ".calls.json", "calls.json")

    // The projects whose waiting calls are being sent: one pass over them at a time.
    private val flushing = ConcurrentHashMap.newKeySet<String>()

    val actions: List<Action> = listOf(
        CallAction(
            LIST, "Calls", "The open team project's calls for help, roll calls and people out on their own: what is open and what ended within a day, what matters most first; who answered (seen, coming, cannot, here), " +
                "whom a roll call still waits for, who is late back. unsent: it waits on this phone for signal. Asks the server; without signal, what this phone knows, and offline. [cached] does not ask",
            Risk.VIEW, LIST_PARAMS,
        ) { p, c ->
            var offline = false
            val heard = (p["heard"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            if (heard != null) {
                // The channel gives each as this member sees it: no need to ask again.
                putBook(c, book(c).filter { m -> heard.none { it.text("id") == m.text("id") } } + heard.filter { TeamCall.of(it) != null })
            } else if (!p.flag("cached")) {
                try {
                    val list = c.calls.list(c.account.workspace, c.account.token)
                    stillHere(c)
                    putBook(c, list)
                    // What was told of calls long over is not kept for ever.
                    val out = outbox(c.project)
                    val told = list.mapNotNull(TeamCall::of).map(TeamCall::alarmOf).filter { it in out.told }.toSet()
                    if (told != out.told) putOutbox(c.project, out.copy(told = told))
                } catch (e: IOException) {
                    offline = true
                }
            }
            ActionResult.Done(listJson(c, offline))
        },
        CallAction(
            HELP, "Call for help", "Calls the whole team for help, with where the user is ([place], WGS84) and a few words. Without signal it waits on the phone and is tried again until it goes (unsent)",
            Risk.SEND, START_PARAMS,
        ) { p, c -> start(c, p, CallKind.HELP) },
        CallAction(
            ROLL, "Call the roll", "Asks everyone in the team to say they are here by [due] (ISO 8601). Needs start_rollcall and signal", Risk.SEND, DUE_PARAMS,
        ) { p, c -> start(c, p, CallKind.ROLL) },
        CallAction(
            OUTING, "Report going out", "Tells the team where the user goes ([text]) and when they will be back ([due], ISO 8601): past that without call.end, the server tells everyone", Risk.SEND, OUTING_PARAMS,
        ) { p, c -> start(c, p, CallKind.OUTING) },
        CallAction(
            MOVE, "Say where I am", "Tells those coming where the user is now, for their own open call for help. Kept back when it is no news", Risk.SEND, MOVE_PARAMS,
        ) { p, c ->
            val call = known(c, p.text("call"))
            val place = placeOf(p["place"] as? JsonObject)
            if (call != null && place != null && call.by == c.account.member && call.open && call.kind == CallKind.HELP && place.worthTelling(call.place)) {
                putQueue(c.project, queue(c.project).move(call.id, place, Instant.now()))
                flush(c.project)
            }
            ActionResult.Done()
        },
        CallAction(
            ANSWER, "Answer a call", "Answers [call]: to a call for help seen, coming or cannot; to a roll call here, with [place] if the user wants to say where. Waits on the phone without signal", Risk.SEND, ANSWER_PARAMS,
        ) { p, c ->
            val call = known(c, p.text("call")) ?: return@CallAction ActionResult.Failed(NOT_FOUND, "no such call")
            putQueue(c.project, queue(c.project).answer(CallSend(call.id, CallSend.Op.ANSWER, Instant.now(), text = p.text("text").orEmpty().trim(), state = p.text("state").orEmpty(), place = placeOf(p["place"] as? JsonObject))))
            done(c, call.id)
        },
        CallAction(
            END, "End a call", "Ends [call]: help is no longer needed, the roll call is over, or the one who went out is back. Whoever made it, or the leader. One that has not gone yet is dropped", Risk.SEND, CALL_PARAMS,
        ) { p, c ->
            val call = known(c, p.text("call")) ?: return@CallAction ActionResult.Failed(NOT_FOUND, "no such call")
            putQueue(c.project, queue(c.project).end(call.id, Instant.now()))
            done(c, call.id)
        },
        CallAction(TOLD, "Alarm shown", "The user was shown the alarm of [call]: it does not sound again. For help, whoever calls sees that it was seen", Risk.VIEW, CALL_PARAMS) { p, c ->
            val call = known(c, p.text("call")) ?: return@CallAction ActionResult.Done()
            val out = outbox(c.project)
            val seen = call.kind == CallKind.HELP && call.by != c.account.member && call.open && call.answerOf(c.account.member) == null
            putOutbox(c.project, out.copy(
                told = out.told + TeamCall.alarmOf(call),
                queue = if (seen) out.queue.answer(CallSend(call.id, CallSend.Op.ANSWER, Instant.now(), state = CallAnswers.SEEN)) else out.queue,
            ))
            if (seen) flush(c.project)
            ActionResult.Done()
        },
        object : Action {
            override val spec = ActionSpec(
                FLUSH, "Send waiting calls", "Sends the user's calls and answers that waited on this phone for signal, of every team project; waiting: how many still wait, help: whether one of them calls for help",
                NONE, Risk.SEND, Stability.PREVIEW,
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                val projects = accountsDir.listFiles().orEmpty().filter { it.name.endsWith(QUEUE) }.mapNotNull { read(it)?.text("project") }
                projects.forEach { if (queue(it).next != null) flush(it) }
                val left = projects.flatMap { queue(it).items }.filter { it.failed == null }
                return ActionResult.Done(buildJsonObject { put("waiting", left.size); put("help", left.any { it.kind == CallKind.HELP }) })
            }
        },
    )

    private class Context(val project: String, val folder: File, val online: Boolean, val account: SyncAccount, val calls: CallClient)

    // Makes a call: kept first, then sent if there is signal. What the server refuses at once is said, not kept, but for a call for help, which stays and says so.
    private fun start(c: Context, p: JsonObject, kind: CallKind): ActionResult {
        val s = CallSend(UUID.randomUUID().toString(), CallSend.Op.START, Instant.now(), kind, p.text("text").orEmpty().trim(), p.time("due"), place = placeOf(p["place"] as? JsonObject))
        putQueue(c.project, queue(c.project).start(s))
        flush(c.project)
        val left = queue(c.project).of(s.call, CallSend.Op.START)
        val failed = left?.failed
        if (failed != null && kind != CallKind.HELP) {
            putQueue(c.project, CallQueue(queue(c.project).items.filterNot { it.call == s.call }))
            return ActionResult.Failed(if (failed == NO_CALLS) OLD_SERVER else failed, "the server refused")
        }
        return ActionResult.Done(buildJsonObject { put("call", s.call); put("unsent", left != null); failed?.let { put("failed", it) } })
    }

    private fun done(c: Context, call: String): ActionResult {
        val refused = flush(c.project)[call]
        if (refused != null) return ActionResult.Failed(refused, "the server refused")
        return ActionResult.Done(buildJsonObject { put("unsent", queue(c.project).items.any { it.call == call }) })
    }

    /**
     * Sends what waits of [project], in order, stopping where signal fails.
     * What was refused, by call. While one waits on the server the user may do
     * more, or leave the team: so what waits is read again each time.
     */
    private fun flush(project: String): Map<String, String> {
        val refused = LinkedHashMap<String, String>()
        if (!flushing.add(project)) return refused
        try {
            while (true) {
                val account = accounts.of(project) ?: break
                val s = queue(project).next ?: break
                val client = CallClient(AsideTransport(transport(account.server, account.pin), lock))
                // Marked before it goes: once out, the team may have it whatever comes back.
                if (s.op == CallSend.Op.START && !s.tried) putQueue(project, queue(project).trying(s))
                try {
                    val message = client.send(account.workspace, account.token, s)
                    if (accounts.of(project)?.token != account.token) break
                    putQueue(project, queue(project).sent(s))
                    open(project)?.let { c -> putBook(c, book(c).filter { it.text("id") != s.call } + message) }
                } catch (e: IOException) {
                    break
                } catch (e: ServerError) {
                    if (accounts.of(project)?.token != account.token) break
                    // The server's own trouble, or the phone's sign-in's: it goes another time.
                    if (e.status >= 500 || e.status == 429 || e.status == 401) break
                    // One tried without an answer, and ended since, never arrived: it is over all the same.
                    val nothing = s.op == CallSend.Op.END && e.code == NOT_FOUND
                    if (!nothing) refused[s.call] = e.code
                    putQueue(project, queue(project).refused(s, e.code))
                }
            }
        } finally {
            flushing.remove(project)
        }
        return refused
    }

    // The context of [project] while it is the open one; null otherwise: then only what waits is kept of it.
    private fun open(project: String): Context? {
        val now = workspace.current?.takeIf { it.id == project } ?: return null
        val account = accounts.of(project) ?: return null
        return Context(project, now.folder, workspace.isOnline(now.name), account, CallClient(AsideTransport(transport(account.server, account.pin), lock)))
    }

    private fun stillHere(c: Context) {
        if (accounts.of(c.project)?.token != c.account.token || workspace.current?.id != c.project) throw Gone()
    }

    private class Gone : RuntimeException()

    // ---- what the phone keeps ----

    /** What waits to go, and the alarms the user was shown. */
    private data class Outbox(val queue: CallQueue, val told: Set<String>)

    private fun book(c: Context): List<JsonObject> = (kept.read(c.project, c.folder, c.online)?.get("calls") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    private fun putBook(c: Context, calls: List<JsonObject>) = kept.write(c.project, c.folder, c.online, buildJsonObject { put("calls", JsonArray(calls)) })

    private fun queueFile(project: String) = File(accountsDir, kept.safe(project) + QUEUE)

    private fun read(f: File): JsonObject? = kept.read(f)

    private fun outbox(project: String): Outbox {
        val o = read(queueFile(project))
        return Outbox(CallQueue.of(o?.get("queue") as? JsonArray), (o?.get("told") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet())
    }

    private fun putOutbox(project: String, out: Outbox) = kept.write(queueFile(project), buildJsonObject {
        put("project", project)
        put("queue", out.queue.json())
        putJsonArray("told") { out.told.forEach { add(JsonPrimitive(it)) } }
    })

    private fun queue(project: String) = outbox(project).queue

    private fun putQueue(project: String, queue: CallQueue) = putOutbox(project, outbox(project).copy(queue = queue))

    /** Everything of [project]'s calls on this phone deleted: for a team the phone is no longer in. */
    fun forget(project: String) {
        kept.delete(project)
        queueFile(project).delete()
    }

    /** Online [project] is closed: what the team said goes; what is still to send stays. */
    fun putAway(project: String) = kept.putAway(project)

    // ---- what the screens and the assistant are told ----

    // Call [id] with what waits of the user's own put over it, as they made it.
    private fun known(c: Context, id: String?): TeamCall? = calls(c).firstOrNull { it.id == id }

    private fun calls(c: Context): List<TeamCall> {
        val queue = queue(c.project)
        val me = c.account.member
        val there = book(c).mapNotNull(TeamCall::of)
        val mine = queue.items.filter { s -> s.op == CallSend.Op.START && there.none { it.id == s.call } }.map { s ->
            TeamCall(s.call, Long.MAX_VALUE, s.kind!!, me, s.text, s.at, s.due, null, null, null, queue.of(s.call, CallSend.Op.PLACE)?.place ?: s.place, emptyList(), emptyList())
        }
        return (mine + there).map { call ->
            val place = queue.of(call.id, CallSend.Op.PLACE)?.place ?: call.place
            val end = queue.of(call.id, CallSend.Op.END)
            val a = queue.of(call.id, CallSend.Op.ANSWER)
            call.copy(
                place = place,
                ended = call.ended ?: end?.at,
                endedBy = call.endedBy ?: end?.let { me },
                answers = if (a == null) call.answers else call.answers.filter { it.member != me } + CallAnswer(me, a.state, a.at, a.text, a.place),
                waiting = if (a == null) call.waiting else call.waiting - me,
            )
        }
    }

    private fun listJson(c: Context, offline: Boolean) = buildJsonObject {
        val names = accounts.nicknames(c.project)
        val out = outbox(c.project)
        val team = accounts.teamOf(c.project)
        val me = c.account.member
        val leads = team?.leader == me
        val all = calls(c)
        put("me", me)
        put("can_roll", team == null || leads || team.access == null || team.access.level(ROLLCALL) > Level.NONE)
        if (offline) put("offline", true)
        putJsonArray("calls") {
            for (call in TeamCall.ordered(all, me, Instant.now())) addJsonObject {
                put("id", call.id)
                put("kind", call.kind.wire)
                put("text", call.text)
                put("by", call.by)
                put("by_name", names[call.by].orEmpty())
                put("by_me", call.by == me)
                put("made", call.made.toString())
                call.due?.let { put("due", it.toString()) }
                if (call.overdue(Instant.now())) put("late", true)
                put("open", call.open)
                call.ended?.let { put("ended", it.toString()) }
                call.endedBy?.let { put("ended_by_name", names[it].orEmpty()); put("ended_by_me", it == me) }
                call.place?.let { put("place", it.json()) }
                put("can_end", call.open && (call.by == me || leads))
                call.answerOf(me)?.let { put("my_answer", it.state) }
                putJsonArray("answers") {
                    for (a in call.answers) addJsonObject {
                        put("member", a.member)
                        put("name", names[a.member].orEmpty())
                        put("me", a.member == me)
                        put("state", a.state)
                        put("at", a.at.toString())
                        if (a.text.isNotEmpty()) put("text", a.text)
                        a.place?.let { put("place", it.json()) }
                    }
                }
                if (call.kind == CallKind.ROLL) {
                    putJsonArray("waiting") { for (m in call.waiting) addJsonObject { put("member", m); put("name", names[m].orEmpty()); put("me", m == me) } }
                }
                // That it was seen goes by itself, and is nothing to wait for.
                val waits = out.queue.items.filter { it.call == call.id && !(it.op == CallSend.Op.ANSWER && it.state == CallAnswers.SEEN) && it.op != CallSend.Op.PLACE }
                if (waits.isNotEmpty()) put("unsent", true)
                waits.firstNotNullOfOrNull { it.failed }?.let { put("failed", if (it == NO_CALLS) OLD_SERVER else it) }
            }
        }
        putJsonArray("alarms") { TeamCall.alarms(all, me, out.told).forEach { add(JsonPrimitive(it.id)) } }
    }

    private inner class CallAction(id: String, name: String, description: String, risk: Risk, params: JsonObject, private val body: suspend (JsonObject, Context) -> ActionResult) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW)

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            // What the channel said is the app's to pass on, not anyone's to make up.
            if (caller != Caller.USER && params["heard"] != null) return ActionResult.Failed(ChatActions.USER_ONLY, "only the app passes on what the channel said")
            val project = workspace.current ?: return ActionResult.Failed(ChatActions.NO_PROJECT, "no project is open")
            val c = open(project.id) ?: return ActionResult.Failed(ChatActions.NOT_LINKED, "the project is no team's")
            return try {
                body(params, c)
            } catch (e: Gone) {
                ActionResult.Failed(SyncActions.CLOSED, "the project was closed, or left its team, meanwhile")
            } catch (e: ServerError) {
                if (e.code == NO_CALLS) ActionResult.Failed(OLD_SERVER, "the server has no calls yet: update it") else ActionResult.Failed(e.code, e.message ?: "the server refused")
            } catch (e: Untrusted) {
                ActionResult.Failed(ChatActions.UNTRUSTED, "the server's certificate is not vouched for")
            } catch (e: KeyChanged) {
                ActionResult.Failed(ChatActions.KEY_CHANGED, "the server's key changed")
            } catch (e: IOException) {
                ActionResult.Failed(ChatActions.OFFLINE, e.message ?: "the server cannot be reached")
            } catch (e: IllegalArgumentException) {
                ActionResult.Failed(ChatActions.INVALID, e.message ?: "invalid")
            }
        }
    }

    companion object {
        const val LIST = "call.list"
        const val HELP = "call.help"
        const val ROLL = "call.roll"
        const val OUTING = "call.outing"
        const val MOVE = "call.move"
        const val ANSWER = "call.answer"
        const val END = "call.end"
        const val TOLD = "call.told"
        const val FLUSH = "call.flush"

        /** Failure codes besides the chat's and the server's own. */
        const val NOT_FOUND = "not_found"
        const val OLD_SERVER = "old_server"

        // The path itself is not known there: a server from before calls (protocol 3.3).
        private const val NO_CALLS = "http_404"
        private const val ROLLCALL = "start_rollcall"
        private const val QUEUE = ".callsend.json"

        private fun obj(required: String, props: String) =
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": [$required], "properties": {$props}}""").jsonObject

        private const val CALL = """"call": {"type": "string"}"""
        private const val TEXT = """"text": {"type": "string", "maxLength": $MAX_TASK_TEXT}"""
        private const val DUE = """"due": {"type": "string", "format": "date-time"}"""
        private const val PLACE = """"place": {"type": "object", "required": ["lon", "lat"], "properties": {"lon": {"type": "number", "minimum": -180, "maximum": 180},
            "lat": {"type": "number", "minimum": -90, "maximum": 90}, "accuracy": {"type": "number", "minimum": 0}, "at": {"type": "string", "format": "date-time"}}}"""
        private val NONE = obj("", "")
        private val LIST_PARAMS = obj("", """"cached": {"type": "boolean"}, "heard": {"type": "array", "items": {"type": "object"}}""")
        private val START_PARAMS = obj("", "$TEXT, $PLACE")
        private val DUE_PARAMS = obj("\"due\"", "$TEXT, $DUE")
        private val OUTING_PARAMS = obj("\"text\", \"due\"", "$TEXT, $DUE, $PLACE")
        private val CALL_PARAMS = obj("\"call\"", CALL)
        private val MOVE_PARAMS = obj("\"call\", \"place\"", "$CALL, $PLACE")
        private val ANSWER_PARAMS = obj("\"call\", \"state\"", """$CALL, $TEXT, $PLACE, "state": {"enum": ["seen", "coming", "cannot", "here"]}""")
    }
}

private fun placeOf(o: JsonObject?): CallPlace? {
    val lon = (o?.get("lon") as? JsonPrimitive)?.doubleOrNull ?: return null
    val lat = (o["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
    return CallPlace(lon, lat, (o["accuracy"] as? JsonPrimitive)?.doubleOrNull, o.time("at"))
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.time(key: String): Instant? = text(key)?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrElse { _ -> throw IllegalArgumentException("$key is no date and time") } }
