package org.geocrew.core.files

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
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

/**
 * The built-in file manager's actions (ADR 0011): list a folder, make one,
 * rename, copy, move or delete files and folders, and zip or unzip them. The user reaches all of
 * [top] (the phone's shared storage with all-files access, else the GeoCrew
 * folder itself); the AI, plugins and MCP only [geocrew]. Nothing inside the
 * folder [busy] gives (the open project's) is renamed, moved or deleted, nor
 * a folder holding it, nor [top] or [geocrew] themselves.
 *
 * Zipping and unzipping, which can take minutes, write with the registry's
 * lock let go ([aside]), so other actions run meanwhile, and can be stopped
 * ([watch]). What they read and write stays put till they are done; what
 * changed in other ways meanwhile, or belongs to a project opened since, is
 * looked at once the lock is held again, before the result gets its name.
 */
class FileActions(
    private val geocrew: File,
    private val top: () -> File,
    private val busy: () -> File?,
    private val probe: (suspend (File) -> JsonObject)? = null,
    // What unzipping may take: the free space where it goes less [unzipReserve] bytes, and [unzipMaxEntries] entries.
    private val unzipReserve: Long = UNZIP_RESERVE,
    private val unzipMaxEntries: Int = UNZIP_MAX_ENTRIES,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val aside: Aside = Aside.DIRECT,
    private val watch: PackWatch = PackWatch.NONE,
    // Told that a project's file, or any GeoPackage renamed by itself, is somewhere else now: its unsaved edits go by where it is.
    private val renamed: (from: File, to: File) -> Unit = { _, _ -> },
) {
    // A zip being written or taken out: the [part] it goes into, and the files it [reads]. Looked at with the lock held.
    private class Job(val part: File, val reads: List<File>)

    private val jobs = ArrayList<Job>()

    val actions: List<Action> = listOf(
        FileAction(
            LIST, "List folder",
            "The files and folders in a folder (the GeoCrew folder by default): folders first, then by name, digits by value; " +
                "each with its path, size in bytes, last change (ms since 1970), kind (folder, vector, raster, image, archive, " +
                "document, other) and, for a folder, how many items it holds. Hidden ones (starting with a dot) only when asked",
            Risk.VIEW, LIST_PARAMS, """{"path": "/storage/emulated/0/GeoCrew"}""",
        ) { caller, p ->
            val folder = resolve(caller, p.text("path"))
            if (!folder.isDirectory) refuse(NOT_FOUND, "${folder.path} is not a folder")
            val hidden = (p["hidden"] as? JsonPrimitive)?.booleanOrNull == true
            val shown = { f: File -> hidden || !f.name.startsWith(".") }
            val children = folder.listFiles()?.filter(shown) ?: refuse(UNREADABLE, "${folder.path} cannot be read")
            val sorted = children.sortedWith(compareBy<File> { !it.isDirectory }.thenBy(NaturalOrder) { it.name })
            ActionResult.Done(
                buildJsonObject {
                    put("path", folder.path)
                    put("parent", if (folder == reach(caller)) null else folder.parentFile?.path)
                    putJsonArray("entries") {
                        for (f in sorted) {
                            addJsonObject {
                                put("name", f.name)
                                put("path", f.path)
                                put("kind", FileKind.of(f).name.lowercase())
                                put("modified", f.lastModified())
                                if (f.isDirectory) put("items", f.listFiles()?.count(shown) ?: 0) else put("size", f.length())
                            }
                        }
                    }
                },
            )
        },
        FileAction(
            INFO, "File info",
            "What the file or folder at [path] holds: its size in bytes (a folder's, of everything in it, hidden files too), " +
                "how many files and folders are in it, its kind and last change (ms since 1970)",
            Risk.VIEW, PATH_PARAMS, """{"path": "/storage/emulated/0/GeoCrew/导出"}""",
        ) { caller, p ->
            val file = resolve(caller, p.text("path"))
            if (!file.exists()) refuse(NOT_FOUND, "${file.path} is not there")
            var size = if (file.isDirectory) 0L else file.length()
            var files = 0
            var folders = 0
            if (file.isDirectory) {
                for (f in file.walkTopDown().drop(1)) {
                    if (f.isDirectory) {
                        folders++
                    } else {
                        files++
                        size += f.length()
                    }
                }
            }
            ActionResult.Done(
                buildJsonObject {
                    put("path", file.path)
                    put("name", file.name)
                    put("kind", FileKind.of(file).name.lowercase())
                    put("modified", file.lastModified())
                    put("size", size)
                    put("files", files)
                    put("folders", folders)
                },
            )
        },
        FileAction(
            PROBE, "Probe file",
            "What GDAL makes of the file at [path], read in a process of its own so a broken file cannot stop the app (ADR 0003): " +
                "a raster's format, size, bands, CRS, pixel size and WGS84 extent, or vector data's layers with their geometry, " +
                "feature count and CRS. A file GDAL cannot read fails",
            Risk.VIEW, PATH_PARAMS, """{"path": "/storage/emulated/0/Download/影像.tif"}""",
        ) { caller, p ->
            val file = resolve(caller, p.text("path"))
            if (!file.exists()) refuse(NOT_FOUND, "${file.path} is not there")
            val read = probe ?: refuse(FAILED, "files cannot be probed here")
            ActionResult.Done(read(file))
        },
        FileAction(
            MAKE_FOLDER, "Make folder", "Makes folder [name] in folder [path]; a name already there is refused",
            Risk.EDIT, NAMED_PARAMS, """{"path": "/storage/emulated/0/GeoCrew", "name": "影像"}""",
        ) { caller, p ->
            val folder = resolve(caller, p.text("path"))
            val made = File(folder, checkName(p.text("name")))
            if (made.exists()) refuse(EXISTS, "${made.path} is there already")
            if (!made.mkdir()) refuse(FAILED, "${made.path} could not be made")
            ActionResult.Done(buildJsonObject { put("path", made.path) })
        },
        FileAction(
            RENAME, "Rename file",
            "Renames the file or folder at [path] to [name], in the same folder; a name already there is refused. A project's " +
                "folder takes its file along (name/name.gpkg), so the project goes by the new name",
            Risk.EDIT, NAMED_PARAMS, """{"path": "/storage/emulated/0/GeoCrew/导出/a.kml", "name": "b.kml"}""",
        ) { caller, p ->
            val file = changeable(caller, p.text("path"))
            val name = checkName(p.text("name"))
            val to = File(file.parentFile, name)
            if (name == file.name) return@FileAction ActionResult.Done(buildJsonObject { put("path", file.path) })
            if (!sameFile(file, to) && to.exists()) refuse(EXISTS, "${to.path} is there already")
            val packages = packagesIn(file)
            if (!renameWhole(file, to)) refuse(FAILED, "${file.path} could not be renamed")
            tell(packages, file, to)
            ActionResult.Done(buildJsonObject { put("path", to.path) })
        },
        FileAction(
            COPY, "Copy file", "Copies the file or folder at [path] into folder [to]; a name already there gets a number, as a (2).kml. The open project's files are not copied while it is open",
            Risk.EDIT, MOVE_PARAMS, """{"path": "/storage/emulated/0/Download/影像.tif", "to": "/storage/emulated/0/GeoCrew"}""",
        ) { caller, p ->
            val file = resolve(caller, p.text("path"))
            if (!file.exists()) refuse(NOT_FOUND, "${file.path} is not there")
            // An open project's GeoPackage keeps saved edits in its -wal file for a while: a copy of it would miss them.
            busy()?.canonicalFile?.let { open ->
                if (within(file, open) || within(open, file)) refuse(BUSY, "${file.path} belongs to the open project")
            }
            val into = destination(caller, file, p.text("to"))
            val copy = free(into, file.name)
            if (!file.copyRecursively(copy)) refuse(FAILED, "${file.path} could not be copied")
            ActionResult.Done(buildJsonObject { put("path", copy.path) })
        },
        FileAction(
            MOVE, "Move file", "Moves the file or folder at [path] into folder [to]; a name already there gets a number, as a (2).kml",
            Risk.EDIT, MOVE_PARAMS, """{"path": "/storage/emulated/0/Download/影像.tif", "to": "/storage/emulated/0/GeoCrew"}""",
        ) { caller, p ->
            val file = changeable(caller, p.text("path"))
            val into = destination(caller, file, p.text("to"))
            if (into == file.parentFile) return@FileAction ActionResult.Done(buildJsonObject { put("path", file.path) })
            val moved = free(into, file.name)
            val packages = packagesIn(file)
            // Within one storage a rename moves it at once; across storages it is copied, then the original deleted.
            if (!renameWhole(file, moved)) {
                val beside = beside(file, moved)
                if (!file.copyRecursively(moved) || beside.any { (from, to) -> !from.copyRecursively(to) }) refuse(FAILED, "${file.path} could not be moved")
                if (!projectFileTakesName(moved, file.name)) refuse(FAILED, "${file.path} was copied to ${moved.path}, but the project in it could not be renamed")
                if (!file.deleteRecursively() || beside.any { (from, _) -> !from.delete() }) refuse(FAILED, "${file.path} was copied to ${moved.path} but could not be deleted")
            }
            tell(packages, file, moved)
            ActionResult.Done(buildJsonObject { put("path", moved.path) })
        },
        FileAction(
            DELETE, "Delete file", "Deletes the file or folder at [path], a folder with everything in it; it cannot be undone",
            Risk.DELETE, PATH_PARAMS, """{"path": "/storage/emulated/0/GeoCrew/导出/a.kml"}""",
        ) { caller, p ->
            val file = changeable(caller, p.text("path"))
            if (!file.deleteRecursively()) refuse(FAILED, "${file.path} could not be deleted in full")
            ActionResult.Done(buildJsonObject { put("path", file.parentFile?.path) })
        },
        FileAction(
            ZIP, "Zip files",
            "Puts the files and folders at [paths], all in one folder, into a new zip there, named after the first of them " +
                "(a (2).zip when taken); names inside are kept in UTF-8. The open project's files are not zipped while it is open. Other " +
                "actions run meanwhile; changed: the files were changed before it was done, and nothing is made",
            Risk.EDIT, ZIP_PARAMS, """{"paths": ["/storage/emulated/0/GeoCrew/导出/点.shp", "/storage/emulated/0/GeoCrew/导出/点.dbf"]}""",
        ) { caller, p ->
            val files = (p["paths"] as? JsonArray).orEmpty().map { resolve(caller, (it as? JsonPrimitive)?.contentOrNull) }
            if (files.isEmpty()) refuse(NOT_FOUND, "no files given")
            files.firstOrNull { !it.exists() }?.let { refuse(NOT_FOUND, "${it.path} is not there") }
            val folder = files.first().parentFile ?: refuse(PROTECTED, "${files.first().path} has no folder")
            if (files.any { it.parentFile != folder }) refuse(OUTSIDE, "the files are not all in ${folder.path}")
            val first = files.first()
            val name = (if (first.isDirectory) first.name else first.nameWithoutExtension.ifEmpty { first.name }) + ".zip"
            fun free() {
                val open = busy()?.canonicalFile ?: return
                files.firstOrNull { within(it, open) || within(open, it) }?.let { refuse(BUSY, "${it.path} belongs to the open project") }
            }
            free()
            val before = Packing.state(files)
            val zip = packing(folder, "zip", files, name, write = { part -> Packing.zip(files, folder, part, watch) }) {
                free()
                if (Packing.state(files) != before) refuse(CHANGED, "files were changed while they were zipped")
            }
            ActionResult.Done(buildJsonObject { put("path", zip.path) })
        },
        FileAction(
            UNZIP, "Unzip file",
            "Takes out what the zip at [path] holds into a new folder beside it, named after it (a (2) when taken). Names " +
                "written in GBK, as by older Chinese software, are read as such. Nothing is written outside that folder: entries " +
                "whose names would lead out of it are left out, and counted (skipped). too_large: what it holds would leave less " +
                "than 200 MB free, or it has over 20,000 entries; found while writing too, and nothing of it is left then",
            Risk.EDIT, PATH_PARAMS, """{"path": "/storage/emulated/0/Download/WeiXin/图层.zip"}""",
        ) { caller, p ->
            val zip = resolve(caller, p.text("path"))
            if (!zip.isFile) refuse(NOT_FOUND, "${zip.path} is not there")
            val folder = zip.parentFile ?: refuse(PROTECTED, "${zip.path} has no folder")
            fun free() {
                val open = busy()?.canonicalFile ?: return
                if (within(folder, open)) refuse(BUSY, "${folder.path} belongs to the open project")
            }
            free()
            // What may be written: the free space less a reserve, so a zip bomb cannot fill the phone.
            val room = freeSpace(folder) - unzipReserve
            var skipped = 0
            val into = packing(folder, "unzip", listOf(zip), zip.nameWithoutExtension.ifEmpty { zip.name }, write = { part ->
                val reader = try {
                    ZipReader(zip)
                } catch (e: IOException) {
                    refuse(UNREADABLE, "${zip.path} is not a zip that can be read: ${e.message}")
                }
                reader.use { z ->
                    if (!z.namesRead) refuse(UNREADABLE, "the names in ${zip.path} are in no encoding known here")
                    z.entries.firstOrNull { !it.readable }?.let { refuse(UNREADABLE, "${it.name} in ${zip.path} has a password, or is packed in a way not known here") }
                    skipped = Packing.unzip(z, part, room, unzipMaxEntries, watch)
                }
            }) { free() }
            ActionResult.Done(buildJsonObject { put("path", into.path); put("skipped", skipped) })
        },
    )

    /**
     * What [write] writes, with the lock let go, into a part in [folder] made
     * for it ([kind] says for what), then named [name] there, or numbered when
     * that is taken by then. [check] looks, with the lock held again, whether
     * it may still be. Whatever stops it, the part goes, as do those left by a
     * run the app was stopped in.
     */
    private fun packing(folder: File, kind: String, reads: List<File>, name: String, write: (File) -> Unit, check: () -> Unit): File {
        val left = Packing.leftovers(folder, jobs.map { it.part })
        val job = Job(Packing.part(folder, kind), reads)
        jobs += job
        var whole = false
        try {
            aside.aside {
                left.forEach { it.deleteRecursively() }
                try {
                    write(job.part)
                } catch (e: TooMuch) {
                    refuse(TOO_LARGE, e.message.orEmpty())
                } catch (e: IOException) {
                    if (!folder.isDirectory) refuse(NOT_FOUND, "${folder.path} is not there any more")
                    refuse(FAILED, "${File(folder, name).path} could not be written: ${e.message}")
                }
            }
            check()
            // The folder or the part may have gone by another app's hand.
            if (!job.part.exists()) refuse(NOT_FOUND, "${folder.path} is not there any more")
            watch.last()
            val made = free(folder, name)
            whole = job.part.renameTo(made)
            if (!whole) refuse(FAILED, "${made.path} could not be made")
            return made
        } finally {
            try {
                if (!whole) aside.aside { job.part.deleteRecursively() }
            } finally {
                jobs -= job
            }
        }
    }

    // What the caller may reach: the user all of the storage, others the GeoCrew folder.
    private fun reach(caller: Caller): File = (if (caller == Caller.USER) top() else geocrew).canonicalFile

    // [path] as a file the caller may reach, with ".." and links resolved: the GeoCrew folder when there is none,
    // and a relative path is taken from there.
    private fun resolve(caller: Caller, path: String?): File {
        val base = reach(caller)
        val file = when {
            path.isNullOrBlank() -> geocrew.canonicalFile
            File(path).isAbsolute -> File(path).canonicalFile
            else -> File(geocrew, path).canonicalFile
        }
        if (!within(file, base)) refuse(OUTSIDE, "$path is outside ${base.path}")
        return file
    }

    // [path] as a file that may be renamed, moved or deleted.
    private fun changeable(caller: Caller, path: String?): File {
        val file = resolve(caller, path)
        if (!file.exists()) refuse(NOT_FOUND, "${file.path} is not there")
        if (file == reach(caller) || file == geocrew.canonicalFile) refuse(PROTECTED, "${file.path} stays")
        busy()?.canonicalFile?.let { open ->
            if (within(file, open) || within(open, file)) refuse(BUSY, "${file.path} belongs to the open project")
        }
        jobs.firstOrNull { job -> within(job.part, file) || job.reads.any { within(it, file) || within(file, it) } }
            ?.let { refuse(PACKING, "${file.path} is being zipped or unzipped") }
        return file
    }

    // Folder [to], into which [file] may go: not the file itself, nor a folder inside it.
    private fun destination(caller: Caller, file: File, to: String?): File {
        val into = resolve(caller, to)
        if (!into.isDirectory) refuse(NOT_FOUND, "${into.path} is not a folder")
        if (within(into, file)) refuse(INSIDE, "${file.path} cannot go into itself")
        return into
    }

    private fun within(file: File, folder: File) = Packing.within(file, folder)

    // Shared storage ignores case: a name that differs only in case is the same file.
    private fun sameFile(a: File, b: File) = a.parentFile == b.parentFile && a.name.equals(b.name, ignoreCase = true)

    // [file] as [to]; a change of case alone goes by way of another name.
    private fun renameOne(file: File, to: File): Boolean {
        if (!sameFile(file, to)) return file.renameTo(to)
        val between = free(file.parentFile, ".${to.name}.renaming")
        if (!file.renameTo(between)) return false
        if (between.renameTo(to)) return true
        between.renameTo(file)
        return false
    }

    // What SQLite keeps beside a GeoPackage, with the last edits in it when it was not closed properly: it goes by the file's name.
    private fun beside(file: File, to: File): List<Pair<File, File>> = if (!file.isFile || !isPackage(file)) {
        emptyList()
    } else {
        BESIDE.map { File(file.path + it) to File(to.path + it) }.filter { it.first.exists() }
    }

    private fun isPackage(file: File) = file.name.endsWith(PACKAGE, ignoreCase = true)

    // All of [renames], or none.
    private fun renameAll(renames: List<Pair<File, File>>): Boolean {
        val done = ArrayList<Pair<File, File>>()
        for ((from, to) in renames) {
            if (renameOne(from, to)) {
                done += from to to
            } else {
                done.asReversed().forEach { (a, b) -> renameOne(b, a) }
                return false
            }
        }
        return true
    }

    // A project is a folder with a file named like it (home lists no other): in [folder], which was named [was], that file takes
    // the folder's name, with what is beside it.
    private fun projectFileTakesName(folder: File, was: String, name: String = folder.name): Boolean {
        val file = File(folder, was + PACKAGE)
        if (was == name || !file.isFile) return true
        val to = File(folder, name + PACKAGE)
        if (!sameFile(file, to) && (to.exists() || BESIDE.any { File(to.path + it).exists() })) refuse(EXISTS, "${to.path} is there already")
        return renameAll(beside(file, to) + (file to to))
    }

    // [file] as [to], with what goes by its name. A project's file first, then its folder: stopped in between, the same rename again finishes it.
    private fun renameWhole(file: File, to: File): Boolean {
        val beside = beside(file, to)
        if (!sameFile(file, to)) beside.firstOrNull { it.second.exists() }?.let { refuse(EXISTS, "${it.second.path} is there already") }
        if (!file.isDirectory) return renameAll(beside + (file to to))
        if (!projectFileTakesName(file, file.name, to.name)) return false
        if (renameOne(file, to)) return true
        projectFileTakesName(file, to.name, file.name)
        return false
    }

    // The GeoPackages whose place a move of [file] changes: itself, or those of the projects in it, as paths from it.
    private fun packagesIn(file: File): List<String> = when {
        file.isFile -> if (isPackage(file)) listOf("") else emptyList()
        else -> file.walk().maxDepth(3).filter { it.isFile && it.name == it.parentFile.name + PACKAGE }.map { it.relativeTo(file).path }.toList()
    }

    private fun tell(packages: List<String>, from: File, to: File) {
        for (p in packages) {
            if (p.isEmpty()) {
                renamed(from, to)
            } else {
                renamed(File(from, p), if (p == from.name + PACKAGE) File(to, to.name + PACKAGE) else File(to, p))
            }
        }
    }

    // A name a file may have: something, no slash, not . or .., no space at either end, at most 255 characters.
    private fun checkName(name: String?): String {
        if (name.isNullOrEmpty() || name != name.trim() || name == "." || name == ".." || name.length > 255 || name.any { it == '/' || it == '\u0000' }) {
            refuse(BAD_NAME, "\"$name\" cannot name a file")
        }
        return name
    }

    // [name] in [folder], or the first of "a (2).kml", "a (3).kml", ... not taken.
    private fun free(folder: File, name: String): File {
        val first = File(folder, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return generateSequence(2) { it + 1 }.map { File(folder, "${name.substring(0, dot)} ($it)${name.substring(dot)}") }.first { !it.exists() }
    }

    private class Refused(val code: String, message: String) : Exception(message)

    private fun refuse(code: String, message: String): Nothing = throw Refused(code, message)

    private class FileAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        params: JsonObject,
        example: String,
        private val body: suspend (Caller, JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW, examples = listOf(schema(example)))

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult =
            try {
                body(caller, params)
            } catch (e: Refused) {
                ActionResult.Failed(e.code, e.message.orEmpty())
            }
    }

    companion object {
        private const val PACKAGE = ".gpkg"

        // The -shm is only an index of the -wal, but one left behind would be taken for another file's.
        private val BESIDE = listOf("-wal", "-shm", "-journal")

        const val LIST = "file.list"
        const val INFO = "file.info"
        const val PROBE = "file.probe"
        const val MAKE_FOLDER = "file.folder.make"
        const val RENAME = "file.rename"
        const val COPY = "file.copy"
        const val MOVE = "file.move"
        const val DELETE = "file.delete"
        const val ZIP = "file.zip"
        const val UNZIP = "file.unzip"

        /** Failure codes: a name already there, the open project's files, the storage or GeoCrew folder itself, and the rest. */
        const val EXISTS = "exists"
        const val BUSY = "busy"
        const val PROTECTED = "protected"
        const val OUTSIDE = "outside"
        const val NOT_FOUND = "not_found"
        const val UNREADABLE = "unreadable"
        const val INSIDE = "inside"
        const val BAD_NAME = "bad_name"
        const val FAILED = "failed"
        const val TOO_LARGE = "too_large"

        /** What is to be renamed, moved or deleted is being zipped, or unzipped. */
        const val PACKING = "packing"

        /** The files were changed while they were zipped, so the zip would hold them half old, half new. */
        const val CHANGED = "changed"

        /** What unzipping leaves free at least, and the most entries a zip it takes out may have. */
        const val UNZIP_RESERVE = 200L * 1024 * 1024
        const val UNZIP_MAX_ENTRIES = 20_000

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        private val LIST_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "properties": {"path": {"type": "string"}, "hidden": {"type": "boolean"}}}""",
        )
        private val PATH_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["path"], "properties": {"path": {"type": "string"}}}""",
        )
        private val NAMED_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["path", "name"], "properties": {"path": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val ZIP_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["paths"], "properties": {"paths": {"type": "array", "items": {"type": "string"}, "minItems": 1}}}""",
        )
        private val MOVE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["path", "to"], "properties": {"path": {"type": "string"}, "to": {"type": "string"}}}""",
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
