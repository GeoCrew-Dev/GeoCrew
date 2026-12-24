package org.geocrew.android

import android.icu.text.Transliterator
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.files.ZipReader
import org.geocrew.core.project.places.Pinyin
import org.geocrew.core.project.places.PlaceFiles
import org.geocrew.core.project.places.PlaceIndex
import org.geocrew.core.project.places.PlaceName
import org.geocrew.storage.PlaceTables

/** A file of place names: how many are in it, or why there are none. */
internal data class PlaceSource(val file: File, val count: Int?, val wrong: PlaceFiles.Wrong?)

/**
 * The place names the user has on the phone, to search with no network: the
 * tables and GeoPackages in the folder [FOLDER] of the GeoCrew folder ([root]).
 * Each is gone through once for an index of its own in [keep], made anew when
 * the file changes, and left out of backups: it can always be made again.
 */
class PlaceNames(private val root: () -> File, private val keep: File, say: (Char) -> String?) {
    /** The app's own: read as the phone's ICU reads Chinese. */
    constructor(root: () -> File, keep: File) : this(root, keep, Reader()::read)

    private class Reader {
        private val latin by lazy { Transliterator.getInstance("Han-Latin") }

        @Synchronized
        fun read(c: Char): String? = latin.transliterate(c.toString()).takeIf { it != c.toString() }
    }

    internal val pinyin = Pinyin(say)
    private val lock = Mutex()
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val folder: File get() = File(root(), FOLDER)

    private fun files(): List<File> = folder.walkTopDown().maxDepth(DEEPEST).onEnter { it == folder || !it.name.startsWith(".") }
        .filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase() in KINDS }.sortedBy { it.path }.toList()

    private fun index(file: File) = File(keep, UUID.nameUUIDFromBytes(file.path.toByteArray()).toString())

    // What an index is of: another version of the file, or of the index, is no longer it. The names of files hold no line's end.
    private fun mark(file: File, said: String) = "$VERSION\n${file.length()}\n${file.lastModified()}\n${file.path}\n$said"

    private fun known(file: File): PlaceSource? {
        val about = File(index(file).path + ABOUT)
        val said = runCatching { about.readText() }.getOrNull()?.takeIf { it.startsWith(mark(file, "")) }?.substringAfterLast('\n') ?: return null
        val count = said.toIntOrNull()
        if (count != null) return if (index(file).isFile) PlaceSource(file, count, null) else null
        return PlaceSource(file, null, PlaceFiles.Wrong.entries.firstOrNull { it.name == said } ?: return null)
    }

    /**
     * Looks through [came], files just put into [folder]: a zip, as GeoNames
     * gives its files, is unpacked as far as there are names in it, and what is
     * of no use here goes again. The names of those that were.
     */
    internal fun sort(came: List<File>): List<String> = came.filterNot { file ->
        if (file.extension.lowercase() in KINDS) return@filterNot true
        val some = file.extension.equals("zip", ignoreCase = true) && runCatching { unpack(file) }.getOrDefault(false)
        file.delete()
        some
    }.map { it.name }

    // Whether anything in it was a file of names; what is half unpacked goes again.
    private fun unpack(zip: File): Boolean = ZipReader(zip).use { z ->
        val wanted = z.entries.filter { e -> val name = e.name.substringAfterLast('/'); name.substringAfterLast('.', "").lowercase() in KINDS && !name.startsWith(".") && !name.startsWith("readme", ignoreCase = true) }
        for (e in wanted) {
            // Under its own name, wherever in the zip it is.
            val name = e.name.substringAfterLast('/').substringAfterLast('\\')
            val to = generateSequence(1) { it + 1 }.map { File(folder, numbered(name, it)) }.first { !it.exists() }
            val part = File(to.path + ".part")
            try {
                z.open(e).use { from -> part.outputStream().use { from.copyTo(it) } }
                if (!part.renameTo(to)) throw IOException("cannot keep $name")
            } finally {
                part.delete()
            }
        }
        wanted.isNotEmpty()
    }

    /** The files there are, each with its index, made now where it has none; [doing] hears the file being gone through and how many names so far. */
    internal suspend fun sources(doing: (File, Int) -> Unit = { _, _ -> }): List<PlaceSource> = withContext(Dispatchers.IO) {
        lock.withLock {
            val files = files()
            keep.mkdirs()
            // The indexes of files that have gone, and what a phone that went off left half made.
            val wanted = files.flatMap { listOf(index(it), File(index(it).path + ABOUT)) }.toSet()
            keep.listFiles().orEmpty().filter { it !in wanted }.forEach { it.delete() }
            files.mapNotNull { file -> known(file) ?: make(file, doing) }
        }
    }

    // Null when the phone cannot read the file, or write the index, now: tried again the next time.
    private suspend fun make(file: File, doing: (File, Int) -> Unit): PlaceSource? {
        val context = coroutineContext
        val part = File(index(file).path + ".part")
        val before = mark(file, "")
        doing(file, 0)
        var n = 0
        val wrong = try {
            part.outputStream().buffered(1 shl 16).use { out ->
                val take = { place: PlaceName ->
                    PlaceIndex.write(out, place, pinyin)
                    if (++n % 5_000 == 0) {
                        context.ensureActive()
                        doing(file, n)
                    }
                }
                if (file.extension.equals("gpkg", ignoreCase = true)) PlaceTables.read(file, take) else file.inputStream().use { PlaceFiles.read(it, take) }
            }
            if (!part.renameTo(index(file))) return null
            null
        } catch (e: PlaceFiles.Unusable) {
            index(file).delete()
            e.wrong
        } catch (e: IOException) {
            return null
        } finally {
            part.delete()
        }
        // Still the file it was when this began.
        if (mark(file, "") == before) runCatching { File(index(file).path + ABOUT).writeText(before + (wrong?.name ?: n)) }
        return PlaceSource(file, n.takeIf { wrong == null }, wrong)
    }

    /** How many files can be searched, and how many are still to be gone through; that begins now, in the background. */
    internal suspend fun ready(): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val files = files().map(::known)
        val waiting = files.count { it == null }
        if (waiting > 0) background.launch { sources() }
        files.count { it?.count != null } to waiting
    }

    /** The [most] places that best fit [text], the nearest to [near] first among as good ones, in the files gone through so far. */
    internal suspend fun find(text: String, near: Pair<Double, Double>?, most: Int): List<PlaceIndex.Hit> = withContext(Dispatchers.IO) {
        val streams = files().filter { known(it)?.count != null }.mapNotNull { runCatching { index(it).inputStream() }.getOrNull() }
        try {
            val context = coroutineContext
            PlaceIndex.find(streams, text, near, most) { context.isActive }.also { context.ensureActive() }
        } finally {
            streams.forEach { it.close() }
        }
    }

    companion object {
        const val FOLDER = "地名"
        private val KINDS = setOf("csv", "txt", "tsv", "gpkg")
        private const val ABOUT = ".about"
        private const val VERSION = 1
        private const val DEEPEST = 3
    }
}

/** Finding places by name as an action, for the search page, the AI, plugins and MCP. */
class PlaceActions(private val names: PlaceNames) {
    val actions: List<Action> = listOf(
        object : Action {
            override val spec = ActionSpec(
                FIND, "Find place names",
                "Finds places by [text], a name or part of it, or the first letters or whole of its pinyin (hs or huashan for 华山), in the place-name files the user keeps in the folder ${PlaceNames.FOLDER} of the GeoCrew folder. " +
                    "Gives at most [most] (20 unless said) in WGS 84 degrees, the best fit first and among as good ones the nearest to [near] (longitude, latitude); files is how many files were searched, waiting how many are being gone through for the first time: ask again in a while",
                Json.parseToJsonElement(
                    """{"type": "object", "additionalProperties": false, "required": ["text"], "properties": {"text": {"type": "string", "minLength": 1},
                        "near": {"type": "array", "items": {"type": "number"}, "minItems": 2, "maxItems": 2}, "most": {"type": "integer", "minimum": 1, "maximum": 100}}}""",
                ).jsonObject,
                Risk.VIEW, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement("""{"text": "华山", "near": [110.1, 34.5]}""").jsonObject),
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                val (files, waiting) = names.ready()
                val near = (params["near"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
                val hits = names.find((params["text"] as? JsonPrimitive)?.contentOrNull.orEmpty(), near, (params["most"] as? JsonPrimitive)?.intOrNull ?: 20)
                return ActionResult.Done(
                    buildJsonObject {
                        put("files", files)
                        if (waiting > 0) put("waiting", waiting)
                        putJsonArray("places") {
                            for ((place, _) in hits) addJsonObject {
                                put("name", place.name)
                                put("longitude", place.longitude)
                                put("latitude", place.latitude)
                                if (place.kind.isNotEmpty()) put("kind", place.kind)
                            }
                        }
                    },
                )
            }
        },
    )

    companion object {
        const val FIND = "place.find"
    }
}
