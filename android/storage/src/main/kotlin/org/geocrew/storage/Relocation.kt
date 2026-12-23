package org.geocrew.storage

import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.VectorDataset

/**
 * The GeoCrew folder [from] moved to [to]: from the app's own files, which go
 * with the app when it is uninstalled, to the phone's shared storage (ADR
 * 0002), for a user who gave the files permission late. In two steps, so that
 * at no moment is a project in neither place:
 *
 * 1. [copy] copies everything, and says so in a note in [from] as its very last
 *    act. Until the note is there nothing has happened: [from] is as it was.
 * 2. [finish], once nothing uses [from] any more, deletes there what the note
 *    says was copied, and nothing else. Or [stay], when the app has to go on
 *    in [from] after all.
 *
 * What is in [to] already stays as it is: a project, or a file, whose name is
 * taken there gets a number ("测区 2").
 */
class Relocation(
    private val from: File,
    private val to: File,
    private val journals: File,
    private val freeSpace: (File) -> Long = { it.usableSpace },
) {
    // One file copied: its place in each folder, and what it was.
    private data class Moved(val from: String, val to: String, val bytes: Long, val modified: Long)

    /** Why it could not be done: [code] is one of the action's. */
    class Refused(val code: String, message: String) : IOException(message)

    private val note = File(from, NOTE)
    private val left = File(from, LEFT)
    private val staging = File(to, STAGING)

    /** Whether everything is copied and [from] only waits to be cleared ([finish]). */
    val copied: Boolean get() = note.isFile

    /** Copies all there is; the number of projects among it. Stopped ([LongWork]) or failed, it leaves nothing behind. */
    fun copy(): Int {
        clearStaging()
        clearLeft()
        val folders = entries()
        val moves = folders.flatMap { (source, target) ->
            source.walkTopDown().filter { it.isFile }.map { it to within(target, it.relativeTo(source).path, source.name) }.toList()
        }
        val total = moves.sumOf { it.first.length() }
        if (!to.isDirectory && !to.mkdirs()) throw Refused(NOT_WRITTEN, "cannot make $to")
        if (freeSpace(to) < total + SPARE) throw Refused(NO_SPACE, "$total bytes to copy, too little space in $to")
        val placed = ArrayList<File>()
        val newJournals = ArrayList<File>()
        try {
            // Folders with nothing in them too: a project's for photos, say.
            for ((source, target) in folders) source.walkTopDown().filter { it.isDirectory }
                .forEach { File(staging, within(target, it.relativeTo(source).path, source.name)).mkdirs() }
            val files = moves.mapIndexed { i, (source, target) ->
                LongWork.at(i, moves.size)
                val modified = source.lastModified()
                val bytes = source.length()
                copyFile(source, File(staging, target))
                Moved(source.relativeTo(from).path, target, bytes, modified)
            }
            val targets = files.associate { it.from to it.to }
            val projects = folders.filter { it.first.parentFile == File(from, ProjectFormat.PROJECTS) && gpkg(File(staging, it.second)).isFile }
            for ((source, target) in projects) {
                LongWork.check()
                followRasters(gpkg(File(staging, target)), targets)
                copyJournal(source, target)?.let(newJournals::add)
            }
            // The times the files had: the home screen lists projects by them, and a raster's says whether it changed.
            for (f in files) File(staging, f.to).setLastModified(f.modified)
            LongWork.last()
            File(to, ".nomedia").createNewFile() // keeps field photos out of the gallery
            for ((_, target) in folders) {
                val place = File(to, target)
                place.parentFile!!.mkdirs()
                if (place.exists() || !File(staging, target).renameTo(place)) throw Refused(NOT_WRITTEN, "cannot put $place in place")
                placed.add(place)
            }
            val renamed = projects.map { (source, target) -> source.name to File(target).name }.filter { it.first != it.second }.toMap()
            val part = File(from, "$NOTE.part")
            part.writeText(noteOf(files, renamed).toString())
            if (!part.renameTo(note)) throw Refused(NOT_WRITTEN, "cannot write $note")
            return projects.size
        } catch (e: Throwable) {
            for (f in placed + newJournals) f.deleteRecursively()
            throw e
        } finally {
            clearStaging()
        }
    }

    /**
     * Deletes from [from] each file that was copied, still is what was copied,
     * and has its copy in [to]; then the folders left empty, and the note.
     * [onRenamed] first hears which projects have other names now. Does
     * nothing when nothing is copied. Can be done again when cut short.
     */
    fun finish(onRenamed: (old: String, new: String) -> Unit = { _, _ -> }) {
        if (!copied) return
        val (files, renamed) = runCatching { read(Json.parseToJsonElement(note.readText()).jsonObject) }.getOrElse {
            Log.w("GeoCrew", "the note of the copied files cannot be read: they stay", it)
            return
        }
        renamed.forEach(onRenamed)
        // The projects' own files first: a team's project found in both places would be taken for a copy (ADR 0008).
        for (f in files.sortedBy { if (it.from.endsWith(".gpkg")) 0 else 1 }) {
            val old = File(from, f.from)
            if (old.length() == f.bytes && old.lastModified() == f.modified && File(to, f.to).isFile) old.delete()
        }
        // An empty folder goes; one with something in it stays, as delete() refuses.
        from.walkBottomUp().filter { it.isDirectory && it != from }.forEach { it.delete() }
        note.delete()
    }

    /**
     * Goes on in [from], the files permission having been taken away again before the app started anew: the note is one
     * no longer, so that what is done there from now on is not left behind by a later [finish]. The copies in [to] stay
     * until everything is copied again.
     */
    fun stay() {
        if (!note.renameTo(left)) note.delete()
    }

    // Deletes the copies [stay] left in [to], where nothing has been done to them and what they are of is still in [from]:
    // beside a newer copy, a team's project of before would be taken for the project itself (ADR 0008). A project goes whole or not at all.
    private fun clearLeft() {
        if (!left.isFile) return
        val files = runCatching { read(Json.parseToJsonElement(left.readText()).jsonObject).first }.getOrElse {
            Log.w("GeoCrew", "the note of the copies left cannot be read: they stay", it)
            emptyList()
        }
        fun original(f: Moved) = File(from, f.from).isFile
        // A project's file may have been written once more while it was copied ([followRasters]): its time says enough.
        val untouched = files.filter { f -> File(to, f.to).let { it.isFile && it.lastModified() == f.modified && (it.length() == f.bytes || it.extension == "gpkg") } }.mapTo(HashSet()) { it.to }
        for ((project, own) in files.groupBy { f -> f.to.split('/').takeIf { it.size > 2 && it[0] == ProjectFormat.PROJECTS }?.let { "${it[0]}/${it[1]}" } }) {
            if (project == null) {
                for (f in own) if (f.to in untouched && original(f)) File(to, f.to).delete()
                continue
            }
            val folder = File(to, project)
            val whole = folder.walkTopDown().filter { it.isFile }.all { it.relativeTo(to).path in untouched }
            if (whole && own.any { it.to == "$project/${folder.name}.gpkg" && original(it) }) folder.deleteRecursively()
        }
        left.delete()
    }

    // What the note says: the files copied, and the projects that got a number, by the names they had.
    private fun noteOf(files: List<Moved>, renamed: Map<String, String>): JsonObject = buildJsonObject {
        putJsonArray("files") {
            for (f in files) addJsonObject { put("from", f.from); put("to", f.to); put("bytes", f.bytes); put("modified", f.modified) }
        }
        put("renamed", JsonObject(renamed.mapValues { JsonPrimitive(it.value) }))
    }

    private fun read(o: JsonObject): Pair<List<Moved>, Map<String, String>> {
        fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
        return o.getValue("files").jsonArray.map { it.jsonObject }.map { Moved(it.text("from"), it.text("to"), it.text("bytes").toLong(), it.text("modified").toLong()) } to
            o.getValue("renamed").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }

    /** Deletes what a copy cut short by the app's end left in [to]. */
    fun clearStaging() {
        staging.deleteRecursively()
    }

    // Each thing to move whole, with its place under [to]: the projects, what is in the folders of exports and imports, and whatever else is in [from].
    private fun entries(): List<Pair<File, String>> {
        val shared = listOf(ProjectFormat.PROJECTS, Projects.EXPORTS, Projects.IMPORTS)
        val others = from.listFiles().orEmpty().filter { it.name !in shared && !it.name.startsWith(NOTE) && it.name != ".nomedia" }
        return shared.flatMap { place(it, File(from, it).listFiles().orEmpty().toList()) } + place("", others)
    }

    // [things] with their places in [folder] of [to]. Files of one name but for the ending (a Shapefile's, a raster and what goes with it) get one number together.
    private fun place(folder: String, things: List<File>): List<Pair<File, String>> {
        // The shared storage takes "A" and "a" for one name.
        val taken = File(to, folder).list().orEmpty().map { it.lowercase() }.toHashSet()
        fun stem(name: String) = if (folder == ProjectFormat.PROJECTS) name else name.substring(0, name.indexOf('.', 1).takeIf { it > 0 } ?: name.length)
        return things.sortedBy { it.name }.groupBy { stem(it.name) }.flatMap { (stem, group) ->
            val number = generateSequence(1) { it + 1 }.first { n -> group.none { numbered(it.name, stem, n).lowercase() in taken } }
            group.map { f ->
                val name = numbered(f.name, stem, number)
                taken.add(name.lowercase())
                f to if (folder.isEmpty()) name else "$folder/$name"
            }
        }
    }

    private fun numbered(name: String, stem: String, n: Int) = if (n == 1) name else "$stem $n" + name.removePrefix(stem)

    // Where [inside], a path in the folder that was called [old] ("" for a file by itself), goes in [target]; a project's file goes by its folder's name.
    private fun within(target: String, inside: String, old: String): String {
        if (inside.isEmpty()) return target
        val name = File(target).name
        val project = target.startsWith(ProjectFormat.PROJECTS + "/") && name != old
        return "$target/" + if (project && inside.startsWith("$old.gpkg")) name + inside.removePrefix(old) else inside
    }

    private fun gpkg(folder: File) = File(folder, "${folder.name}.gpkg")

    // Looks whether to stop each megabyte, and is on the disk when it returns: the original goes one day.
    private fun copyFile(source: File, target: File) {
        target.parentFile!!.mkdirs()
        val buffer = ByteArray(1 shl 20)
        var written = 0L
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { out ->
                while (true) {
                    LongWork.check()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    written += n
                }
                out.fd.sync()
            }
        }
        if (written != source.length() || target.length() != written) throw Refused(NOT_WRITTEN, "$source changed while it was copied")
    }

    // The rasters a project keeps by their whole paths (those outside its folder) are looked for where they are now, when they moved along.
    private fun followRasters(file: File, targets: Map<String, String>) {
        try {
            val old = from.canonicalPath + "/"
            val moved = VectorDataset.open(file.path, update = false, wal = false).use { ds ->
                if (rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.RASTERS_TABLE}'").isEmpty()) return
                rows(ds, "SELECT id, path FROM ${ProjectFormat.RASTERS_TABLE}").mapNotNull { row ->
                    val path = row["path"]?.takeIf { it.startsWith(old) } ?: return@mapNotNull null
                    targets[path.removePrefix(old)]?.let { row.getValue("id")!! to File(to, it).canonicalPath }
                }
            }
            if (moved.isEmpty()) return
            VectorDataset.open(file.path, update = true, wal = true).use { ds ->
                for ((id, path) in moved) ds.sql("UPDATE ${ProjectFormat.RASTERS_TABLE} SET path = ${quote(path)} WHERE id = ${quote(id)}")
            }
        } catch (stopped: LongWork.Stopped) {
            throw stopped
        } catch (e: Exception) {
            // A damaged project moves as it is.
            Log.w("GeoCrew", "cannot read the rasters of $file", e)
        }
    }

    // The unsaved edits of the project that was in [source] go by where its file is: copied for the place it goes to. The copy, when there are any.
    private fun copyJournal(source: File, target: String): File? {
        val id = Projects.idIn(gpkg(File(staging, target))) ?: return null
        val old = File(journals, Projects.journalName(id, gpkg(source)))
        if (!old.isDirectory) return null
        val new = File(journals, Projects.journalName(id, gpkg(File(to, target))))
        new.deleteRecursively()
        if (!old.copyRecursively(new)) throw Refused(NOT_WRITTEN, "cannot copy the unsaved edits of ${source.name}")
        return new
    }

    /** [copy] as the action [ID], for the user alone, with no project open; [ready] says whether [to] may be written to. */
    fun action(workspace: Workspace, ready: () -> Boolean): Action = object : Action {
        override val spec = ActionSpec(
            ID, "Move projects to shared storage",
            "Copies the whole GeoCrew folder from the app's own files to the phone's shared storage; the app then has to be opened again",
            Json.parseToJsonElement("""{"type": "object", "properties": {}, "additionalProperties": false}""") as JsonObject,
            Risk.SETTINGS, Stability.INTERNAL,
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            if (!ready()) return ActionResult.Failed(NO_ACCESS, "the shared storage may not be written to")
            if (workspace.current != null) return ActionResult.Failed(PROJECT_OPEN, "a project is open")
            return try {
                val n = copy()
                ActionResult.Done(buildJsonObject { put("moved", n) })
            } catch (e: Refused) {
                ActionResult.Failed(e.code, e.message.orEmpty())
            } catch (e: IOException) {
                ActionResult.Failed(NOT_WRITTEN, e.message ?: e.toString())
            }
        }
    }

    companion object {
        const val ID = "project.relocate"

        /** The files permission is not given. */
        const val NO_ACCESS = "no_access"
        const val PROJECT_OPEN = "project_open"
        const val NO_SPACE = "no_space"

        /** A file could not be copied or put in its place. */
        const val NOT_WRITTEN = "not_written"

        private const val NOTE = ".moved"
        private const val LEFT = ".moved.left"
        private const val STAGING = ".moving"

        // Left free besides, as the system needs some.
        private const val SPARE = 100_000_000L
    }
}
