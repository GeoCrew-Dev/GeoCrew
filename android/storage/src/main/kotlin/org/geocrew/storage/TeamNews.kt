package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.sync.CallClient
import org.geocrew.core.sync.ChatClient
import org.geocrew.core.sync.ChatEvent
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.Message
import org.geocrew.core.sync.News
import org.geocrew.core.sync.NewCode
import org.geocrew.core.sync.Review
import org.geocrew.core.sync.ReviewClient
import org.geocrew.core.sync.ReviewState
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.TaskClient
import org.geocrew.core.sync.TeamCall
import org.geocrew.core.sync.TeamTask
import org.geocrew.core.sync.Transport

/** What to do about the user's notifications: [News] to show, from someone called [name], or one that is over. */
sealed interface NewsStep {
    data class Tell(val news: News, val name: String) : NewsStep
    data class Over(val about: String) : NewsStep
}

/**
 * What a team project that stays connected in the background tells its user
 * (protocol v1 10, 11.6, 11.7, 14.4), open in the app or not: calls for help,
 * roll calls, people late back, messages to them, tasks given to them, what
 * they collected returned to them (15), devices signed in as them (10.2). The
 * realtime channel says what happens; what happened while it was down is
 * read when it is back. How far that goes is kept in [accountsDir], so that
 * nothing is told twice, and nothing from before the user asked for it.
 */
class TeamNews(private val accountsDir: File, private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) }) {
    private val accounts = SyncAccounts(accountsDir)
    private val devices = NewDevices(accountsDir, NewDevices.NOTICES)

    /** Listens for [project]: one for each time the app starts to follow it. */
    fun of(project: String) = Listener(project)

    /** For a project no longer kept connected, or no longer a team's: what comes later is news again from then on. */
    fun forget(project: String) {
        file(project).delete()
        devices.forget(project)
    }

    inner class Listener internal constructor(private val project: String) {
        private var me: String? = null
        private var direct: Map<String, Boolean> = emptyMap()

        // What happened while the channel was down is read by the side of what it says now: all this under one lock.
        private val lock = Any()

        // Which time it is connected, and the last time for which everything missed before it was read.
        private var connection = 0
        private var caughtUp = 0
        private var connected = false

        // How far it was told: what cannot be written, for want of room, is kept in mind all the same.
        private val from by lazy { noted(project) }
        private var now: Far? = null

        // The newest message told of each channel, while the app runs: one read after it is older news.
        private val newest = HashMap<String, Long>()

        /** Whether it is connected and something that happened before is still to be read: [keepUp] does. */
        val behind: Boolean get() = synchronized(lock) { connected && caughtUp != connection }

        /** What message [m] of the realtime channel comes to. May ask the server: not on the main thread. */
        fun heard(m: JsonObject): List<NewsStep> {
            val account = accounts.of(project) ?: return emptyList()
            val type = m.text("type")
            if (type == "hello" || type == SyncActions.LIVE_LOST) {
                synchronized(lock) {
                    if (type == "hello") me = m.text("member") ?: account.member
                    connected = type == "hello"
                    connection++
                }
                return listOfNotNull(devices.heard(project, m)).map { NewsStep.Tell(News.of(it, account.member), "") }
            }
            if (type == "device_added") return listOfNotNull(devices.heard(project, m)).map { NewsStep.Tell(News.of(it, account.member), "") }
            if (type == "transfer_code") return listOfNotNull(NewCode.of(m)).map { NewsStep.Tell(News.of(it), if (it.by == account.member) "" else accounts.nicknames(project)[it.by].orEmpty()) }
            val steps = ArrayList<NewsStep>()
            try {
                val event = if (type == "call_due") (m["message"] as? JsonObject)?.let { ChatEvent.of(JsonObject(m + ("type" to JsonPrimitive("message_changed")))) } else ChatEvent.of(m)
                when (event) {
                    is ChatEvent.New -> read(account, listOf(event.message), steps, whole = true)
                    is ChatEvent.Changed -> changed(account, event.message, steps)
                    ChatEvent.ChannelsChanged -> synchronized(lock) { direct = emptyMap() }
                    null -> {
                        if (type == "tasks_changed" || type == "access_changed") missing { tasks(account, steps) }
                        if (type == "reviews_changed" || type == "access_changed") missing { reviews(account, steps, again = type == "access_changed") }
                    }
                }
            } catch (e: IOException) {
                synchronized(lock) { connection++ }
            } catch (e: ServerError) {
                synchronized(lock) { connection++ }
            }
            return steps
        }

        /**
         * Reads what happened while the channel was down, and again after a
         * while when that did not work, until there is nothing left to read or
         * the channel is down again. [take] gets what each time came to, also
         * of one that failed half way: what was read is told, not lost.
         */
        suspend fun keepUp(wait: suspend (Long) -> Unit = { delay(it) }, take: suspend (steps: List<NewsStep>, behind: Boolean) -> Unit) {
            var pause = FIRST_PAUSE_MS
            while (behind) {
                // What was noted as told is told, even when nobody waits for it any more.
                withContext(NonCancellable) {
                    val steps = withContext(Dispatchers.IO) { catchUp() }
                    take(steps, behind)
                }
                if (!behind) return
                wait(pause)
                pause = (pause * 2).coerceAtMost(LONGEST_PAUSE_MS)
            }
        }

        // One reading of what was missed, those who call for help before all else.
        private fun catchUp(): List<NewsStep> {
            val account = accounts.of(project) ?: return emptyList()
            val at = synchronized(lock) { connection }
            val steps = ArrayList<NewsStep>()
            val parts = listOf<() -> Unit>(
                { missing { calls(account, steps) } },
                { messages(account, steps) },
                { missing { tasks(account, steps) } },
                { missing { reviews(account, steps, again = false) } },
            )
            var whole = true
            for (part in parts) {
                try {
                    part()
                } catch (e: IOException) {
                    // Without signal the rest would not go either.
                    whole = false
                    break
                } catch (e: ServerError) {
                    whole = false
                }
            }
            synchronized(lock) { if (whole && connection == at) caughtUp = at }
            return steps
        }

        private fun messages(account: SyncAccount, steps: MutableList<NewsStep>) {
            val chat = ChatClient(transport(account.server, account.pin))
            val channels = chat.channels(account.workspace, account.token)
            synchronized(lock) { direct = channels.associate { it.id to it.isDirect } }
            val far = far().seq
            val last = channels.maxOfOrNull { it.lastSeq } ?: 0
            // The first time: what was there before is not told.
            if (far != null) {
                for (c in channels.filter { it.lastSeq > far && it.unread > 0 }) {
                    var after = maxOf(far, c.readSeq)
                    while (true) {
                        val page = chat.messages(account.workspace, account.token, c.id, after = after, limit = 200)
                        read(account, page.messages, steps, whole = false)
                        after = page.messages.lastOrNull()?.seq ?: break
                        if (!page.more) break
                    }
                }
            }
            note { it.copy(seq = maxOf(it.seq ?: 0, last)) }
        }

        // An older server has no calls, no tasks or no reviews: then there is no such news.
        private fun missing(read: () -> Unit) {
            try {
                read()
            } catch (e: ServerError) {
                if (e.status != 404) throw e
            }
        }

        // [whole]: what came just now, with nothing missed before it.
        private fun read(account: SyncAccount, messages: List<Message>, steps: MutableList<NewsStep>, whole: Boolean) {
            val seq = far().seq ?: 0
            val fresh = messages.filter { it.seq > seq }
            for (m in fresh) {
                val call = m.call
                if (call != null) told(account, call, steps) else News.of(m, member(account), isDirect(account, m.channel))?.let { tell(account, it, steps, m.seq) }
            }
            if (!whole || behind) return
            fresh.maxOfOrNull { it.seq }?.let { s -> note { it.copy(seq = maxOf(it.seq ?: 0, s)) } }
        }

        // A message that changed: a call answered, late or over; one taken back is no more to be told.
        private fun changed(account: SyncAccount, m: Message, steps: MutableList<NewsStep>) {
            val call = m.call
            if (call != null) told(account, call, steps) else if (m.deleted && far().last[m.channel] == m.id) steps += NewsStep.Over(News.aboutChannel(m.channel))
        }

        private fun told(account: SyncAccount, call: TeamCall, steps: MutableList<NewsStep>) {
            val news = News.of(call, member(account))
            if (news == null) steps += NewsStep.Over(News.aboutCall(call.id)) else tell(account, news, steps)
        }

        private fun calls(account: SyncAccount, steps: MutableList<NewsStep>) =
            CallClient(transport(account.server, account.pin)).list(account.workspace, account.token).mapNotNull(TeamCall::of).sortedBy { it.seq }.forEach { told(account, it, steps) }

        private fun tasks(account: SyncAccount, steps: MutableList<NewsStep>) {
            val client = TaskClient(transport(account.server, account.pin))
            // All of the first reading is from before: to its end without a word.
            val first = far().tasks == null
            var after = far().tasks ?: 0
            while (true) {
                val page = client.changes(account.workspace, account.token, after)
                if (!first) {
                    for (t in page.tasks.mapNotNull(TeamTask::of)) {
                        val news = News.of(t, member(account))
                        if (news == null) steps += NewsStep.Over(News.aboutTask(t.id)) else tell(account, news, steps)
                    }
                    page.gone.forEach { steps += NewsStep.Over(News.aboutTask(it)) }
                }
                after = page.seq
                if (!first || !page.more) note { it.copy(tasks = maxOf(it.tasks ?: 0, after)) }
                if (!page.more) return
            }
        }

        // What was returned to the user is told as one: how many wait for them now, and the last with its reason. Read
        // [again] from the start when what they see may have changed.
        private fun reviews(account: SyncAccount, steps: MutableList<NewsStep>, again: Boolean) {
            val client = ReviewClient(transport(account.server, account.pin))
            val me = member(account)
            val before = far()
            val seen = before.reviews
            var returned = if (again) emptyMap() else before.returned
            var after = if (again) 0 else seen ?: 0
            val fresh = ArrayList<Review>()
            while (true) {
                val page = client.changes(account.workspace, account.token, after)
                for (r in page.reviews.filter { it.owner == me }) {
                    returned = if (r.state == ReviewState.RETURNED) returned + (r.row to r.layer) else returned - r.row
                    if (seen != null && r.seq > seen) fresh += r
                }
                after = page.seq
                if (page.more) continue
                val waiting = returned.count { it.value in page.layers }
                val news = News.of(fresh.filter { it.layer in page.layers }, me, waiting)
                if (news != null) tell(account, news, steps) else if (waiting == 0 && before.returned.isNotEmpty()) steps += NewsStep.Over(News.ABOUT_REVIEWS)
                note { it.copy(reviews = maxOf(it.reviews ?: 0, after), returned = returned) }
                return
            }
        }

        private fun member(account: SyncAccount) = synchronized(lock) { me } ?: account.member

        private fun isDirect(account: SyncAccount, channel: String): Boolean {
            synchronized(lock) { direct[channel] }?.let { return it }
            // One made since: a direct message's first word is what matters most.
            val now = ChatClient(transport(account.server, account.pin)).channels(account.workspace, account.token).associate { it.id to it.isDirect }
            synchronized(lock) { direct = now }
            return now[channel] == true
        }

        // [seq]: a message's, which is not told any more once a newer one of its channel was.
        private fun tell(account: SyncAccount, news: News, steps: MutableList<NewsStep>, seq: Long? = null) {
            if (news.key in far().told) return
            val name = name(account, news.by)
            synchronized(lock) {
                if (news.key in far().told) return
                val channel = news.channel
                val old = channel != null && seq != null && (newest[channel] ?: 0) > seq
                if (channel != null && seq != null && !old) newest[channel] = seq
                note { it.copy(told = (it.told + news.key).takeLast(MOST_TOLD), last = if (channel == null || old) it.last else it.last + (channel to news.key)) }
                if (!old) steps += NewsStep.Tell(news, name)
            }
        }

        private fun name(account: SyncAccount, member: String): String {
            accounts.nicknames(project)[member]?.let { return it }
            // Someone who joined since the last sync.
            val names = runCatching { SyncClient(transport(account.server, account.pin)).members(account.workspace, account.token).associate { it.id to it.nickname } }.getOrNull() ?: return ""
            runCatching { accounts.putNicknames(project, names) }
            return names[member].orEmpty()
        }

        private fun far(): Far = synchronized(lock) { now ?: from }

        private fun note(change: (Far) -> Far) = synchronized(lock) {
            val far = change(far())
            now = far
            // Left meanwhile: nothing of the team stays behind.
            if (accounts.of(project) != null) runCatching { keep(project, far) }
            Unit
        }
    }

    // How far it was told: the last message, task and review looked at (null: none yet), what was told, the last message
    // told of each channel, and the user's own rows returned to them now, with their layers.
    private data class Far(
        val seq: Long? = null,
        val tasks: Long? = null,
        val told: List<String> = emptyList(),
        val last: Map<String, String> = emptyMap(),
        val reviews: Long? = null,
        val returned: Map<String, String> = emptyMap(),
    )

    private fun file(project: String) = File(accountsDir, project.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".news.json")

    private fun noted(project: String): Far {
        val o = file(project).takeIf { it.isFile }?.let { runCatching { Json.parseToJsonElement(it.readText()) as? JsonObject }.getOrNull() } ?: return Far()
        return Far(
            (o["seq"] as? JsonPrimitive)?.longOrNull,
            (o["tasks"] as? JsonPrimitive)?.longOrNull,
            (o["told"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            strings(o["last"]),
            (o["reviews"] as? JsonPrimitive)?.longOrNull,
            strings(o["returned"]),
        )
    }

    private fun keep(project: String, far: Far) {
        val part = File(file(project).path + ".part")
        part.writeText(
            buildJsonObject {
                far.seq?.let { put("seq", it) }
                far.tasks?.let { put("tasks", it) }
                putJsonArray("told") { far.told.forEach { add(JsonPrimitive(it)) } }
                put("last", JsonObject(far.last.mapValues { JsonPrimitive(it.value) }))
                far.reviews?.let { put("reviews", it) }
                put("returned", JsonObject(far.returned.mapValues { JsonPrimitive(it.value) }))
            }.toString(),
        )
        check(part.renameTo(file(project))) { "cannot keep the news" }
    }

    private fun strings(e: JsonElement?): Map<String, String> = (e as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        // More than can still be open at once.
        const val MOST_TOLD = 300
        const val FIRST_PAUSE_MS = 5_000L
        const val LONGEST_PAUSE_MS = 60_000L
    }
}
