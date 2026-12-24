package org.geocrew.storage

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The realtime channel of each team project (protocol v1 10), one connection
 * for all in the app who listen to it: the map, the calls over every page,
 * and what stays connected in the background. It is there while someone
 * listens; one who comes later is told at once how things stand, as a hello
 * of the moment would. [follow] keeps the channel ([SyncActions.follow]),
 * [now] is a clock in milliseconds that only goes on.
 */
class TeamLines(
    private val scope: CoroutineScope,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val follow: suspend (project: String, outgoing: ReceiveChannel<String>, onMessage: suspend (JsonObject) -> Unit) -> Unit,
) {
    private class Line {
        val outgoing = Channel<String>(Channel.CONFLATED)
        val listeners = LinkedHashSet<Channel<JsonObject>>()
        var job: Job? = null

        // The last hello, with who came and went and where they are since; null while not connected.
        var hello: JsonObject? = null
        val online = LinkedHashSet<String>()
        val positions = LinkedHashMap<String, Pair<JsonObject, Long>>()
        var shared: Long? = null
    }

    private val lines = HashMap<String, Line>()

    /** Hands each message of [project]'s channel to [onMessage], until cancelled or the phone is no longer in the team. */
    suspend fun listen(project: String, onMessage: suspend (JsonObject) -> Unit) {
        val inbox = Channel<JsonObject>(Channel.UNLIMITED)
        val line = synchronized(lines) {
            val l = lines.getOrPut(project) { Line() }
            l.listeners += inbox
            standing(l)?.let { inbox.trySend(it) }
            if (l.job == null) {
                l.job = scope.launch {
                    try {
                        follow(project, l.outgoing) { pass(l, it) }
                    } finally {
                        // Over for good: whoever still listens is let go, and the next to come starts anew.
                        synchronized(lines) {
                            if (lines[project] === l) lines.remove(project)
                            l.listeners.forEach { it.close() }
                        }
                    }
                }
            }
            l
        }
        try {
            for (m in inbox) onMessage(m)
        } finally {
            synchronized(lines) {
                line.listeners -= inbox
                if (line.listeners.isEmpty()) {
                    if (lines[project] === line) lines.remove(project)
                    line.job?.cancel()
                }
            }
        }
    }

    /** Sends [message] to [project]'s team once connected: of several that wait, the last. Nothing while nobody listens. */
    fun send(project: String, message: String) {
        synchronized(lines) { lines[project] }?.outgoing?.trySend(message)
    }

    /**
     * Shares a position with [project]'s team, as [send]; left out within
     * [every] milliseconds of the last: the map and the background may both
     * say where the phone is.
     */
    fun share(project: String, every: Long, message: () -> String) {
        val outgoing = synchronized(lines) {
            val l = lines[project] ?: return
            val at = now()
            if (l.shared?.let { at - it < every } == true) return
            l.shared = at
            l.outgoing
        }
        outgoing.trySend(message())
    }

    private fun pass(line: Line, message: JsonObject) = synchronized(lines) {
        val member = message.text("member")
        when (message.text("type")) {
            "hello" -> {
                line.hello = message
                line.online.clear()
                line.positions.clear()
                (message["online"] as? JsonArray)?.forEach { o -> (o as? JsonPrimitive)?.contentOrNull?.let { line.online += it } }
                (message["positions"] as? JsonArray)?.forEach { p -> (p as? JsonObject)?.text("member")?.let { line.positions[it] = p to now() } }
            }
            SyncActions.LIVE_LOST -> line.hello = null
            "presence" -> if (member != null) if ((message["online"] as? JsonPrimitive)?.booleanOrNull == true) line.online += member else line.online -= member
            "position" -> if (member != null) line.positions[member] = message to now()
            "position_stop" -> line.positions.remove(member)
        }
        line.listeners.forEach { it.trySend(message) }
    }

    // What a hello would say now; a position nothing came after for as long as the server keeps one is left out.
    private fun standing(line: Line): JsonObject? {
        val hello = line.hello ?: return null
        val at = now()
        return JsonObject(
            hello + mapOf(
                "online" to JsonArray(line.online.map(::JsonPrimitive)),
                "positions" to JsonArray(line.positions.values.filter { at - it.second < POSITION_MS }.map { it.first }),
            ),
        )
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        // As the server keeps the last position of each (10.2).
        const val POSITION_MS = 15 * 60 * 1000L
    }
}
