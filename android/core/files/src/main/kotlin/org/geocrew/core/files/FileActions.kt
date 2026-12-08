package org.geocrew.core.files

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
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
) {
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
            RENAME, "Rename file", "Renames the file or folder at [path] to [name], in the same folder; a name already there is refused",
            Risk.EDIT, NAMED_PARAMS, """{"path": "/storage/emulated/0/GeoCrew/导出/a.kml", "name": "b.kml"}""",
        ) { caller, p ->
            val file = changeable(caller, p.text("path"))
            val name = checkName(p.text("name"))
            val renamed = File(file.parentFile, name)
            if (name == file.name) return@FileAction ActionResult.Done(buildJsonObject { put("path", file.path) })
            // Shared storage ignores case: a name that differs only in case is the same file, renamed by way of another name.
            val caseOnly = name.equals(file.name, ignoreCase = true)
            if (!caseOnly && renamed.exists()) refuse(EXISTS, "${renamed.path} is there already")
            val moved = if (caseOnly) {
                val between = free(file.parentFile, ".$name.renaming")
                file.renameTo(between) && between.renameTo(renamed)
            } else {
                file.renameTo(renamed)
            }
            if (!moved) refuse(FAILED, "${file.path} could not be renamed")
            ActionResult.Done(buildJsonObject { put("path", renamed.path) })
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
            // Within one storage a rename moves it at once; across storages it is copied, then the original deleted.
            if (!file.renameTo(moved)) {
                if (!file.copyRecursively(moved)) refuse(FAILED, "${file.path} could not be moved")
                if (!file.deleteRecursively()) refuse(FAILED, "${file.path} was copied to ${moved.path} but could not be deleted")
            }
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
                "(a (2).zip when taken); names inside are kept in UTF-8. The open project's files are not zipped while it is open",
            Risk.EDIT, ZIP_PARAMS, """{"paths": ["/storage/emulated/0/GeoCrew/导出/点.shp", "/storage/emulated/0/GeoCrew/导出/点.dbf"]}""",
        ) { caller, p ->
            val files = (p["paths"] as? JsonArray).orEmpty().map { resolve(caller, (it as? JsonPrimitive)?.contentOrNull) }
            if (files.isEmpty()) refuse(NOT_FOUND, "no files given")
            files.firstOrNull { !it.exists() }?.let { refuse(NOT_FOUND, "${it.path} is not there") }
            val folder = files.first().parentFile ?: refuse(PROTECTED, "${files.first().path} has no folder")
            if (files.any { it.parentFile != folder }) refuse(OUTSIDE, "the files are not all in ${folder.path}")
            busy()?.canonicalFile?.let { open ->
                files.firstOrNull { within(it, open) || within(open, it) }?.let { refuse(BUSY, "${it.path} belongs to the open project") }
            }
            val first = files.first()
            val zip = free(folder, (if (first.isDirectory) first.name else first.nameWithoutExtension.ifEmpty { first.name }) + ".zip")
            try {
                ZipOutputStream(zip.outputStream().buffered()).use { out ->
                    for (file in files.distinct()) {
                        file.walkTopDown().forEach { f ->
                            val name = f.relativeTo(folder).invariantSeparatorsPath + if (f.isDirectory) "/" else ""
                            out.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
                            if (f.isFile) f.inputStream().use { it.copyTo(out) }
                            out.closeEntry()
                        }
                    }
                }
            } catch (e: IOException) {
                zip.delete()
                refuse(FAILED, "${zip.path} could not be written: ${e.message}")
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
            busy()?.canonicalFile?.let { open ->
                if (within(folder, open)) refuse(BUSY, "${folder.path} belongs to the open project")
            }
            val names = ZipNames.of(zip) ?: refuse(UNREADABLE, "${zip.path} is not a zip that can be read")
            val into = free(folder, zip.nameWithoutExtension.ifEmpty { zip.name }).canonicalFile
            // What may be written: the free space less a reserve, so a zip bomb cannot fill the phone.
            val room = freeSpace(folder) - unzipReserve
            var skipped = 0
            try {
                ZipFile(zip, names).use { z ->
                    // First as the zip says: its entries and their sizes.
                    val entries = z.entries().toList()
                    if (entries.size > unzipMaxEntries) refuse(TOO_LARGE, "${zip.path} holds ${entries.size} entries, over $unzipMaxEntries")
                    val said = entries.filter { safe(File(into, it.name).canonicalFile, into) }.sumOf { it.size.coerceAtLeast(0) }
                    if (said > room) refuse(TOO_LARGE, "${zip.path} holds $said bytes, over the $room there is room for")
                    // Then as it is written: the sizes it says may be false.
                    var written = 0L
                    for (entry in entries) {
                        val target = File(into, entry.name).canonicalFile
                        // A name with ".." or starting with "/" would write elsewhere: it is not taken out, and is counted.
                        if (!within(target, into)) {
                            skipped++
                            continue
                        }
                        if (target == into) continue
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            z.getInputStream(entry).use { input ->
                                target.outputStream().use { out ->
                                    val buffer = ByteArray(BUFFER)
                                    while (true) {
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        written += n
                                        if (written > room) refuse(TOO_LARGE, "${zip.path} unpacks to more than the $room bytes there is room for")
                                        out.write(buffer, 0, n)
                                    }
                                }
                            }
                            if (entry.time >= 0) target.setLastModified(entry.time)
                        }
                    }
                }
            } catch (e: Refused) {
                into.deleteRecursively()
                throw e
            } catch (e: IOException) {
                into.deleteRecursively()
                refuse(FAILED, "${zip.path} could not be unzipped: ${e.message}")
            }
            into.mkdirs()
            ActionResult.Done(buildJsonObject { put("path", into.path); put("skipped", skipped) })
        },
    )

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
        return file
    }

    // Folder [to], into which [file] may go: not the file itself, nor a folder inside it.
    private fun destination(caller: Caller, file: File, to: String?): File {
        val into = resolve(caller, to)
        if (!into.isDirectory) refuse(NOT_FOUND, "${into.path} is not a folder")
        if (within(into, file)) refuse(INSIDE, "${file.path} cannot go into itself")
        return into
    }

    // Whether an entry unzipped to [target] stays inside [into].
    private fun safe(target: File, into: File) = within(target, into) && target != into

    private fun within(file: File, folder: File) = file == folder || file.path.startsWith(folder.path.trimEnd(File.separatorChar) + File.separator)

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

        /** What unzipping leaves free at least, and the most entries a zip it takes out may have. */
        const val UNZIP_RESERVE = 200L * 1024 * 1024
        const val UNZIP_MAX_ENTRIES = 20_000
        private const val BUFFER = 64 * 1024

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
