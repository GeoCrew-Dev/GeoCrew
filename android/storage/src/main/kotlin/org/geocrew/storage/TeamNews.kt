package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
 * roll calls, people late back, messages to them, tasks given to them. The
 * realtime channel says what happens; what happened while it was down is
 * read when it is back. How far that goes is kept in [accountsDir], so that
 * nothing is told twice, and nothing from before the user asked for it.
 */
class TeamNews(private val accountsDir: File, private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) }) {
    private val accounts = SyncAccounts(accountsDir)

    /** Listens for [project]: one for each time the app starts to follow it. */
    fun of(project: String) = Listener(project)

    /** For a project no longer kept connected, or no longer a team's: what comes later is news again from then on. */
    fun forget(project: String) {
        file(project).delete()
    }

    inner class Listener internal constructor(private val project: String) {
        private var me: String? = null
        private var direct: Map<String, Boolean> = emptyMap()

        // Whether all that happened while it was down has been read.
        private var caughtUp = false

        /** What message [m] of the realtime channel comes to. Asks the server when it must: not on the main thread. */
        fun heard(m: JsonObject): List<NewsStep> {
            val account = accounts.of(project) ?: return emptyList()
            val type = m.text("type")
            if (type == "hello") {
                me = m.text("member") ?: account.member
                caughtUp = false
            }
            if (type == SyncActions.LIVE_LOST) caughtUp = false
            val steps = ArrayList<NewsStep>()
            try {
                // What came just now is read with the rest when that has not gone through yet.
                if (type != SyncActions.LIVE_LOST && !caughtUp) steps += catchUp(account)
                val event = if (type == "call_due") (m["message"] as? JsonObject)?.let { ChatEvent.of(JsonObject(m + ("type" to JsonPrimitive("message_changed")))) } else ChatEvent.of(m)
                when (event) {
                    is ChatEvent.New -> steps += read(account, listOf(event.message))
                    is ChatEvent.Changed -> steps += changed(account, event.message)
                    ChatEvent.ChannelsChanged -> direct = emptyMap()
                    null -> if (type == "tasks_changed" || type == "access_changed") steps += tasks(account)
                }
            } catch (e: IOException) {
                caughtUp = false
            } catch (e: ServerError) {
                caughtUp = false
            }
            return steps
        }

        private fun catchUp(account: SyncAccount): List<NewsStep> {
            val steps = ArrayList<NewsStep>()
            val chat = ChatClient(transport(account.server, account.pin))
            val channels = chat.channels(account.workspace, account.token)
            direct = channels.associate { it.id to it.isDirect }
            val far = noted()
            val last = channels.maxOfOrNull { it.lastSeq } ?: 0
            if (far.seq == null) {
                // The first time: what was there before is not told.
                note(far.copy(seq = last))
            } else {
                for (c in channels.filter { it.lastSeq > far.seq && it.unread > 0 }) {
                    var after = maxOf(far.seq, c.readSeq)
                    while (true) {
                        val page = chat.messages(account.workspace, account.token, c.id, after = after, limit = 200)
                        steps += read(account, page.messages, whole = false)
                        after = page.messages.lastOrNull()?.seq ?: break
                        if (!page.more) break
                    }
                }
                note(noted().let { it.copy(seq = maxOf(it.seq ?: 0, last)) })
            }
            steps += missing { calls(account) }
            steps += missing { tasks(account) }
            caughtUp = true
            return steps
        }

        // An older server has no calls, or no tasks: then there is no such news.
        private fun missing(read: () -> List<NewsStep>): List<NewsStep> = try {
            read()
        } catch (e: ServerError) {
            if (e.status != 404) throw e
            emptyList()
        }

        private fun read(account: SyncAccount, messages: List<Message>, whole: Boolean = true): List<NewsStep> {
            val far = noted()
            val fresh = messages.filter { it.seq > (far.seq ?: 0) }
            val steps = fresh.flatMap { m ->
                val call = m.call
                if (call != null) told(account, call) else {
                    News.of(m, member(account), isDirect(account, m.channel))?.let { tell(account, it) }.orEmpty()
                }
            }
            if (whole) fresh.maxOfOrNull { it.seq }?.let { s -> noted().let { note(it.copy(seq = maxOf(it.seq ?: 0, s))) } }
            return steps
        }

        // A message that changed: a call answered, late or over; one taken back is no more to be told.
        private fun changed(account: SyncAccount, m: Message): List<NewsStep> {
            m.call?.let { return told(account, it) }
            return if (m.deleted && noted().last[m.channel] == m.id) listOf(NewsStep.Over(News.aboutChannel(m.channel))) else emptyList()
        }

        private fun told(account: SyncAccount, call: TeamCall): List<NewsStep> {
            val news = News.of(call, member(account)) ?: return listOf(NewsStep.Over(News.aboutCall(call.id)))
            return tell(account, news)
        }

        private fun calls(account: SyncAccount): List<NewsStep> =
            CallClient(transport(account.server, account.pin)).list(account.workspace, account.token).mapNotNull(TeamCall::of).sortedBy { it.seq }.flatMap { told(account, it) }

        private fun tasks(account: SyncAccount): List<NewsStep> {
            val client = TaskClient(transport(account.server, account.pin))
            val steps = ArrayList<NewsStep>()
            val first = noted().tasks == null
            while (true) {
                val page = client.changes(account.workspace, account.token, noted().tasks ?: 0)
                if (!first) {
                    for (t in page.tasks.mapNotNull(TeamTask::of)) {
                        val news = News.of(t, member(account))
                        steps += if (news == null) listOf(NewsStep.Over(News.aboutTask(t.id))) else tell(account, news)
                    }
                    page.gone.forEach { steps += NewsStep.Over(News.aboutTask(it)) }
                }
                note(noted().copy(tasks = page.seq))
                if (!page.more) return steps
                // All of the first reading is from before: to its end without a word.
                if (first) {
                    var after = page
                    while (after.more) after = client.changes(account.workspace, account.token, after.seq)
                    note(noted().copy(tasks = after.seq))
                    return steps
                }
            }
        }

        private fun member(account: SyncAccount) = me ?: account.member

        private fun isDirect(account: SyncAccount, channel: String): Boolean {
            // One made since: a direct message's first word is what matters most.
            if (channel !in direct) direct = ChatClient(transport(account.server, account.pin)).channels(account.workspace, account.token).associate { it.id to it.isDirect }
            return direct[channel] == true
        }

        private fun tell(account: SyncAccount, news: News): List<NewsStep> {
            val far = noted()
            if (news.key in far.told) return emptyList()
            // Named first: should that fail for want of signal, it is told later rather than not at all.
            val name = name(account, news.by)
            note(far.copy(told = (far.told + news.key).takeLast(MOST_TOLD), last = if (news.channel == null) far.last else far.last + (news.channel!! to news.key)))
            return listOf(NewsStep.Tell(news, name))
        }

        private fun name(account: SyncAccount, member: String): String {
            accounts.nicknames(project)[member]?.let { return it }
            // Someone who joined since the last sync.
            val names = runCatching { SyncClient(transport(account.server, account.pin)).members(account.workspace, account.token).associate { it.id to it.nickname } }.getOrNull() ?: return ""
            accounts.putNicknames(project, names)
            return names[member].orEmpty()
        }

        private fun noted() = noted(project)

        private fun note(far: Far) {
            // Left meanwhile: nothing of the team stays behind.
            if (accounts.of(project) != null) keep(project, far)
        }
    }

    // How far it was told: the last message and task looked at (null: none yet), what was told, and the last message told of each channel.
    private data class Far(val seq: Long? = null, val tasks: Long? = null, val told: List<String> = emptyList(), val last: Map<String, String> = emptyMap())

    private fun file(project: String) = File(accountsDir, project.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".news.json")

    private fun noted(project: String): Far {
        val o = file(project).takeIf { it.isFile }?.let { runCatching { Json.parseToJsonElement(it.readText()) as? JsonObject }.getOrNull() } ?: return Far()
        return Far(
            (o["seq"] as? JsonPrimitive)?.longOrNull,
            (o["tasks"] as? JsonPrimitive)?.longOrNull,
            (o["told"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            (o["last"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap(),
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
            }.toString(),
        )
        check(part.renameTo(file(project))) { "cannot keep the news" }
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        // More than can still be open at once.
        const val MOST_TOLD = 300
    }
}
