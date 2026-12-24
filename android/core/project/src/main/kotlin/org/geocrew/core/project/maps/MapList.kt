package org.geocrew.core.project.maps

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Maps to show under the layers, written down to hand to somebody else and read
 * back there (ADR 0015): never with a key, which each fills in for himself.
 */
object MapList {
    /** Why a map does not go into the file: it is a file on this phone; or there is a key in what is written of it. */
    enum class Why { FILE, KEY }

    class Written(val text: String, val count: Int, val left: List<Pair<MapSource, Why>>)

    /** What a file held: the maps in it, how many more made no sense, and how many had a key in their address, which is dropped. */
    class Read(val maps: List<MapSource>, val broken: Int, val keysDropped: Int)

    /** [maps] as a file, but for those that must stay. [secrets] are all the keys on this phone, whatever they are for. */
    fun write(maps: List<MapSource>, secrets: Collection<String>): Written {
        val left = maps.mapNotNull { m -> (if (m.file != null) Why.FILE else if (tells(m, secrets)) Why.KEY else null)?.let { m to it } }
        val gone = left.map { it.first }.toSet()
        val going = maps.filter { it !in gone }
        val whole = buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            // The id is this phone's own.
            put("maps", JsonArray(going.map { m -> JsonObject(m.json() - "id") }))
        }
        return Written(PRETTY.encodeToString(JsonObject.serializer(), whole), going.size, left)
    }

    /** The maps in the file [text], each with an id [id] makes; null when it is no such file. */
    fun read(text: String, id: () -> String): Read? {
        val whole = runCatching { Json.parseToJsonElement(text.removePrefix("\uFEFF")) }.getOrNull() as? JsonObject ?: return null
        if ((whole["format"] as? JsonPrimitive)?.contentOrNull != FORMAT || ((whole["version"] as? JsonPrimitive)?.intOrNull ?: 0) < 1) return null
        val all = whole["maps"] as? JsonArray ?: return null
        var dropped = 0
        val maps = all.take(MOST).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            // A file on somebody else's phone is not here; the rest is looked over as what is typed is.
            val m = MapSource.read(JsonObject(o - "file" - "raster" - "table" + ("id" to JsonPrimitive(id())))) ?: return@mapNotNull null
            if (m.url.length > LONGEST || hasPassword(m.url)) return@mapNotNull null
            // Somebody's key left in the address would be used, and paid for, behind his back.
            val (url, keys) = MapSource.liftKeys(m.url)
            if (keys.isNotEmpty()) dropped++
            val host = runCatching { URI(PLACE.replace(url, "0")).host }.getOrNull().orEmpty()
            m.copy(
                url = url, name = m.name.replace(Regex("""\s+"""), " ").trim().take(MOST_NAME).ifEmpty { host },
                credit = m.credit.take(MOST_CREDITS).map { it.copy(text = it.text.take(MOST_NAME * 2)) }.ifEmpty { listOf(Credit(host)) },
            )
        }
        return Read(maps, all.size - maps.size, dropped)
    }

    /** Whether the address of [map] still has something that looks like a key, where no name says that it is one: for the user to look at. */
    fun suspicious(map: MapSource): Boolean = hasPassword(map.url) || TOKEN.findAll(PLACE.replace(map.url.substringAfter("://"), "/")).any { t -> t.value.any(Char::isDigit) && t.value.any(Char::isLetter) && !UUID.matches(t.value) }

    private fun tells(m: MapSource, secrets: Collection<String>): Boolean {
        if (hasPassword(m.url)) return true
        val texts = listOf(m.url, m.name) + m.credit.flatMap { listOfNotNull(it.text, it.link) }
        return secrets.any { s -> s.isNotBlank() && texts.any { t -> s in t || MapService.encode(s) in t } }
    }

    private fun hasPassword(url: String): Boolean = '@' in url.substringAfter("://").substringBefore('/')

    private val PRETTY = Json { prettyPrint = true }
    private const val FORMAT = "geocrew-basemaps"
    private const val VERSION = 1
    private const val MOST = 200
    private const val MOST_NAME = 100
    private const val MOST_CREDITS = 10
    private const val LONGEST = 4_000
    private val PLACE = Regex("""\{[^}]*\}""")
    private val TOKEN = Regex("[A-Za-z0-9_-]{20,}")
    private val UUID = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
}
