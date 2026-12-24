package org.geocrew.storage

import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.edit.EditTarget
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.FileJournal
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.edit.packedFeatures
import org.geocrew.core.edit.transaction
import org.geocrew.core.layers.LayerTree
import org.geocrew.core.layers.Place
import org.geocrew.core.layers.TreeNode
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.Beijing54
import org.geocrew.core.project.Filters
import org.geocrew.core.project.LayerForm
import org.geocrew.core.project.LayerTemplate
import org.geocrew.core.project.Limits
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Places
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.project.Templates
import org.geocrew.core.style.patternOf
import org.geocrew.core.sync.Level
import org.geocrew.nativelib.VectorDataset

/** A project whose file fails SQLite's check: opening it again will not help. */
class DamagedProject(message: String) : IllegalStateException(message)

/**
 * The projects in the GeoCrew folder [root] (ADR 0004; `/sdcard/GeoCrew` in the
 * app, ADR 0002), and the online projects of teams whose members keep nothing
 * on their phones under [online], in the app's own files (ADR 0018). Unsaved
 * edits are journalled under [journals], in the app's own files (ADR 0005).
 * Call [NativeData.setup] first.
 */
class Projects(private val root: File, private val journals: File, online: File? = null) {
    private val dir = File(root, ProjectFormat.PROJECTS)

    // Online projects: out of the user's folder, and of backups in the app.
    private val onlineDir = online?.let { File(it, ProjectFormat.PROJECTS) }

    // What the home screen shows of an online project that keeps rows while closed: its card's counts and picture, sealed
    // like the project (ADR 0018, 2026-11-29). Apart from the project's folder, which moves out whole when it stops being online.
    private val cardsDir = online?.let { File(it, CARDS) }
    private fun cardFile(name: String) = File(cardsDir, "$name.json" + Sealing.SUFFIX)
    private fun pictureFile(name: String) = File(cardsDir, "$name.jpg" + Sealing.SUFFIX)

    /** Where exported copies go, next to the projects. */
    val exports: File get() = File(root, EXPORTS)

    /** Run with an online project's id as it is put away: what else of it must not stay readable goes too (its chat, ADR 0022). */
    var onPutAway: (projectId: String) -> Unit = {}

    /** The names of the projects, in order, the online ones among them. */
    fun list(): List<String> = (namesIn(dir) + onlineDir?.let(::namesIn).orEmpty()).sorted()

    // The projects in [folder]: each a folder with its file, plain or sealed.
    private fun namesIn(folder: File): List<String> = folder.listFiles().orEmpty()
        .filter { it.isDirectory && (fileIn(it).isFile || File(fileIn(it).path + Sealing.SUFFIX).isFile) }.map { it.name }

    /** Whether project [name] is an online one, whose team's rows the phone keeps only while it is open (ADR 0018). */
    fun isOnline(name: String): Boolean = onlineDir != null && File(onlineDir, name).isDirectory

    /**
     * When project [name] last changed, in milliseconds since 1970. Its log
     * written ahead counts only while it holds changes: opening and closing a
     * project touches the log without changing anything. A sealed online
     * project counts from when it was put away.
     */
    fun modified(name: String): Long {
        val file = gpkg(name).takeIf { it.isFile } ?: File(gpkg(name).path + Sealing.SUFFIX)
        val wal = File(gpkg(name).path + "-wal")
        return maxOf(file.lastModified(), if (wal.length() > 0) wal.lastModified() else 0L)
    }

    /** What the project list shows of a project: its layers and features, the features by kind too; null when its file cannot be read. */
    data class Summary(
        val layers: Int,
        val features: Long,
        val bytes: Long,
        val created: String?,
        val points: Long = features, // generic geometry layers count only in the total
        val lines: Long = 0,
        val areas: Long = 0,
    )

    /**
     * Reads project [name] without opening it for editing: its layers, how many
     * features they have, its size and when it was made.
     */
    /**
     * What the card of online project [name] tells while it is closed, as it
     * was put away: null for one that keeps nothing, or none recorded yet.
     */
    fun card(name: String): Summary? = cardFile(name).takeIf { isOnline(name) && it.isFile }?.let { f ->
        runCatching {
            val o = Json.parseToJsonElement(String(Sealing.read(f), Charsets.UTF_8)).jsonObject
            fun n(key: String) = (o[key] as? JsonPrimitive)?.longOrNull ?: 0L
            Summary(n("layers").toInt(), n("features"), n("bytes"), (o["created"] as? JsonPrimitive)?.contentOrNull, n("points"), n("lines"), n("areas"))
        }.getOrNull()
    }

    /** The picture of online project [name]'s map for its card, as JPEG bytes; null when it may keep none, or has none yet. */
    fun cardPicture(name: String): ByteArray? =
        pictureFile(name).takeIf { isOnline(name) && it.isFile }?.let { runCatching { Sealing.read(it) }.getOrNull() }

    /**
     * [jpeg], a picture of online project [name]'s map as it was left,
     * sealed for its card, and deleted plain. Whether it may stay is told when
     * the project is put away, by what the member keeps.
     */
    fun keepCardPicture(name: String, jpeg: File) {
        try {
            if (isOnline(name) && cardsDir != null) Sealing.write(jpeg.readBytes(), pictureFile(name))
        } finally {
            jpeg.delete()
        }
    }

    private fun forgetCard(name: String) {
        cardFile(name).delete()
        pictureFile(name).delete()
    }

    /** The id project [name] was given when made, read without opening it; null when it cannot be read. */
    fun idOf(name: String): String? = idIn(gpkg(name))

    /**
     * [project] made a project of its own (ADR 0008, 19th supplement): a new
     * id, and none of a team's sync state, its data as it is. Opened again.
     */
    internal fun detach(project: Project): Project {
        project.unlink()
        project.data(Keeping::clear)
        project.data { ds -> ds.sql("UPDATE ${ProjectFormat.PROJECT_TABLE} SET value = ${quote(UUID.randomUUID().toString())} WHERE key = 'id'") }
        return reopen(project)
    }

    /**
     * Project [name] made of [project]'s snapshot of [day], in the GeoCrew
     * folder, as a project of its own (ADR 0008, 19th supplement): a team's
     * project is not put back in place. Opened.
     */
    internal fun fromSnapshot(project: Project, day: String, name: String): Project {
        val snapshot = File(project.snapshots, "$day.gpkg")
        require(SNAPSHOT_NAME.matches(snapshot.name) && snapshot.isFile) { "there is no snapshot $day" }
        ProjectFormat.nameProblem(name)?.let { throw IllegalArgumentException(it.message) }
        val folder = File(dir, name)
        require(!folder.exists() && onlineDir?.let { File(it, name).exists() } != true) { "there is already a project called $name" }
        check(folder.mkdirs()) { "cannot make the folder $folder" }
        snapshot.copyTo(File(folder, "$name.gpkg"))
        val made = detach(open(name, snapshot = false))
        // The snapshot holds no attachment files (they never change, so the project's own serve it in place): the
        // ones its attachments name come along from the project, those it still has.
        val named = made.data { AttachmentTables.files(it) }
        for ((file, type) in named) {
            val from = AttachmentFiles.fileOf(project.attachments, file, type)
            val to = AttachmentFiles.fileOf(made.attachments, file, type)
            if (from.isFile && !to.exists()) {
                check(made.attachments.isDirectory || made.attachments.mkdirs()) { "cannot make the folder ${made.attachments}" }
                // Under another name first: a copy cut short must not stand as the file.
                val part = File(to.path + ".part")
                from.copyTo(part, overwrite = true)
                check(part.renameTo(to)) { "cannot put $to in place" }
            }
        }
        return made
    }

    fun summary(name: String): Summary? = if (!gpkg(name).isFile) null else runCatching {
        VectorDataset.open(gpkg(name).path).use { ds ->
            val present = ds.layers.toSet()
            val layers = rows(ds, "SELECT table_name FROM ${ProjectFormat.LAYERS_TABLE}").mapNotNull { it["table_name"] }.filter { it in present }
            val kinds = rows(ds, "SELECT table_name, geometry_type_name FROM gpkg_geometry_columns").associate { it["table_name"] to it["geometry_type_name"].orEmpty() }
            val counts = layers.associateWith { rowCount(ds, it) }
            fun of(kind: String) = counts.filterKeys { kinds[it]?.contains(kind) == true }.values.sum()
            val points = of("POINT")
            val lines = of("LINE")
            val areas = of("POLYGON")
            val features = counts.values.sum()
            val created = rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = 'created'").firstOrNull()?.get("value")
            Summary(layers.size, features, gpkg(name).length() + File(gpkg(name).path + "-wal").length(), created, points, lines, areas)
        }
    }.getOrNull()

    /**
     * Makes project [name] and opens it. It starts empty: the user makes its
     * layers, the first when placing the first point. Each of [templates] gives
     * it a layer, its layer and field names in [language] ("zh" or "en";
     * English for any other). An [online] one goes into the app's own files
     * (ADR 0018).
     */
    fun create(name: String, templates: List<LayerTemplate> = emptyList(), language: String = "en", online: Boolean = false): Project {
        ProjectFormat.nameProblem(name)?.let { throw IllegalArgumentException(it.message) }
        require(!File(dir, name).exists() && onlineDir?.let { File(it, name).exists() } != true) { "there is already a project called $name" }
        val folder = if (online) File(checkNotNull(onlineDir) { "no place for online projects" }, name) else File(dir, name)
        if (!online) {
            root.mkdirs()
            File(root, ".nomedia").createNewFile() // keeps field photos out of the gallery
        }
        check(File(folder, ProjectFormat.ATTACHMENTS).mkdirs()) { "cannot make the folder $folder" }
        try {
            VectorDataset.create(gpkg(name).path).use { ds ->
                for (statement in ProjectFormat.SCHEMA) ds.sql(statement)
                val about = mapOf(
                    "format_version" to ProjectFormat.VERSION.toString(),
                    "id" to UUID.randomUUID().toString(),
                    "name" to name,
                    "created" to Instant.now().toString(),
                )
                for ((key, value) in about) ds.sql("INSERT INTO ${ProjectFormat.PROJECT_TABLE} VALUES (${quote(key)}, ${quote(value)})")
                for (template in templates) addLayer(ds, template.name(language), template.geometryType, template.crs, template.id, template.fields(language))
            }
        } catch (e: Throwable) {
            folder.deleteRecursively() // nothing half-made stays behind
            throw e
        }
        return open(name, snapshot = false) // an empty project needs no snapshot yet
    }

    /**
     * Opens project [name] for editing, after checking its file is whole and
     * not from a newer GeoCrew. With [snapshot], the first opening of a day
     * makes the day's snapshot ([Project.snapshot]); a snapshot that cannot be
     * made does not stop the project opening, and [Project.snapshotFailure] says why.
     */
    fun open(name: String, snapshot: Boolean = true): Project {
        val online = isOnline(name)
        // An online project put away is read back first; it makes no snapshots (ADR 0018).
        if (online) File(onlineDir, name).walkTopDown().filter { it.isFile && Sealing.sealed(it) }.toList().forEach(Sealing::unseal)
        val file = gpkg(name)
        require(file.isFile) { "there is no project called $name" }
        val ds = VectorDataset.open(file.path, update = true, wal = true)
        try {
            val check = rows(ds, "PRAGMA quick_check").firstOrNull()?.values?.firstOrNull()
            if (check != "ok") throw DamagedProject("the project file is damaged: $check")
            val about = rows(ds, "SELECT key, value FROM ${ProjectFormat.PROJECT_TABLE}").associate { it["key"] to it["value"] }
            val version = about["format_version"]?.toIntOrNull()
            check(version != null) { "$file is not a GeoCrew project" }
            check(version <= ProjectFormat.VERSION) { "the project was saved by a newer GeoCrew (format $version)" }
            // Before GDAL reads the counts, so it goes on from the right ones.
            fixFeatureCounts(ds, rows(ds, "SELECT table_name FROM ${ProjectFormat.LAYERS_TABLE}").mapNotNull { it["table_name"] })
            val id = about.getValue("id")!!
            val project = Project(name, file.parentFile!!, ds, id, readLayers(ds), File(journals, journalName(id, file)))
            // Long without the server: team-kept rows go now, not only when it closes (protocol v1 4.9).
            if (online && Keeping.policy(ds)?.leaseOver(System.currentTimeMillis()) == true) project.prune()
            if (snapshot && !online) project.snapshotFailure = runCatching { project.snapshot() }.exceptionOrNull()?.let { it.message ?: it.toString() }
            return project
        } catch (e: Throwable) {
            ds.close()
            throw e
        }
    }

    private fun gpkg(name: String) = fileIn(if (isOnline(name)) File(onlineDir, name) else File(dir, name))

    private fun fileIn(folder: File) = File(folder, "${folder.name}.gpkg")

    /**
     * Closes [project]. An online one (ADR 0018) is put away: it keeps only
     * what it has still to send ([Project.prune]), its journal goes, and its
     * files are sealed ([Sealing]); its next opening brings the team's rows
     * again.
     */
    fun close(project: Project) {
        if (!isOnline(project.name)) {
            project.close()
            return
        }
        // A card keeps the counts and the picture only while every layer keeps rows once closed: one that keeps none of
        // some layer's would show what must not stay (ADR 0018, 2026-11-29).
        val wasOpen = !project.closed
        val keeps = wasOpen && runCatching {
            project.data(Keeping::policy)?.let { p -> project.layers.none { p.level(it.id, System.currentTimeMillis()) == Level.NONE } }
        }.getOrNull() == true
        if (wasOpen) {
            project.prune()
            project.close()
        }
        if (keeps) {
            summary(project.name)?.let { s ->
                runCatching {
                    Sealing.write(
                        buildJsonObject {
                            put("layers", s.layers)
                            put("features", s.features)
                            put("bytes", s.bytes)
                            s.created?.let { put("created", it) }
                            put("points", s.points)
                            put("lines", s.lines)
                            put("areas", s.areas)
                        }.toString().toByteArray(Charsets.UTF_8),
                        cardFile(project.name),
                    )
                }.onFailure { Log.w("GeoCrew", "cannot keep the card of ${project.name}", it) }
            }
        } else if (wasOpen) {
            forgetCard(project.name)
        }
        project.journals.deleteRecursively()
        // No snapshots either, should one have come along: each is a whole copy of the team's rows.
        File(project.folder, ProjectFormat.SNAPSHOTS).deleteRecursively()
        project.folder.walkTopDown().filter { it.isFile && !Sealing.sealed(it) }.toList().forEach { file ->
            if (file.name.endsWith(".part")) file.delete() else Sealing.seal(file)
        }
        runCatching { onPutAway(project.id) }.onFailure { Log.w("GeoCrew", "cannot put away the chat of ${project.name}", it) }
    }

    /**
     * Project [project] moved [online] into the app's own files, or out of
     * them into the GeoCrew folder (ADR 0018), and opened there again: its
     * files as they are. With no unsaved edits only: its journal stays
     * behind, named by the path the project had.
     */
    fun move(project: Project, online: Boolean): Project {
        val from = project.folder
        // Out of the app's files under a name free there: "野外组", else "野外组 2", "野外组 3"...
        val name = if (online) project.name else generateSequence(1) { it + 1 }.map { if (it == 1) project.name else "${project.name} $it" }
            .first { !File(dir, it).exists() }
        val to = File(if (online) checkNotNull(onlineDir) { "no place for online projects" } else dir, name)
        require(!to.exists()) { "there is already a project called ${project.name} there" }
        // Out of the app's files, its card is an ordinary one again; into them, one is made when it is put away.
        forgetCard(project.name)
        project.close()
        project.journals.deleteRecursively()
        if (!online) {
            root.mkdirs()
            File(root, ".nomedia").createNewFile()
        }
        to.parentFile?.mkdirs()
        // Across storages a rename fails: copied, then deleted where it was.
        if (!from.renameTo(to)) {
            check(from.copyRecursively(to)) { "cannot move ${project.name}" }
            from.deleteRecursively()
        }
        // An online project keeps no snapshots: each is a whole copy of the team's rows (ADR 0018).
        if (online) File(to, ProjectFormat.SNAPSHOTS).deleteRecursively()
        // The file goes by its folder's name.
        if (name != project.name) {
            to.listFiles().orEmpty().filter { it.name.startsWith("${project.name}.gpkg") }
                .forEach { check(it.renameTo(File(to, name + ".gpkg" + it.name.removePrefix("${project.name}.gpkg")))) { "cannot rename ${it.name}" } }
        }
        return open(name, snapshot = false)
    }

    /**
     * Online project [project] deleted from the phone with all it kept (ADR
     * 0018): the team is no longer this phone's, and what it had of the team's
     * goes.
     */
    fun delete(project: Project) {
        require(isOnline(project.name)) { "${project.name} is no online project" }
        forgetCard(project.name)
        project.close()
        project.journals.deleteRecursively()
        project.folder.deleteRecursively()
    }

    /**
     * Online projects left open when the app last stopped, but [except], put
     * away as [close] would have: nothing the team has stays readable on the
     * phone once the app runs again.
     */
    fun putAwayLeftovers(except: String?) {
        // Copies an export cut short left behind: the team's rows, unsealed.
        listOfNotNull(onlineDir?.parentFile?.listFiles(), root.listFiles()).flatMap { it.asList() }.filter { it.name.startsWith(EXPORT_COPY) }.forEach { it.deleteRecursively() }
        for (name in onlineDir?.let(::namesIn).orEmpty()) {
            if (name == except || !gpkg(name).isFile) continue
            // Tried again the next time when it fails; said in the log meanwhile.
            runCatching { close(open(name, snapshot = false)) }.onFailure { Log.w("GeoCrew", "cannot put away online project $name", it) }
        }
    }

    /**
     * [block] run on a copy of online project [project] cut down to what this
     * member may take away ([Project.keepExportable]); the copy is in the
     * app's own files and gone afterwards.
     */
    fun <T> exportable(project: Project, block: (Project) -> T): T = copied(project, {}, block = block)

    /**
     * [block] run on a copy of [project], its file and attachments but neither
     * its snapshots nor other files in its folder, first cut by [prepare] (as [Project.keepOnly] does) and,
     * for an online project, to what this member may take away
     * ([Project.keepExportable]). Of the attachments only those of the features
     * left come along, and none without [files], for a format that carries
     * none. The copy is in the app's own files and gone afterwards; [project]
     * itself is not changed.
     */
    fun <T> copied(project: Project, prepare: (Project) -> Unit, files: Boolean = true, block: (Project) -> T): T {
        project.checkpoint()
        val online = isOnline(project.name)
        val root = workplace(project)
        try {
            val to = File(File(root, ProjectFormat.PROJECTS), project.name)
            for (part in project.folder.listFiles().orEmpty()) {
                // The GeoPackage, and what SQLite keeps beside it: no export reads the rest, which may be gigabytes of rasters.
                if (part.isFile && part.name.startsWith(project.file.name)) part.copyTo(File(to, part.name))
            }
            val copies = Projects(root, File(root, ".journals"))
            val copy = copies.open(project.name, snapshot = false)
            try {
                if (online) copy.keepExportable()
                prepare(copy)
                if (files) {
                    for ((hash, type) in copy.data(AttachmentTables::files)) {
                        val file = AttachmentFiles.fileOf(project.attachments, hash, type)
                        if (file.isFile) file.copyTo(AttachmentFiles.fileOf(copy.attachments, hash, type), overwrite = true)
                    }
                }
                return block(copy)
            } finally {
                copy.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    /** The name of a new folder for copies on their way out of [project]: in the app's own files for an online one; what is left in it is swept by [putAwayLeftovers]. */
    internal fun workplace(project: Project): File =
        File(if (isOnline(project.name)) checkNotNull(onlineDir) { "no place for online projects" }.parentFile else root, "$EXPORT_COPY${System.nanoTime()}")

    /** Closes [project] and opens it again, as GDAL learns a table's columns when it opens the file. */
    fun reopen(project: Project): Project {
        project.close()
        return open(project.name)
    }

    /**
     * Puts [project] back as it was in its snapshot [day] (ADR 0004): the file
     * as it is goes first into the snapshot folder as 恢复前-<time>.gpkg (kept
     * out of the seven, to delete by hand), then the snapshot is copied in its
     * place and the project opened again. Attachments stay: edits never change
     * or delete their files. Returns the project opened again, and the copy.
     */
    fun restore(project: Project, day: String): Pair<Project, File> {
        val snapshot = File(project.snapshots, "$day.gpkg")
        require(SNAPSHOT_NAME.matches(snapshot.name) && snapshot.isFile) { "there is no snapshot $day" }
        val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val kept = File(project.snapshots, "$RESTORED_PREFIX$stamp.gpkg")
        project.keepCopy(kept)
        val file = project.file
        val name = project.name
        project.close()
        val part = File(file.parentFile, ".${file.name}.restoring")
        try {
            snapshot.copyTo(part, overwrite = true)
            // The log of the file being replaced goes with it.
            for (suffix in listOf("-wal", "-shm", "-journal")) File(file.path + suffix).delete()
            check(part.renameTo(file) || (file.delete() && part.renameTo(file))) { "cannot put the snapshot in place of $file" }
        } finally {
            part.delete()
        }
        return open(name, snapshot = false) to kept
    }

    companion object {
        /** The id of the project in GeoPackage [file], read without opening it as a project; null when it cannot be read. */
        internal fun idIn(file: File): String? = if (!file.isFile) null else runCatching {
            VectorDataset.open(file.path).use { ds ->
                rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = 'id'").firstOrNull()?.get("value")
            }
        }.getOrNull()

        /** The folder in the GeoCrew folder where exports (and map screenshots) go. */
        const val EXPORTS = "导出"

        // The folders of export copies of online projects, in the app's own files.
        private const val EXPORT_COPY = "export-copy-"

        // Beside the online projects: the cards of those that keep rows while closed.
        private const val CARDS = "cards"

        /** The folder in the GeoCrew folder where files other apps open with GeoCrew or share to it are put. */
        const val IMPORTS = "导入"

        // The journal folder of the project with [id] in [file]. A copied project folder keeps the project's id; its path
        // tells the copies' journals apart, so one copy's unsaved edits never turn up in another.
        internal fun journalName(id: String, file: File): String =
            "$id-" + MessageDigest.getInstance("SHA-256").digest(file.canonicalPath.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
    }

}

// [template]'s fields, named in [language].
private fun LayerTemplate.fields(language: String): List<Field> = fields.map { Field(it.name(language), it.type) }

// Makes layer [layer] with [fields], an id for it and each field, and the template it came from, if any.
private fun addLayer(ds: VectorDataset, layer: String, geometry: String, crs: String, template: String?, fields: List<Field>) {
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }
    try {
        if (geometry == NO_SHAPES) emptyTable(ds, layer, fields) else ds.createLayer(layer, geometry, crs, described.toString())
    } catch (e: Throwable) {
        // Refused at one of its fields, the table is there with those before it.
        runCatching { if (geometry != NO_SHAPES && layer in ds.layers) ds.sql("DROP TABLE ${ProjectFormat.identifier(layer)}") }
        throw e
    }
    val table = quote(layer)
    ds.sql("INSERT INTO ${ProjectFormat.LAYERS_TABLE} VALUES ($table, ${quote(UUID.randomUUID().toString())}, ${template?.let(::quote) ?: "NULL"})")
    for (f in fields) {
        ds.sql("INSERT INTO ${ProjectFormat.FIELDS_TABLE} VALUES ($table, ${quote(f.name)}, ${quote(UUID.randomUUID().toString())})")
    }
}

// Makes table [name] with [fields] for a layer without shapes, which VectorDataset.createLayer does not make, and puts it in
// the file's own list of contents, or GDAL and an export would not see it. GDAL sees it once the file is opened again.
internal fun emptyTable(ds: VectorDataset, name: String, fields: List<Field>) {
    // GeoPackage's names of the types (its table 1), as GDAL gives them to a layer of its own.
    val columns = fields.map { f ->
        ProjectFormat.identifier(f.name) + " " + when (f.type) {
            FieldType.INTEGER -> "MEDIUMINT"
            FieldType.INTEGER64 -> "INTEGER"
            FieldType.REAL -> "REAL"
            FieldType.DATE -> "DATE"
            FieldType.DATETIME -> "DATETIME"
            FieldType.BOOLEAN -> "BOOLEAN"
            FieldType.STRING, FieldType.OTHER -> "TEXT"
        }
    }
    ds.sql("CREATE TABLE ${ProjectFormat.identifier(name)} (" + (listOf("\"fid\" INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL") + columns).joinToString() + ")")
    ds.sql("INSERT INTO gpkg_contents (table_name, data_type, identifier) VALUES (${quote(name)}, 'attributes', ${quote(name)})")
}

/** Makes GeoPackage [file] with layer [name] of [geometry], or a table for [NO_SHAPES], to put rows in with [fill]. */
internal fun <T> newGeoPackage(file: File, name: String, geometry: String, srs: String?, fields: List<Field>, fill: (VectorDataset) -> T): T {
    if (geometry == NO_SHAPES) {
        VectorDataset.create(file.path, "GPKG").use { emptyTable(it, name, fields) }
        return VectorDataset.open(file.path, update = true).use(fill)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return VectorDataset.create(file.path, "GPKG").use { ds ->
        ds.createLayer(name, geometry, srs, described)
        fill(ds)
    }
}

// What each of a new layer's fields [names] is called in it: itself, or numbered ("fid 2") where a table's own columns
// have the name (Workspace.RESERVED): a field called fid would be the features' ids, and refuse two alike.
private fun freeOfReserved(names: List<String>): Map<String, String> {
    val taken = names.mapTo(HashSet()) { it.lowercase() }
    return names.associateWith { name ->
        if (Workspace.RESERVED.none { it.equals(name, ignoreCase = true) }) return@associateWith name
        generateSequence(2) { it + 1 }.map { "$name $it" }.first { taken.add(it.lowercase()) }
    }
}

// The project's layers in their list order (made order where none was set; a group's layers together where the group
// is, ADR 0017), with geometry type, CRS and display.
private fun readLayers(ds: VectorDataset): List<Project.Layer> {
    val present = ds.layers.toSet()
    val geometry = rows(ds, "SELECT table_name, geometry_type_name FROM gpkg_geometry_columns").associate { it["table_name"] to it["geometry_type_name"] }
    val display = readDisplay(ds)
    val hidden = hiddenLayers(ds)
    // Rows of GeoCrew's layer table keep their number when a layer before them is deleted: colours stay too.
    val layers = rows(ds, "SELECT rowid - 1 AS made, table_name, id, template FROM ${ProjectFormat.LAYERS_TABLE} ORDER BY rowid")
        .filter { it["table_name"] in present && it["id"] !in hidden }
        .map {
            val made = it["made"]?.toIntOrNull() ?: 0
            val name = it.getValue("table_name")!!
            val srs = (Json.parseToJsonElement(ds.layerInfo(name)).jsonObject["srs"] as? JsonPrimitive)?.contentOrNull
            val id = it.getValue("id")!!
            Project.Layer(name, id, it["template"], geometry[name] ?: NO_SHAPES, srs, display[id] ?: Project.Display(), made)
        }
    val order = LayerTree.drawOrder(treeNodes(layers, readGroups(ds, display))).withIndex().associate { (i, id) -> id to i }
    return layers.sortedBy { order[it.id] ?: Int.MAX_VALUE }
}

// The ids of the shared layers the team deleted, hidden here (protocol v1 5.6).
internal fun hiddenLayers(ds: VectorDataset): Set<String> {
    val made = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.HIDDEN_LAYERS_TABLE}'").isNotEmpty()
    return if (made) rows(ds, "SELECT layer_id FROM ${ProjectFormat.HIDDEN_LAYERS_TABLE}").mapNotNullTo(HashSet()) { it["layer_id"] } else emptySet()
}

// The layer list's groups, in no order (the tree puts them in place); none for a project that never had one.
private fun readGroups(ds: VectorDataset, display: Map<String, Project.Display> = readDisplay(ds)): List<Project.Group> {
    val made = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.GROUPS_TABLE}'").isNotEmpty()
    if (!made) return emptyList()
    return rows(ds, "SELECT id, name, vector FROM ${ProjectFormat.GROUPS_TABLE}").map {
        val id = it.getValue("id")!!
        Project.Group(id, it["name"].orEmpty(), it["vector"] == "1", display[Project.groupKey(id)] ?: Project.Display())
    }
}

/** The geometry type of a layer that has none, a table: as VectorDataset.createLayer takes it. */
const val NO_SHAPES = "NONE"

// What a layer of [geometry] holds, as a part of a vector layer takes it: POINT, LINESTRING or POLYGON (multi types too);
// null for mixed geometry, which takes every kind.
internal fun kindOf(geometry: String?): String? = when {
    geometry == null -> null
    geometry.contains("POLYGON") -> "POLYGON"
    geometry.contains("LINE") -> "LINESTRING"
    geometry.contains("POINT") -> "POINT"
    geometry == NO_SHAPES -> NO_SHAPES
    else -> null
}

// The layers and groups as the tree takes them: a group by its key in the display table, as layers name it as parent.
private fun treeNodes(layers: List<Project.Layer>, groups: List<Project.Group>): List<TreeNode> =
    layers.map { TreeNode(it.id, group = false, parent = it.display.parent, sort = it.display.sort, made = it.made) } +
        groups.map { TreeNode(Project.groupKey(it.id), group = true, sort = it.display.sort) }

// Each layer's, basemap's and group's display by id; nothing for a project whose table was never made.
internal fun readDisplay(ds: VectorDataset): Map<String, Project.Display> {
    val made = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.DISPLAY_TABLE}'").isNotEmpty()
    if (!made) return emptyMap()
    // Older projects have no parent column until a layer first goes into a group.
    val parent = rows(ds, "PRAGMA table_info(${ProjectFormat.DISPLAY_TABLE})").any { it["name"] == "parent" }
    return rows(ds, "SELECT layer_id, sort, visible, opacity${if (parent) ", parent" else ""} FROM ${ProjectFormat.DISPLAY_TABLE}").associate {
        it.getValue("layer_id")!! to Project.Display(it["sort"]?.toIntOrNull(), it["visible"] != "0", it["opacity"]?.toDoubleOrNull() ?: 1.0, it["parent"])
    }
}

// How much a class of a categorized style may scale the layer's point size or line width.
private val CLASS_SCALES = 0.25..4.0

// What a class, a range or a rule may have of its own besides its colour, in place of its layer's: a point's size (dp) and
// shape, a line's width (dp) and kind, the colour round a point or an area.
private val LOOK_KEYS = setOf("size", "width", "shape", "line", "stroke", "pattern", "mark", "mark_left")

private val SIZES = 1.0..30.0
private val WIDTHS = 0.5..20.0

// How far a label may be moved from its place, in dp each way.
private val OFFSETS = -60.0..60.0

// What [o], a class, a range or a rule of a style ([what]), has of its own, as it is kept; refused when it is not as it may be.
private fun lookOf(o: JsonObject, what: String): JsonObject = buildJsonObject {
    fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun number(key: String, range: ClosedFloatingPointRange<Double>) {
        val n = (o[key] ?: return).let { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.doubleOrNull }
        require(n != null && n in range) { "$what's $key goes from ${range.start} to ${range.endInclusive}" }
        put(key, n)
    }
    number("size", SIZES)
    number("width", WIDTHS)
    if (o["shape"] != null) put("shape", text("shape").also { require(it in POINT_SHAPES) { "$what's shape is one of ${POINT_SHAPES.joinToString()}" } })
    if (o["line"] != null) put("line", text("line").also { require(it in LINE_KINDS) { "$what's line is one of ${LINE_KINDS.joinToString()}" } })
    if (o["stroke"] != null) put("stroke", text("stroke")?.lowercase().also { require(it != null && STYLE_COLOR.matches(it)) { "$what's stroke is #rrggbb or #rrggbbaa" } })
    if (o["pattern"] != null) put("pattern", patternOf(text("pattern")).also { require(it != null) { "$what's $PATTERN_IS" } })
    if (o["mark"] != null) put("mark", text("mark").also { require(it == NONE || it in LINE_MARKS) { "$what's mark is $NONE or one of ${LINE_MARKS.joinToString()}" } })
    if (o["mark_left"] != null) put("mark_left", (o["mark_left"] as? JsonPrimitive)?.booleanOrNull.also { require(it != null) { "$what's mark_left is true or false" } })
}

private const val PATTERN_IS = "pattern is a pattern's id, in small letters, digits and hyphens"

private fun JsonObjectBuilder.putAll(members: JsonObject) = members.forEach { (key, value) -> put(key, value) }

// What a rule of a style may say.
private val RULE_KEYS = setOf("where", "color", "scale", "name") + LOOK_KEYS

// What a layer's style may say (ADR 0006): one symbol, or a colour for each value of a field.
private val STYLE_KEYS = setOf("color", "size", "width", "fill", "field", "classes", "ranges", "rules", "method", "label", "attitude", "label_size", "label_color", "label_zoom", "label_expr", "label_halo", "label_offset", "shape", "line", "stroke", "pattern", "mark", "mark_left", "zoom")

// The shapes a style may draw points in; a circle when it names none.
private val POINT_SHAPES = setOf("circle", "square", "triangle", "diamond", "cross")

// How a style may run lines and the edges of areas; unbroken when it names none.
private val LINE_KINDS = setOf("solid", "dash", "dot", "dash_dot")

// What a style may put along lines, to say what fault or boundary they are (core:style's LineMark).
private val LINE_MARKS = setOf("thrust", "normal", "left_slip", "right_slip", "unconformity")

// A class without the pattern or the marks its layer has.
private const val NONE = "none"

// How a graduated style's ranges were made, for the style dialog to make them so again.
private val BREAK_METHODS = setOf("equal", "quantile", "natural", "manual")

// The field types a graduated style can range over.
private val NUMBER_TYPES = setOf("integer", "integer64", "real")

/** How a raster may be drawn: as it is, its hillshade, or coloured by height (for single-band rasters, such as DEMs). */
val RENDERS = listOf("default", "hillshade", "relief")
const val DEFAULT_RENDER = "default"

/**
 * Where a raster's hillshade is lit from: from all directions at once (so no
 * slope is lost in a shadow), or from one of eight, which brings out the
 * lines across that light.
 */
val LIGHTS = listOf("all", "n", "ne", "e", "se", "s", "sw", "w", "nw")
const val DEFAULT_LIGHT = "all"

/**
 * The colours a raster coloured by height runs through, lowest to highest:
 * terrain (green lowlands, yellow, brown, white tops), blue to red, or earth
 * (pale sand to dark brown).
 */
val RAMPS = listOf("terrain", "blue_red", "earth")
const val DEFAULT_RAMP = "terrain"

/**
 * The most heights a relief may be broken at: with breaks it is drawn in
 * bands, one colour each, the lowest below the first break and the highest
 * above the last.
 */
const val MAX_BREAKS = 12

/** Whether [breaks] can break a relief into bands: finite, each above the one before, at most [MAX_BREAKS]. */
fun validBreaks(breaks: List<Double>): Boolean =
    breaks.size <= MAX_BREAKS && breaks.all { it.isFinite() } && breaks.zipWithNext().all { (a, b) -> b > a }

// The most rules a style may have.
private const val MAX_RULES = 50

/** The conditions of a style's rules, in order; none for a style of another kind. */
internal fun rulesOf(style: JsonObject?): List<String> =
    (style?.get("rules") as? JsonArray).orEmpty().map { ((it as? JsonObject)?.get("where") as? JsonPrimitive)?.contentOrNull ?: "0" }

/** The expression that words the labels of [style], in place of a field; null for none. */
internal fun labelExprOf(style: JsonObject?): String? = (style?.get("label_expr") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

// The most values a categorized style may colour.
private const val MAX_CLASSES = 100

// A style's colour: #rrggbb, or #rrggbbaa with its opacity.
private val STYLE_COLOR = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")

// The rows of a query, as column name to text.
// The field types a range can be set on.
private val NUMBERS = setOf(FieldType.INTEGER, FieldType.INTEGER64, FieldType.REAL)

/** [block] in one transaction of the file: all of it is written, or, whatever stops it, none ([transaction]). */
internal fun <T> VectorDataset.transaction(block: () -> T): T = transaction(this::begin, this::commit, this::rollback, block)

internal fun rows(ds: VectorDataset, sql: String): List<Map<String, String?>> =
    Json.parseToJsonElement(ds.sql(sql)).jsonArray.map { row ->
        row.jsonObject.getValue("properties").jsonObject.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull }
    }

/**
 * Puts right the count of features GeoPackage keeps for each of [layers]
 * (gpkg_ogr_contents), where it is wrong. GDAL writes that count only when it
 * closes a layer, and Android ends apps without warning: QGIS and other
 * readers would show the count left behind (backlog). Called when a project
 * opens, before GDAL reads the counts, and after every save; a file with no
 * such table, or a count that cannot be put right, is left as it is.
 */
internal fun fixFeatureCounts(ds: VectorDataset, layers: Collection<String>) {
    // Never fails: after a save it runs on data already committed, which must not look unsaved.
    runCatching {
        if (rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'gpkg_ogr_contents'").isEmpty()) return
        for (layer in layers) {
            runCatching {
                val n = rowCount(ds, layer)
                ds.sql("UPDATE gpkg_ogr_contents SET feature_count = $n WHERE lower(table_name) = lower(${quote(layer)}) AND feature_count IS NOT $n")
            }
        }
    }
}

/**
 * How many features [layer] has, from its rows. The count a GeoPackage keeps
 * for itself is left behind when Android stops the app without the file being
 * closed, as it does without warning.
 */
internal fun rowCount(ds: VectorDataset, layer: String): Long {
    val row = Json.parseToJsonElement(ds.sql("SELECT COUNT(*) AS n FROM ${ProjectFormat.identifier(layer)}")).jsonArray.firstOrNull()
    return (row?.jsonObject?.get("properties")?.jsonObject?.get("n") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
}

/** How big a layer is: how many [features] it has and, of their geometries, about how many [vertices] (never fewer than there are). */
internal data class Size(val features: Long, val vertices: Long) {
    /** About what its features take in memory once read, in bytes: 1.5 KB a feature, its values and names, and 16 a vertex. */
    val memory: Long get() = features * 1536 + vertices * 16
}

/** The [Size] of [layer] of [ds], or of its features that meet [where], an SQLite expression: counted by the query, with no feature read. */
internal fun sizeOf(ds: VectorDataset, layer: String, where: String? = null): Size {
    val geometry = rows(ds, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${quote(layer)}").firstNotNullOfOrNull { it["column_name"] }
    if (where != null) {
        val sum = if (geometry == null) "0" else "SUM(LENGTH(${ProjectFormat.identifier(geometry)}))"
        val row = rows(ds, "SELECT COUNT(*) AS n, $sum AS bytes FROM ${ProjectFormat.identifier(layer)} WHERE ($where)").firstOrNull().orEmpty()
        return Size(row["n"]?.toDoubleOrNull()?.toLong() ?: 0L, (row["bytes"]?.toDoubleOrNull()?.toLong() ?: 0L) / 16)
    }
    val bytes = if (geometry == null) {
        0L
    } else {
        // SQLite takes the length from the row's header: the geometries themselves are not read.
        rows(ds, "SELECT SUM(LENGTH(${ProjectFormat.identifier(geometry)})) AS n FROM ${ProjectFormat.identifier(layer)}").firstNotNullOfOrNull { it["n"]?.toDoubleOrNull() }?.toLong() ?: 0L
    }
    // A vertex takes 16 bytes or more (an x and a y), and what comes before a line's or an area's vertices some of them.
    return Size(rowCount(ds, layer), bytes / 16)
}

/** How many daily snapshots a project keeps: a week of field days. */
const val SNAPSHOTS_KEPT = 7

// A snapshot's name: its date (also for listing and restoring them).
internal val SNAPSHOT_NAME = Regex("""\d{4}-\d{2}-\d{2}\.gpkg""")

// The name of the copy a project's file goes to before a snapshot is put in its place, then the time.
const val RESTORED_PREFIX = "恢复前-"


/**
 * An open project: its [layers] and where its attachments go. Close it when done;
 * its layers are edited through [target].
 */
class Project internal constructor(
    val name: String,
    val folder: File,
    dataset: VectorDataset,
    val id: String,
    layers: List<Layer>,
    internal val journals: File,
) : AutoCloseable {
    @Volatile
    private var dataset: VectorDataset = dataset

    /** Which layers' saved features changed, for those who hold them. */
    internal val changes = Changes { this.dataset }

    /** The expressions of its layers, with GeoCrew's own functions in them, made ready for SQLite. */
    internal val expressions = Expressions(this)

    /**
     * A layer of the project: its table [name], stable [id], the template it was
     * made from, its [geometry] type (such as POINT), its CRS (such as EPSG:4490),
     * how it shows on the map, and when it was [made] among the layers (0 first).
     */
    data class Layer(
        val name: String,
        val id: String,
        val template: String?,
        val geometry: String?,
        val srs: String?,
        val display: Display = Display(),
        val made: Int = 0,
    )

    /** Each layer's style (ADR 0006) by layer id, for those that have one. */
    val styles: Map<String, JsonObject>
        get() {
            val made = rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.STYLE_TABLE}'").isNotEmpty()
            if (!made) return emptyMap()
            return rows(dataset, "SELECT layer_id, style FROM ${ProjectFormat.STYLE_TABLE}").mapNotNull { row ->
                val id = row["layer_id"] ?: return@mapNotNull null
                val style = runCatching { Json.parseToJsonElement(row["style"].orEmpty()).jsonObject }.getOrNull() ?: return@mapNotNull null
                id to style
            }.toMap()
        }

    /** What each layer's form fills in and asks for ([LayerForm]) by layer id, for those that have any. */
    val forms: Map<String, JsonObject>
        get() {
            if (rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.FORMS_TABLE}'").isEmpty()) return emptyMap()
            return rows(dataset, "SELECT layer_id, form FROM ${ProjectFormat.FORMS_TABLE}").mapNotNull { row ->
                val id = row["layer_id"] ?: return@mapNotNull null
                val form = runCatching { Json.parseToJsonElement(row["form"].orEmpty()).jsonObject }.getOrNull() ?: return@mapNotNull null
                id to form
            }.toMap()
        }

    /** Gives layer [id] form [form], as this phone or the team has it; none for JsonNull or an empty one. */
    internal fun setForm(id: String, form: JsonElement): Unit = changes.known {
        if (form is JsonObject && form.isNotEmpty()) {
            dataset.sql(ProjectFormat.FORMS_SCHEMA)
            dataset.sql("INSERT OR REPLACE INTO ${ProjectFormat.FORMS_TABLE} (layer_id, form) VALUES (${quote(id)}, ${quote(form.toString())})")
        } else if (id in forms) {
            dataset.sql("DELETE FROM ${ProjectFormat.FORMS_TABLE} WHERE layer_id = ${quote(id)}")
        }
        Children.register(dataset)
    }

    // [addLayer] in this project's file, which then knows the new layer.
    private fun added(layer: String, geometry: String, crs: String, template: String?, fields: List<Field>) {
        addLayer(dataset, layer, geometry, crs, template, fields)
        if (geometry == NO_SHAPES) relearn()
    }

    // GDAL learns of a table made by SQL only as it opens the file: opened anew, under those who read and edit layers of it.
    private fun relearn() {
        dataset.close()
        dataset = VectorDataset.open(file.path, update = true, wal = true)
        changes.reopened()
    }

    /** Makes layer [name] without shapes, with [fields], their ranges and options, on top. */
    internal fun createTable(name: String, fields: List<Field>): Layer = changes.known {
        checkNewName(name)
        added(name, NO_SHAPES, Crs.LONGITUDE_LATITUDE, null, fields)
        for (f in fields) {
            f.range?.let { FieldConstraints.set(dataset, name, f.name, it) }
            f.options?.let { FieldConstraints.setOptions(dataset, name, f.name, it) }
        }
        layers = readLayers(dataset)
        putOnTop(name)
        layers.single { it.name == name }
    }

    // Layer [to] asks and fills in what layer [from] does, each by its own fields' ids.
    private fun copyForm(from: Layer, to: Layer) {
        val form = forms[from.id] ?: return
        val into = fieldIds(to.name)
        setForm(to.id, LayerForm.moved(form, fieldIds(from.name).mapNotNull { (name, id) -> into[name]?.let { id to it } }.toMap()))
    }

    /**
     * Draws layer [id] as the team's workspace has it (protocol v1 7.1): with
     * [style] as it came, or the default one for JsonNull. Not checked as
     * [setStyle] checks the user's: a newer phone may have more in it.
     */
    internal fun applyStyle(id: String, style: JsonElement) {
        dataset.sql(ProjectFormat.STYLE_SCHEMA)
        if (style is JsonObject && style.isNotEmpty()) {
            dataset.sql("INSERT OR REPLACE INTO ${ProjectFormat.STYLE_TABLE} (layer_id, style) VALUES (${quote(id)}, ${quote(style.toString())})")
        } else {
            dataset.sql("DELETE FROM ${ProjectFormat.STYLE_TABLE} WHERE layer_id = ${quote(id)}")
        }
    }

    /**
     * Sets how layer [layer] is drawn: one colour (#rrggbb, or #rrggbbaa with
     * its opacity), a point's [size]
     * and a line's width in dp, an area's fill opacity; what is left out takes
     * its default. With a "field" of the layer and "classes" ([{"value",
     * "color"}], each value once, at most 100) features are coloured by that
     * field's value, the rest in the colour; with a number field and "ranges"
     * ([{"from", "to", "color"}], at most 100) by the range the value falls
     * in; with "rules" instead ([{"where", "color", "scale", "name"}], at most
     * 50) by the first rule whose "where", an expression as a filter is one,
     * the feature meets, the rest in the colour, "method" saying how ranges were made (equal, quantile, natural, or manual for bounds typed by hand). "label" names the field whose
     * values label the features, empty for none; without it the name field
     * labels them, in "label_size" (8 to 32) and "label_color" (#rrggbb) when
     * not the default, shown from map zoom "label_zoom" (0 to 22) on; the
     * layer itself shows from map zoom "zoom" (0 to 22) on. "shape" (circle unless given, square, triangle,
     * diamond or cross) is what its points are drawn as; "line" (solid unless
     * given, dash, dot or dash_dot) how its lines and its areas' edges run;
     * "stroke" the colour round its points and areas. A class, a range or a
     * rule can have its own "size", "width", "shape", "line" and "stroke".
     * "pattern" is what fills its areas over their colour, a rock's
     * by its id, and "mark" what stands along its lines, a fault's
     * teeth, on their left with "mark_left"; a class can have its own, or
     * "none".
     * "label_expr", an expression as a filter is one, words the labels in
     * place of a field, "label_halo" is the colour round their letters, and
     * "label_offset" ([right, down] in dp) moves them. "attitude" true draws each feature's attitude as a symbol,
     * for a point layer with dip direction and dip fields (see Attitudes). An
     * empty [style] goes back to the default style. Saved at once, not undone,
     * like the display.
     */
    fun setStyle(layer: String, style: JsonObject) = changes.known { writeStyle(layer, style) }

    /** The fields of [layer] and their types, as layer.info names them. */
    internal fun layerInfoFields(layer: String): List<Pair<String, String?>> = Json.parseToJsonElement(dataset.layerInfo(layer)).jsonObject["fields"]?.jsonArray.orEmpty().mapNotNull {
        val name = (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        name to (it.jsonObject["type"] as? JsonPrimitive)?.contentOrNull
    }

    private fun writeStyle(layer: String, style: JsonObject) {
        val found = layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
        val id = found.id
        val unknown = style.keys - STYLE_KEYS
        require(unknown.isEmpty()) { "a style has no ${unknown.joinToString()}" }
        fun number(key: String, range: ClosedFloatingPointRange<Double>): Double? {
            val value = style[key] ?: return null
            val n = (value as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull?.toDoubleOrNull()
            require(n != null && n in range) { "$key goes from ${range.start} to ${range.endInclusive}" }
            return n
        }
        val color = style["color"]?.let { (it as? JsonPrimitive)?.contentOrNull }
        require(style["color"] == null || (color != null && STYLE_COLOR.matches(color))) { "color is #rrggbb or #rrggbbaa" }
        val size = number("size", SIZES)
        val width = number("width", WIDTHS)
        val fill = number("fill", 0.0..1.0)
        val field = style["field"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        require(style["field"] == null || field != null) { "field is a field's name" }
        require((field == null) == (style["classes"] == null && style["ranges"] == null)) { "a field goes with classes or ranges" }
        require(style["classes"] == null || style["ranges"] == null) { "a style has classes or ranges, not both" }
        val ranges = style["ranges"]?.let { r ->
            val listed = (r as? JsonArray)?.map { it as? JsonObject } ?: throw IllegalArgumentException("ranges is a list")
            require(listed.size <= MAX_CLASSES) { "a style has at most $MAX_CLASSES ranges" }
            listed.map { o ->
                fun bound(key: String) = (o?.get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull?.toDoubleOrNull()
                val from = bound("from")
                val to = bound("to")
                val shown = (o?.get("color") as? JsonPrimitive)?.contentOrNull
                require(o != null && o.keys - LOOK_KEYS == setOf("from", "to", "color") && from != null && to != null && from <= to && shown != null && STYLE_COLOR.matches(shown)) {
                    "each range is {\"from\", \"to\", \"color\"} and maybe ${LOOK_KEYS.joinToString()}, from no more than to"
                }
                buildJsonObject { put("from", from); put("to", to); put("color", shown.lowercase()); putAll(lookOf(o, "a range")) }
            }
        }
        val method = style["method"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        require(style["method"] == null || (ranges != null && method in BREAK_METHODS)) { "method goes with ranges: ${BREAK_METHODS.joinToString()}" }
        val classes = style["classes"]?.let { c ->
            val listed = (c as? JsonArray)?.map { it as? JsonObject } ?: throw IllegalArgumentException("classes is a list")
            require(listed.size <= MAX_CLASSES) { "a style colours at most $MAX_CLASSES values" }
            listed.map { o ->
                val value = (o?.get("value") as? JsonPrimitive)?.contentOrNull
                val shown = (o?.get("color") as? JsonPrimitive)?.contentOrNull
                require(o != null && o.keys - "scale" - LOOK_KEYS == setOf("value", "color") && value != null && shown != null && STYLE_COLOR.matches(shown)) {
                    "each class is {\"value\", \"color\": #rrggbb or #rrggbbaa, and maybe \"scale\", ${LOOK_KEYS.joinToString()}}"
                }
                // How much bigger (or smaller) than the layer's size or width this class's points or lines are drawn.
                val scale = o["scale"]?.let { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.doubleOrNull }
                require(o["scale"] == null || (scale != null && scale in CLASS_SCALES)) { "a class's scale is a number from 0.25 to 4" }
                buildJsonObject {
                    put("value", value)
                    put("color", shown.lowercase())
                    scale?.let { put("scale", it) }
                    putAll(lookOf(o, "a class"))
                }
            }.also { classes -> require(classes.map { it["value"] }.toSet().size == classes.size) { "each value has one class" } }
        }
        require(style["rules"] == null || field == null) { "a style has a field or rules, not both" }
        val rules = style["rules"]?.let { r ->
            val listed = (r as? JsonArray)?.map { it as? JsonObject } ?: throw IllegalArgumentException("rules is a list")
            require(listed.size in 1..MAX_RULES) { "a style has 1 to $MAX_RULES rules" }
            listed.map { o ->
                fun text(key: String) = (o?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                val where = text("where").orEmpty()
                val shown = text("color")
                val scale = (o?.get("scale") as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
                require(o != null && (o.keys - RULE_KEYS).isEmpty() && where.isNotEmpty() && shown != null && STYLE_COLOR.matches(shown)) {
                    "each rule is {\"where\", \"color\": #rrggbb or #rrggbbaa, and maybe \"scale\", \"name\", ${LOOK_KEYS.joinToString()}}"
                }
                require(o["scale"] == null || (scale != null && scale in CLASS_SCALES)) { "a rule's scale is a number from 0.25 to 4" }
                require(o["name"] == null || text("name") != null) { "a rule's name is text" }
                LayerFilters.checkRule(this, layer, where)
                buildJsonObject {
                    put("where", where)
                    put("color", shown.lowercase())
                    scale?.let { put("scale", it) }
                    text("name")?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
                    putAll(lookOf(o, "a rule"))
                }
            }
        }
        val label = style["label"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        require(style["label"] == null || label != null) { "label is a field's name, or empty for none" }
        val labelSize = number("label_size", 8.0..32.0)
        val labelZoom = number("label_zoom", 0.0..22.0)
        val zoom = number("zoom", 0.0..22.0)
        val labelColor = style["label_color"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        require(style["label_color"] == null || (labelColor != null && STYLE_COLOR.matches(labelColor))) { "label_color is #rrggbb or #rrggbbaa" }
        val shape = style["shape"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        require(style["shape"] == null || shape in POINT_SHAPES) { "shape is one of ${POINT_SHAPES.joinToString()}" }
        val line = style["line"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        require(style["line"] == null || line in LINE_KINDS) { "line is one of ${LINE_KINDS.joinToString()}" }
        fun colour(key: String) = style[key]?.let { v ->
            requireNotNull((v as? JsonPrimitive)?.takeIf { it.isString && STYLE_COLOR.matches(it.content) }) { "$key is #rrggbb or #rrggbbaa" }.content.lowercase()
        }
        val stroke = colour("stroke")
        val pattern = style["pattern"]?.let { v -> requireNotNull(patternOf((v as? JsonPrimitive)?.takeIf { it.isString }?.content)?.takeIf { it != NONE }) { PATTERN_IS } }
        val mark = style["mark"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        require(style["mark"] == null || mark in LINE_MARKS) { "mark is one of ${LINE_MARKS.joinToString()}" }
        val markLeft = style["mark_left"]?.let { (it as? JsonPrimitive)?.booleanOrNull }
        require(style["mark_left"] == null || markLeft != null) { "mark_left is true or false" }
        val labelHalo = colour("label_halo")
        val labelOffset = style["label_offset"]?.let { v ->
            val xy = (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.doubleOrNull?.takeIf { n -> n in OFFSETS } }
            require(xy != null && xy.size == 2 && (v as JsonArray).size == 2) { "label_offset is [right, down], each from ${OFFSETS.start} to ${OFFSETS.endInclusive}" }
            xy
        }
        val labelExpr = style["label_expr"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }
        require(style["label_expr"] == null || !labelExpr.isNullOrEmpty()) { "label_expr is an expression" }
        labelExpr?.let { LayerFilters.checkRule(this, layer, it) }
        val attitude = style["attitude"]?.let { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.booleanOrNull }
        require(style["attitude"] == null || attitude != null) { "attitude is true or false" }
        if (field != null || !label.isNullOrEmpty() || attitude == true) {
            val listed = layerInfoFields(layer)
            val types = listed.toMap()
            require(field == null || field in types) { "$layer has no field $field" }
            require(ranges == null || types[field] in NUMBER_TYPES) { "$field is not a number field" }
            require(label.isNullOrEmpty() || label in types) { "$layer has no field $label" }
            require(attitude != true || (found.geometry.orEmpty().contains("POINT") && Attitudes.of(listed) != null)) {
                "an attitude symbol is for a point layer with dip direction and dip fields"
            }
        }
        dataset.sql(ProjectFormat.STYLE_SCHEMA)
        if (style.isEmpty()) {
            dataset.sql("DELETE FROM ${ProjectFormat.STYLE_TABLE} WHERE layer_id = ${quote(id)}")
            return
        }
        val stored = buildJsonObject {
            put("kind", if (rules != null) "rules" else if (field == null) "single" else if (ranges != null) "graduated" else "categorized")
            color?.let { put("color", it.lowercase()) }
            size?.let { put("size", it) }
            width?.let { put("width", it) }
            fill?.let { put("fill", it) }
            if (rules != null) put("rules", JsonArray(rules))
            if (field != null) {
                put("field", field)
                if (ranges != null) {
                    put("ranges", JsonArray(ranges))
                    method?.let { put("method", it) }
                } else {
                    put("classes", JsonArray(classes.orEmpty()))
                }
            }
            label?.let { put("label", it) }
            labelSize?.let { put("label_size", it) }
            labelColor?.let { put("label_color", it.lowercase()) }
            labelZoom?.let { put("label_zoom", it) }
            if (attitude == true) put("attitude", true)
            shape?.let { put("shape", it) }
            line?.let { put("line", it) }
            stroke?.let { put("stroke", it) }
            pattern?.let { put("pattern", it) }
            mark?.let { put("mark", it) }
            if (markLeft == true) put("mark_left", true)
            labelExpr?.let { put("label_expr", it) }
            labelHalo?.let { put("label_halo", it) }
            labelOffset?.let { (right, down) -> putJsonArray("label_offset") { add(right); add(down) } }
            zoom?.let { put("zoom", it) }
        }
        dataset.sql("INSERT OR REPLACE INTO ${ProjectFormat.STYLE_TABLE} (layer_id, style) VALUES (${quote(id)}, ${quote(stored.toString())})")
    }

    /**
     * A raster under the layers: its stable [id], its [name] in the project,
     * the [file] it shows, what the probe made of it ([info], see Probe), how
     * it shows, and when it was [added].
     */
    data class Raster(
        val id: String,
        val name: String,
        val file: File,
        val info: JsonObject,
        val display: Display,
        val added: String,
        /** How a single-band raster is drawn: one of [RENDERS]. */
        val render: String = DEFAULT_RENDER,
        /** Where its hillshade is lit from: one of [LIGHTS]. */
        val light: String = DEFAULT_LIGHT,
        /** The colours it runs through when coloured by height: one of [RAMPS]. */
        val ramp: String = DEFAULT_RAMP,
        /** The heights its relief is broken into bands at, lowest first; none for a smooth run of colours. */
        val breaks: List<Double> = emptyList(),
        /** Whether its relief is shaded too, lit as [light] says. */
        val shade: Boolean = false,
    )

    /**
     * The rasters, the first drawn over the others: in the order they were
     * moved into ([moveRaster]), with any added since on top, newest first.
     */
    val rasters: List<Raster>
        get() {
            val made = rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.RASTERS_TABLE}'").isNotEmpty()
            if (!made) return emptyList()
            val display = readDisplay(dataset)
            val looks = styles
            return rows(dataset, "SELECT id, name, path, added, info FROM ${ProjectFormat.RASTERS_TABLE} ORDER BY rowid DESC").mapNotNull { row ->
                val id = row["id"] ?: return@mapNotNull null
                val path = row["path"] ?: return@mapNotNull null
                val info = runCatching { Json.parseToJsonElement(row["info"].orEmpty()).jsonObject }.getOrNull() ?: return@mapNotNull null
                val file = File(path).let { if (it.isAbsolute) it else File(folder, path) }
                val render = (looks[id]?.get("render") as? JsonPrimitive)?.contentOrNull?.takeIf { it in RENDERS } ?: DEFAULT_RENDER
                val light = (looks[id]?.get("light") as? JsonPrimitive)?.contentOrNull?.takeIf { it in LIGHTS } ?: DEFAULT_LIGHT
                val ramp = (looks[id]?.get("ramp") as? JsonPrimitive)?.contentOrNull?.takeIf { it in RAMPS } ?: DEFAULT_RAMP
                val breaks = (looks[id]?.get("breaks") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf(::validBreaks).orEmpty()
                Raster(id, row["name"].orEmpty(), file, info, display[id] ?: Display(), row["added"].orEmpty(), render, light, ramp, breaks,
                    shade = (looks[id]?.get("shade") as? JsonPrimitive)?.booleanOrNull == true)
            }.let { found ->
                if (!mixed) return@let found.sortedBy { it.display.sort ?: -1 }
                val order = LayerTree.drawOrder(treeNodes(layers, groups) + found.map { TreeNode(it.id, group = false, parent = it.display.parent, sort = it.display.sort) }).withIndex().associate { (i, id) -> id to i }
                found.sortedBy { order[it.id] ?: Int.MAX_VALUE }
            }
        }

    /**
     * Moves raster [name] to place [to] among the rasters, 0 on top: right
     * over the one that was there, or under the last; the others stay where
     * they are. Saved at once, not undone.
     */
    fun moveRaster(name: String, to: Int) {
        val listed = rasters
        val found = listed.firstOrNull { it.name == name } ?: throw IllegalArgumentException("there is no raster $name")
        require(to in listed.indices) { "a raster goes to a place from 0 to ${listed.size - 1}" }
        val others = listed - found
        if (others.isEmpty() || listed[to] == found) return
        val now = nodes()
        val (group, at) = if (to < others.size) LayerTree.beside(now, found.id, others[to].id) else LayerTree.beside(now, found.id, others.last().id, under = true)
        arrange(LayerTree.move(now, found.id, group, at))
    }

    /**
     * Adds raster [file] under the layers, as [name] or else the file's own
     * name (numbered when taken), with what the probe made of it ([info]).
     * The file stays where it is; one in the project's folder is kept by its
     * path from there, so the folder can move. Saved at once.
     */
    fun addRaster(file: File, info: JsonObject, name: String? = null): Raster {
        val taken = rasters.map { it.name }
        val chosen = if (name != null) {
            val trimmed = name.trim()
            require(trimmed.isNotEmpty() && trimmed.length <= ProjectFormat.MAX_NAME) { "a raster name has 1 to ${ProjectFormat.MAX_NAME} characters" }
            require(taken.none { it.equals(trimmed, ignoreCase = true) }) { "the project already has a raster $trimmed" }
            trimmed
        } else {
            val base = file.nameWithoutExtension.take(ProjectFormat.MAX_NAME - 4).ifBlank { "raster" }
            generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> taken.none { it.equals(n, ignoreCase = true) } }
        }
        val inside = file.canonicalFile.relativeToOrNull(folder.canonicalFile)?.takeUnless { it.path.startsWith("..") }
        val id = UUID.randomUUID().toString()
        dataset.sql(ProjectFormat.RASTERS_SCHEMA)
        dataset.sql(
            "INSERT INTO ${ProjectFormat.RASTERS_TABLE} (id, name, path, added, info) VALUES " +
                "(${quote(id)}, ${quote(chosen)}, ${quote(inside?.path ?: file.canonicalPath)}, ${quote(Instant.now().toString())}, ${quote(info.toString())})",
        )
        // Among the layers a raster goes over the other rasters, or with none over the basemaps: under what is drawn on it.
        if (mixed) {
            val now = nodes()
            val top = LayerTree.tree(now).map { it.first.id }.filter { it != id }
            val others = rasters.map { it.id }.toSet()
            val at = top.indexOfFirst { it in others }.takeIf { it >= 0 } ?: top.indexOfFirst { it.startsWith(Basemaps.PREFIX) }.takeIf { it >= 0 } ?: top.size
            arrange(LayerTree.move(now, id, null, at))
        }
        return rasters.single { it.id == id }
    }

    /** Keeps [info] as what raster [name]'s file now is, after it was probed again. Saved at once. */
    fun setRasterInfo(name: String, info: JsonObject) {
        val found = rasters.firstOrNull { it.name == name } ?: throw IllegalArgumentException("there is no raster $name")
        dataset.sql("UPDATE ${ProjectFormat.RASTERS_TABLE} SET info = ${quote(info.toString())} WHERE id = ${quote(found.id)}")
    }

    /** Takes raster [name] out of the project; its file stays. */
    fun removeRaster(name: String) {
        val found = rasters.firstOrNull { it.name == name } ?: throw IllegalArgumentException("there is no raster $name")
        dataset.sql("DELETE FROM ${ProjectFormat.RASTERS_TABLE} WHERE id = ${quote(found.id)}")
        dataset.sql(ProjectFormat.DISPLAY_SCHEMA)
        dataset.sql("DELETE FROM ${ProjectFormat.DISPLAY_TABLE} WHERE layer_id = ${quote(found.id)}")
        dataset.sql(ProjectFormat.STYLE_SCHEMA)
        dataset.sql("DELETE FROM ${ProjectFormat.STYLE_TABLE} WHERE layer_id = ${quote(found.id)}")
    }

    /**
     * Draws raster [name] as [render] (one of [RENDERS]): as it is, a
     * single band in grey; its hillshade; or coloured by height. Kept in the
     * style table under the raster's id; saved at once, not undone.
     */
    fun setRasterRender(name: String, render: String) = setRasterLook(name, render = render)

    /**
     * Sets how raster [name] is drawn: [render] (one of [RENDERS]) and where
     * its hillshade is lit from, [light] (one of [LIGHTS]), and the colours
     * it runs through when coloured by height, [ramp] (one of [RAMPS]), and
     * the heights it is broken into bands at, [breaks] (rising, at most
     * [MAX_BREAKS]; empty for none), and whether that relief is shaded too,
     * [shade]; what is left out stays as it is. Kept in
     * the style table under the raster's id, nothing when all are the
     * defaults; saved at once, not undone.
     */
    fun setRasterLook(name: String, render: String? = null, light: String? = null, ramp: String? = null, breaks: List<Double>? = null, shade: Boolean? = null) {
        val found = rasters.firstOrNull { it.name == name } ?: throw IllegalArgumentException("there is no raster $name")
        require(render == null || render in RENDERS) { "render is one of ${RENDERS.joinToString()}" }
        require(light == null || light in LIGHTS) { "light is one of ${LIGHTS.joinToString()}" }
        require(ramp == null || ramp in RAMPS) { "ramp is one of ${RAMPS.joinToString()}" }
        require(breaks == null || validBreaks(breaks)) { "breaks rise, at most $MAX_BREAKS of them" }
        val r = render ?: found.render
        val l = light ?: found.light
        val c = ramp ?: found.ramp
        val b = breaks ?: found.breaks
        val h = shade ?: found.shade
        dataset.sql(ProjectFormat.STYLE_SCHEMA)
        if (r == DEFAULT_RENDER && l == DEFAULT_LIGHT && c == DEFAULT_RAMP && b.isEmpty() && !h) {
            dataset.sql("DELETE FROM ${ProjectFormat.STYLE_TABLE} WHERE layer_id = ${quote(found.id)}")
        } else {
            val style = buildJsonObject {
                put("kind", "raster")
                put("render", r)
                if (l != DEFAULT_LIGHT) put("light", l)
                if (c != DEFAULT_RAMP) put("ramp", c)
                if (b.isNotEmpty()) putJsonArray("breaks") { b.forEach { add(it) } }
                if (h) put("shade", true)
            }
            dataset.sql("INSERT OR REPLACE INTO ${ProjectFormat.STYLE_TABLE} (layer_id, style) VALUES (${quote(found.id)}, ${quote(style.toString())})")
        }
    }

    /** A saved map view: where the map looked, how far in (zoom) and how turned (bearing, degrees). */
    data class Bookmark(val id: Long, val name: String, val longitude: Double, val latitude: Double, val zoom: Double, val bearing: Double)

    /** The saved map views, oldest first. */
    val bookmarks: List<Bookmark>
        get() {
            val made = rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.BOOKMARKS_TABLE}'").isNotEmpty()
            if (!made) return emptyList()
            // The id under another name: GDAL takes an integer primary key, even renamed, for the feature id and leaves it out.
            return rows(dataset, "SELECT CAST(id AS TEXT) AS bookmark, name, longitude, latitude, zoom, bearing FROM ${ProjectFormat.BOOKMARKS_TABLE} ORDER BY id").map {
                Bookmark(
                    it.getValue("bookmark")!!.toLong(), it.getValue("name").orEmpty(),
                    it.getValue("longitude")!!.toDouble(), it.getValue("latitude")!!.toDouble(),
                    it.getValue("zoom")!!.toDouble(), it["bearing"]?.toDoubleOrNull() ?: 0.0,
                )
            }
        }

    /** Saves a map view as [name]; saved in the project at once, not undone. */
    fun addBookmark(name: String, longitude: Double, latitude: Double, zoom: Double, bearing: Double): Bookmark {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "a bookmark needs a name" }
        require(longitude in -180.0..180.0 && latitude in -90.0..90.0) { "longitude and latitude in degrees" }
        dataset.sql(ProjectFormat.BOOKMARKS_SCHEMA)
        dataset.sql(
            "INSERT INTO ${ProjectFormat.BOOKMARKS_TABLE} (name, longitude, latitude, zoom, bearing, created) VALUES " +
                "(${quote(trimmed)}, $longitude, $latitude, $zoom, $bearing, ${quote(java.time.Instant.now().toString())})",
        )
        return bookmarks.last()
    }

    /** Deletes the bookmark [id]; saved at once, not undone. */
    fun deleteBookmark(id: Long) {
        require(bookmarks.any { it.id == id }) { "there is no bookmark $id" }
        dataset.sql("DELETE FROM ${ProjectFormat.BOOKMARKS_TABLE} WHERE id = $id")
    }

    /** How a layer or basemap shows: its place in the list when set, whether it shows, and its opacity from 0 to 1. */
    data class Display(val sort: Int? = null, val visible: Boolean = true, val opacity: Double = 1.0, val parent: String? = null)

    /**
     * A group in the layer list (ADR 0017): its stable [id], its name, whether
     * it is a [vector] layer (its points, lines and areas tables of their own),
     * and its place and whether it shows.
     */
    data class Group(val id: String, val name: String, val vector: Boolean, val display: Display = Display())

    /** The layer list's groups, in no order; [tree] puts them in place. */
    var groups: List<Group> = readGroups(dataset)
        private set

    /**
     * The layer list as a tree: the nodes at the top in order, a layer alone or
     * a group with its layers in order, the first drawn on top.
     */
    val tree: List<Pair<Group?, List<Layer>>>
        get() {
            val byKey = layers.associateBy { it.id }
            val groupsByKey = groups.associateBy { groupKey(it.id) }
            return LayerTree.tree(treeNodes(layers, groups)).mapNotNull { (node, children) ->
                if (node.group) {
                    groupsByKey[node.id]?.let { it to children.mapNotNull { c -> byKey[c.id] } }
                } else {
                    byKey[node.id]?.let { null to listOf(it) }
                }
            }
        }

    /** One line of the layer list: a layer, a raster or a basemap. */
    sealed interface Entry {
        data class OfLayer(val layer: Layer) : Entry
        data class OfRaster(val raster: Raster) : Entry
        data class OfBasemap(val basemap: Basemap) : Entry
    }

    /** The whole layer list (ADR 0017), layers, rasters and basemaps in one: the nodes at the top in order, one alone or a group with what is in it, the first drawn on top. */
    val list: List<Pair<Group?, List<Entry>>>
        get() {
            val byKey = layers.associate { it.id to Entry.OfLayer(it) } + rasters.associate { it.id to Entry.OfRaster(it) } + basemaps.list.associate { Basemaps.key(it.id) to Entry.OfBasemap(it) }
            val groupsByKey = groups.associateBy { groupKey(it.id) }
            return LayerTree.tree(nodes()).mapNotNull { (node, children) ->
                if (node.group) groupsByKey[node.id]?.let { it to children.mapNotNull { c -> byKey[c.id] } } else byKey[node.id]?.let { null to listOf(it) }
            }
        }

    // Whether rasters and basemaps have places among the layers. Until something is moved they have not, as in a project of
    // before: the rasters are under all layers and the basemaps under all rasters, each numbered from 0 on its own.
    private val mixed: Boolean get() = rows(dataset, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = '${ProjectFormat.TREE_KEY}'").isNotEmpty()

    // Every node of the layer list: layers, groups, rasters and basemaps.
    private fun nodes(): List<TreeNode> {
        val own = treeNodes(layers, groups)
        val rasters = rasters
        if (!mixed) return LayerTree.over(own, rasters.map { it.id } + basemaps.list.map { Basemaps.key(it.id) })
        val display = readDisplay(dataset)
        val maps = basemaps.list.map { b -> TreeNode(Basemaps.key(b.id), group = false, sort = display[Basemaps.key(b.id)]?.sort) }
        return LayerTree.whole(
            own + rasters.map { TreeNode(it.id, group = false, parent = it.display.parent, sort = it.display.sort) } + maps,
            rasters.map { it.id } + maps.sortedBy { it.sort ?: -1 }.map { it.id },
        )
    }

    /** Whether layer [layer] shows on the map: its own switch, and its group's. */
    fun shows(layer: Layer): Boolean = shows(layer.display)

    /** Whether raster [raster] shows on the map: its own switch, and its group's. */
    fun shows(raster: Raster): Boolean = shows(raster.display)

    private fun shows(display: Display): Boolean = display.visible && (display.parent?.let { key -> groups.firstOrNull { groupKey(it.id) == key } }?.display?.visible ?: true)

    /**
     * Makes a group named [name], a [vector] layer or not, with layers [inside]
     * in it in that order, where the first of them was (on top without any);
     * saved at once, not undone.
     */
    fun createGroup(name: String, vector: Boolean = false, inside: List<String> = emptyList()): Group {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= ProjectFormat.MAX_NAME) { "a group name has 1 to ${ProjectFormat.MAX_NAME} characters" }
        require(groups.none { it.name.equals(trimmed, ignoreCase = true) }) { "there is a group $trimmed already" }
        val ids = inside.map { n -> layers.firstOrNull { it.name == n }?.id ?: throw IllegalArgumentException("there is no layer $n") }
        val id = UUID.randomUUID().toString()
        try {
            dataset.transaction {
                dataset.sql(ProjectFormat.GROUPS_SCHEMA)
                dataset.sql("INSERT INTO ${ProjectFormat.GROUPS_TABLE} (id, name, vector) VALUES (${quote(id)}, ${quote(trimmed)}, ${if (vector) 1 else 0})")
                // Where the first layer is at the top (or the group it is in), before it goes in.
                val at = ids.firstOrNull()?.let { first ->
                    val tree = LayerTree.tree(nodes())
                    tree.indexOfFirst { (node, children) -> node.id == first || children.any { it.id == first } }.takeIf { it >= 0 }
                } ?: 0
                reload()
                var nodes = nodes()
                nodes = placed(nodes, LayerTree.move(nodes, groupKey(id), null, at))
                for ((i, layer) in ids.withIndex()) nodes = placed(nodes, LayerTree.move(nodes, layer, groupKey(id), i))
                writePlaces(nodes)
            }
        } finally {
            reload()
        }
        return groups.single { it.id == id }
    }

    /**
     * Adds to the vector layer of [layer] (ADR 0017) a part for features of
     * [geometry] (POINT, LINESTRING or POLYGON): a table of its own with the
     * fields, CRS and look of [layer] ([color], #rrggbb, when [layer] has no
     * style of its own), named after the vector layer and the kind in
     * [language] (断层 线), last in it. A layer in no vector layer yet becomes
     * one: a group named after it, where it was. Saved at once, not undone.
     */
    fun createPart(layer: String, geometry: String, language: String, color: String? = null): Layer {
        val source = layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
        val template = requireNotNull(Templates.forGeometry(geometry)) { "a part holds POINT, LINESTRING or POLYGON" }
        // A layer of mixed geometry takes every kind: it needs no parts.
        val own = requireNotNull(Templates.forGeometry(kindOf(source.geometry) ?: "")) { "$layer takes every kind already" }
        require(own != template) { "$layer holds them already" }
        var group = groups.firstOrNull { it.vector && groupKey(it.id) == source.display.parent }
        group?.let { g -> require(layers.none { it.display.parent == groupKey(g.id) && kindOf(it.geometry) == geometry }) { "${g.name} has its part already" } }
        if (group == null) {
            val base = source.name
            val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> groups.none { it.name.equals(n, ignoreCase = true) } }
            group = createGroup(name, vector = true, inside = listOf(source.name))
        }
        val name = freeLayerName("${group.name} ${Templates.partName(geometry, language)}")
        val fields = VectorLayerStore(dataset, source.name).fields.filter { it.type != FieldType.OTHER } // fields GeoCrew cannot edit stay behind
        // A field template goes with the kind; another (a track's) stays with its layer.
        val fieldTemplates = listOf("POINT", "LINESTRING", "POLYGON").mapNotNull(Templates::forGeometry).map { it.id }
        val kept = if (source.template in fieldTemplates) template.id else null
        added(name, geometry, source.srs ?: "EPSG:4490", kept, fields)
        for (f in fields) {
            f.range?.let { FieldConstraints.set(dataset, name, f.name, it) }
            f.options?.let { FieldConstraints.setOptions(dataset, name, f.name, it) }
        }
        layers = readLayers(dataset)
        val made = layers.single { it.name == name }
        copyForm(source, made)
        val style = styles[source.id]
        if (style != null) {
            dataset.sql("INSERT OR REPLACE INTO ${ProjectFormat.STYLE_TABLE} (layer_id, style) VALUES (${quote(made.id)}, ${quote(style.toString())})")
        } else if (color != null) {
            setStyle(name, buildJsonObject { put("color", color) })
        }
        move(layer = name, into = group.id, index = Int.MAX_VALUE / 2)
        return layers.single { it.name == name }
    }

    /** Renames group [id]; saved at once. */
    fun renameGroup(id: String, to: String) {
        val trimmed = to.trim()
        require(groups.any { it.id == id }) { "there is no group $id" }
        require(trimmed.isNotEmpty() && trimmed.length <= ProjectFormat.MAX_NAME) { "a group name has 1 to ${ProjectFormat.MAX_NAME} characters" }
        require(groups.none { it.id != id && it.name.equals(trimmed, ignoreCase = true) }) { "there is a group $trimmed already" }
        dataset.sql("UPDATE ${ProjectFormat.GROUPS_TABLE} SET name = ${quote(trimmed)} WHERE id = ${quote(id)}")
        reload()
    }

    /** Takes group [id] away; its layers stay, at its place at the top. Saved at once. */
    fun removeGroup(id: String) {
        require(groups.any { it.id == id }) { "there is no group $id" }
        val places = LayerTree.ungroup(nodes(), groupKey(id))
        try {
            dataset.transaction {
                writePlaces(places)
                dataset.sql("DELETE FROM ${ProjectFormat.GROUPS_TABLE} WHERE id = ${quote(id)}")
                dataset.sql("DELETE FROM ${ProjectFormat.DISPLAY_TABLE} WHERE layer_id = ${quote(groupKey(id))}")
            }
        } finally {
            reload()
        }
    }

    /** Shows or hides group [id], and with it its layers; saved at once. */
    fun setGroupDisplay(id: String, visible: Boolean) {
        require(groups.any { it.id == id }) { "there is no group $id" }
        dataset.sql(ProjectFormat.DISPLAY_SCHEMA)
        dataset.sql("INSERT OR IGNORE INTO ${ProjectFormat.DISPLAY_TABLE} (layer_id) VALUES (${quote(groupKey(id))})")
        dataset.sql("UPDATE ${ProjectFormat.DISPLAY_TABLE} SET visible = ${if (visible) 1 else 0} WHERE layer_id = ${quote(groupKey(id))}")
        reload()
    }

    /**
     * Moves layer [layer], raster [raster], basemap [basemap] (by its id) or
     * group [group] to place [index] (0 first) among all the nodes of group
     * [into] (null for the top; a group and a basemap always go at the top);
     * saved at once.
     */
    fun move(layer: String? = null, group: String? = null, into: String? = null, index: Int, raster: String? = null, basemap: String? = null) {
        require(listOfNotNull(layer, group, raster, basemap).size == 1) { "a layer, a raster, a basemap or a group: one of them" }
        require(basemap == null || into == null) { "a basemap goes in no group" }
        val key = when {
            layer != null -> layers.firstOrNull { it.name == layer }?.id ?: throw IllegalArgumentException("there is no layer $layer")
            group != null -> group.takeIf { g -> groups.any { it.id == g } }?.let(::groupKey) ?: throw IllegalArgumentException("there is no group $group")
            raster != null -> rasters.firstOrNull { it.name == raster }?.id ?: throw IllegalArgumentException("there is no raster $raster")
            else -> basemaps.list.firstOrNull { it.id == basemap }?.let { Basemaps.key(it.id) } ?: throw IllegalArgumentException("there is no basemap $basemap")
        }
        val parent = into?.let { g -> g.takeIf { groups.any { it.id == g } }?.let(::groupKey) ?: throw IllegalArgumentException("there is no group $g") }
        require(index >= 0) { "a place is 0 or more" }
        // A vector layer's points, lines and areas are its parts: nothing else goes in.
        require(raster == null || groups.none { it.vector && groupKey(it.id) == parent }) { "a raster is no part of a vector layer" }
        arrange(LayerTree.move(nodes(), key, parent, index))
    }

    // Writes [places], of every node the tree has, all or none.
    private fun arrange(places: Map<String, Place>) {
        try {
            dataset.transaction { writePlaces(places) }
        } finally {
            reload()
        }
    }

    // [nodes] with the places given.
    private fun placed(nodes: List<TreeNode>, places: Map<String, Place>): List<TreeNode> =
        nodes.map { n -> places[n.id]?.let { n.copy(parent = it.parent, sort = it.sort) } ?: n }

    // Every node's place, as the tree has it, rasters and basemaps too: from then on they are among the layers.
    private fun writePlaces(nodes: List<TreeNode>) = writePlaces(nodes.associate { it.id to Place(it.parent, it.sort ?: 0) })

    private fun writePlaces(places: Map<String, Place>) {
        dataset.sql(ProjectFormat.DISPLAY_SCHEMA)
        if (rows(dataset, "PRAGMA table_info(${ProjectFormat.DISPLAY_TABLE})").none { it["name"] == "parent" }) dataset.sql(ProjectFormat.DISPLAY_PARENT)
        for ((key, place) in places) {
            dataset.sql("INSERT OR IGNORE INTO ${ProjectFormat.DISPLAY_TABLE} (layer_id) VALUES (${quote(key)})")
            dataset.sql(
                "UPDATE ${ProjectFormat.DISPLAY_TABLE} SET sort = ${place.sort}, parent = ${place.parent?.let(::quote) ?: "NULL"} WHERE layer_id = ${quote(key)}",
            )
        }
        dataset.sql("INSERT OR IGNORE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES ('${ProjectFormat.TREE_KEY}', '1')")
    }

    private fun reload() {
        groups = readGroups(dataset)
        layers = readLayers(dataset)
    }

    /** The maps shown under the layers, or among them once moved there. */
    val basemaps: Basemaps = Basemaps({ this.dataset }) { wanted, moved ->
        if (!mixed) return@Basemaps false
        // One just added has no place yet.
        val top = LayerTree.tree(nodes().filter { it.sort != null || !it.id.startsWith(Basemaps.PREFIX) }).map { it.first.id }
        writePlaces(LayerTree.follow(top, wanted.map(Basemaps::key), moved?.let(Basemaps::key)) { it.startsWith(Basemaps.PREFIX) }.withIndex().associate { (i, id) -> id to Place(null, i) })
        reload()
        true
    }

    /**
     * Shows or hides layer [layer] or basemap [basemap] (by its id) and sets
     * its opacity; saved in the project at once. Not part of editing: it is not
     * undone and needs no save.
     */
    fun setDisplay(layer: String? = null, basemap: String? = null, visible: Boolean? = null, opacity: Double? = null, raster: String? = null) {
        val id = when {
            layer != null -> layers.firstOrNull { it.name == layer }?.id ?: throw IllegalArgumentException("there is no layer $layer")
            basemap != null -> basemaps.list.firstOrNull { it.id == basemap }?.let { Basemaps.key(it.id) } ?: throw IllegalArgumentException("there is no basemap $basemap")
            raster != null -> rasters.firstOrNull { it.name == raster }?.id ?: throw IllegalArgumentException("there is no raster $raster")
            else -> throw IllegalArgumentException("a layer, a basemap or a raster")
        }
        require(opacity == null || opacity in 0.0..1.0) { "opacity goes from 0 to 1" }
        dataset.sql(ProjectFormat.DISPLAY_SCHEMA)
        dataset.sql("INSERT OR IGNORE INTO ${ProjectFormat.DISPLAY_TABLE} (layer_id) VALUES (${quote(id)})")
        if (visible != null) dataset.sql("UPDATE ${ProjectFormat.DISPLAY_TABLE} SET visible = ${if (visible) 1 else 0} WHERE layer_id = ${quote(id)}")
        if (opacity != null) dataset.sql("UPDATE ${ProjectFormat.DISPLAY_TABLE} SET opacity = $opacity WHERE layer_id = ${quote(id)}")
        layers = readLayers(dataset)
    }

    /**
     * Puts the layers in the order of [names], every layer once, the first
     * drawn on top; saved at once. Layers stay in their groups: the order
     * within a group follows [names], and a group goes where its first layer
     * is named (an empty one last).
     */
    fun setOrder(names: List<String>) {
        require(names.size == layers.size && names.toSet() == layers.map { it.name }.toSet()) { "name every layer once" }
        val at = names.withIndex().associate { (i, n) -> layers.single { it.name == n }.id to i }
        val places = LinkedHashMap<String, Place>()
        // A group goes by its first layer, one with nothing in it after all; one of rasters alone lies among the layers as a raster does.
        val tree = LayerTree.tree(nodes())
        fun rank(node: TreeNode, children: List<TreeNode>): Int? =
            if (!node.group) at[node.id] else if (children.isEmpty()) Int.MAX_VALUE else children.mapNotNull { at[it.id] }.minOrNull()
        val wanted = tree.mapNotNull { (node, children) -> rank(node, children)?.let { node.id to it } }.sortedBy { it.second }.map { it.first }
        LayerTree.reorder(tree.map { it.first.id }, wanted).forEachIndexed { i, id -> places[id] = Place(null, i) }
        for ((node, children) in tree) {
            val own = children.map { it.id }
            LayerTree.reorder(own, own.filter { it in at }.sortedBy(at::getValue)).forEachIndexed { j, id -> places[id] = Place(node.id, j) }
        }
        try {
            dataset.transaction { writePlaces(places) }
        } finally {
            reload()
        }
    }

    /** The layers, in the order they were made. */
    var layers: List<Layer> = layers
        private set

    val attachments: File get() = File(folder, ProjectFormat.ATTACHMENTS)

    /** The project's GeoPackage. */
    val file: File get() = File(folder, "$name.gpkg")

    /** The folder of the project's daily snapshots. */
    val snapshots: File get() = File(folder, ProjectFormat.SNAPSHOTS)

    /** The days the project has a snapshot of (2026-11-27), newest first. */
    val snapshotDays: List<String>
        get() = snapshots.listFiles { f -> SNAPSHOT_NAME.matches(f.name) }.orEmpty().map { it.name.removeSuffix(".gpkg") }.sortedDescending()

    // A consistent copy of the project's file at [target], as a snapshot is made (VACUUM INTO), written under another name first.
    internal fun keepCopy(target: File) {
        check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true) { "cannot make the folder ${target.parentFile}" }
        val part = File(target.parentFile, ".${target.name}.part")
        part.delete()
        try {
            dataset.sql("VACUUM INTO ${quote(part.path)}")
            VectorDataset.open(part.path, update = true).use { it.sql("PRAGMA journal_mode=DELETE") }
            check(part.renameTo(target)) { "cannot name the copy $target" }
        } finally {
            part.delete()
        }
    }

    /** Why the day's snapshot could not be made when the project opened; null when it was, or was there already. */
    var snapshotFailure: String? = null
        internal set

    /** [snapshotFailure], said once: later calls give null. */
    fun takeSnapshotFailure(): String? = snapshotFailure.also { snapshotFailure = null }

    /**
     * Makes the snapshot of [day] unless there is one (ADR 0004): a consistent
     * copy of the project's GeoPackage, made by SQLite itself (VACUUM INTO, as
     * GDAL gives no way to its backup interface), written under another name and
     * then named after the date, in rollback-journal mode so it is a file of its
     * own. Only the newest [keep] stay. The attachments are not copied: their
     * files are never changed or deleted by edits. Returns the snapshot made, or
     * null when the day had one.
     */
    fun snapshot(day: LocalDate = LocalDate.now(), keep: Int = SNAPSHOTS_KEPT): File? {
        val target = File(snapshots, "$day.gpkg")
        if (target.exists()) return null
        check(snapshots.isDirectory || snapshots.mkdirs()) { "cannot make the folder $snapshots" }
        val part = File(snapshots, ".$day.part.gpkg")
        part.delete()
        try {
            dataset.sql("VACUUM INTO ${quote(part.path)}")
            VectorDataset.open(part.path, update = true).use { it.sql("PRAGMA journal_mode=DELETE") }
            check(part.renameTo(target)) { "cannot name the snapshot $target" }
        } finally {
            part.delete()
        }
        snapshots.listFiles { f -> SNAPSHOT_NAME.matches(f.name) }.orEmpty().sortedByDescending { it.name }.drop(keep).forEach { it.delete() }
        return target
    }

    /**
     * Moves what is in the write-ahead log into the GeoPackage itself, so a copy
     * of the file has every saved change (ADR 0004: before exporting or sharing).
     */
    fun checkpoint() {
        // One row: busy, the frames in the log, the frames moved; another reader can stop it part-way.
        val row = Json.parseToJsonElement(dataset.sql("PRAGMA wal_checkpoint(TRUNCATE)")).jsonArray.single()
            .jsonObject.getValue("properties").jsonObject.values.map { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull() }
        check(row.size == 3 && row[0] == 0L && row[1] == row[2]) { "the project is busy; try again" }
    }

    /**
     * Adds field [name] of [type] to [layer] (ADR 0004: it gets a stable id). GDAL
     * sees it once the project is opened again, see [Projects.reopen].
     */
    fun addField(layer: String, name: String, type: FieldType) = addField(layer, name, type, UUID.randomUUID().toString())

    /**
     * Adds field [name] of [type] to [layer] with the id [id] the team's
     * workspace gave it (protocol v1 7.2), so that values go by the same id here
     * and there. Open the project again afterwards, see [Projects.reopen].
     */
    internal fun addField(layer: String, name: String, type: FieldType, id: String) {
        require(layers.any { it.name == layer }) { "there is no layer $layer" }
        val column = when (type) {
            FieldType.STRING -> "TEXT"
            FieldType.REAL -> "REAL"
            FieldType.INTEGER, FieldType.INTEGER64 -> "INTEGER"
            FieldType.DATE -> "DATE"
            FieldType.DATETIME -> "DATETIME"
            FieldType.BOOLEAN -> "BOOLEAN"
            FieldType.OTHER -> throw IllegalArgumentException("a field cannot be of type other")
        }
        dataset.sql("ALTER TABLE ${ProjectFormat.identifier(layer)} ADD COLUMN ${ProjectFormat.identifier(name)} $column")
        dataset.sql("INSERT INTO ${ProjectFormat.FIELDS_TABLE} VALUES (${quote(layer)}, ${quote(name)}, ${quote(id)})")
    }

    /**
     * Field [column] of [layer] (id [layerId]) takes the id [to] the team's
     * workspace has for a field of its name and kind (protocol v1 7.4): two
     * members made the same field offline, and its values go into one. Its
     * values still to send go by the new id too.
     */
    internal fun adoptFieldId(layer: String, layerId: String, column: String, to: String) {
        val from = Outbox.fieldIds(dataset, layer)[column] ?: return
        dataset.sql("UPDATE ${ProjectFormat.FIELDS_TABLE} SET id = ${quote(to)} WHERE table_name = ${quote(layer)} AND column_name = ${quote(column)}")
        // What the layers' forms say by the old id they say by the new one.
        for ((id, form) in forms) LayerForm.readdressed(form, id, layerId, from, to).takeIf { it != form }?.let { setForm(id, it) }
        val outbox = rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(ProjectFormat.OUTBOX_TABLE)}").isNotEmpty()
        if (outbox) dataset.sql("UPDATE ${ProjectFormat.OUTBOX_TABLE} SET field = ${quote(to)} WHERE layer_id = ${quote(layerId)} AND field = ${quote(from)}")
    }

    /**
     * The names of [layer]'s fields as the file has them now, its fid and
     * geometry aside: GDAL's own list waits till the project is opened again,
     * and sync changes several fields in one go (protocol v1 7.4).
     */
    fun fieldNames(layer: String): List<String> {
        require(layers.any { it.name == layer }) { "there is no layer $layer" }
        val geometry = rows(dataset, "SELECT column_name FROM gpkg_geometry_columns WHERE table_name = ${quote(layer)}").mapNotNull { it["column_name"] }
        return rows(dataset, "SELECT name, pk FROM pragma_table_info(${quote(layer)})").filter { it["pk"] == "0" && it["name"] !in geometry }.mapNotNull { it["name"] }
    }

    /** Throws unless field [field] of [layer] can be named [to]: a name of its own in the layer, in any case, that fits. */
    fun checkFieldRename(layer: String, field: String, to: String) {
        val names = fieldNames(layer)
        require(field in names) { "$layer has no field $field" }
        require(to != field) { "the field is already called $to" }
        require(to.isNotEmpty() && to == to.trim() && to.length <= ProjectFormat.MAX_NAME) {
            "a field name has 1 to ${ProjectFormat.MAX_NAME} characters, without spaces at either end"
        }
        require((names - field + Workspace.RESERVED).none { it.equals(to, ignoreCase = true) }) { "the layer already has a field $to" }
    }

    /**
     * Renames field [field] of [layer] to [to] in the file (GDAL keeps
     * GeoPackage's own tables in step) and in GeoCrew's: its values and its
     * stable id stay (ADR 0004), and the layer's style, label (ADR 0006) and
     * filter (ADR 0007) follow it. Open the project again afterwards, see
     * [Projects.reopen]. Whether the filter may name the field without double
     * quotes too: there it is left as it was, for the user to look at.
     */
    fun renameField(layer: String, field: String, to: String): Boolean {
        checkFieldRename(layer, field, to)
        val id = layers.single { it.name == layer }.id
        val table = ProjectFormat.identifier(layer)
        return Children.apart({ dataset }, ::relearn) { changing {
            FieldConstraints.renamingColumn(dataset, layer, field, to) {
                // SQLite takes column names in any case as the same, so a change of case goes by way of another name.
                val via = if (to.equals(field, ignoreCase = true)) "geocrew_" + UUID.randomUUID().toString().replace("-", "") else field
                if (via != field) dataset.sql("ALTER TABLE $table RENAME COLUMN ${ProjectFormat.identifier(field)} TO ${ProjectFormat.identifier(via)}")
                dataset.sql("ALTER TABLE $table RENAME COLUMN ${ProjectFormat.identifier(via)} TO ${ProjectFormat.identifier(to)}")
            }
            dataset.sql("UPDATE ${ProjectFormat.FIELDS_TABLE} SET column_name = ${quote(to)} WHERE table_name = ${quote(layer)} AND column_name = ${quote(field)}")
            restyle(id, field, to)
            TableLooks.renamed(dataset, id, field, to)
            forms[id]?.let { had -> LayerForm.renamed(had, field, to).takeIf { it != had }?.let { setForm(id, it) } }
            val filter = filter(id) ?: return@changing false
            val now = Filters.renamed(filter, field, to)
            if (now != filter) dataset.sql("UPDATE ${ProjectFormat.FILTER_TABLE} SET expression = ${quote(now)} WHERE layer_id = ${quote(id)}")
            Filters.bareName(filter, field)
        } }
    }

    /** Throws unless [layer] has field [field] to delete. */
    fun checkFieldDelete(layer: String, field: String) {
        require(field in fieldNames(layer)) { "$layer has no field $field" }
    }

    /**
     * Deletes field [field] of [layer], every value in it with it, from the
     * file and from GeoCrew's tables; the layer's style no longer colours by
     * it nor labels with it (ADR 0006). It cannot be undone. Open the project
     * again afterwards, see [Projects.reopen]. A filter that uses the field
     * (ADR 0007) says nothing without it and goes: whether one did.
     */
    fun deleteField(layer: String, field: String): Boolean {
        checkFieldDelete(layer, field)
        val id = layers.single { it.name == layer }.id
        val fieldId = Outbox.fieldIds(dataset, layer)[field]
        return Children.apart({ dataset }, ::relearn) { changing {
            fieldId?.let { Outbox.forgetField(dataset, id, it) }
            FieldConstraints.columnDropped(dataset, layer, field)
            dataset.sql("ALTER TABLE ${ProjectFormat.identifier(layer)} DROP COLUMN ${ProjectFormat.identifier(field)}")
            dataset.sql("DELETE FROM ${ProjectFormat.FIELDS_TABLE} WHERE table_name = ${quote(layer)} AND column_name = ${quote(field)}")
            restyle(id, field, null)
            val filtered = filter(id)?.let { Filters.uses(it, field) } == true
            if (filtered) dataset.sql("DELETE FROM ${ProjectFormat.FILTER_TABLE} WHERE layer_id = ${quote(id)}")
            filtered
        } }
    }

    // Layer [id]'s filter as the file has it; null for none. A project has the table once a filter was set.
    private fun filter(id: String): String? {
        val made = rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.FILTER_TABLE}'").isNotEmpty()
        return if (made) rows(dataset, "SELECT expression FROM ${ProjectFormat.FILTER_TABLE} WHERE layer_id = ${quote(id)}").firstOrNull()?.get("expression") else null
    }

    /**
     * Lets number field [field] of [layer] take only the numbers in [range],
     * or with null any (ADR 0004: a GeoPackage range constraint, which GDAL
     * and QGIS read). Edits keep to it from then on; values already in the
     * layer stay. Saved at once, not undone, like a style.
     */
    fun setFieldRange(layer: String, field: String, range: ValueRange?) {
        require(layers.any { it.name == layer }) { "there is no layer $layer" }
        val found = VectorLayerStore(dataset, layer).fields.firstOrNull { it.name == field } ?: throw IllegalArgumentException("$layer has no field $field")
        require(range == null || found.type in NUMBERS) { "only number fields have ranges, and $field is ${found.type.name.lowercase()}" }
        changing { FieldConstraints.set(dataset, layer, field, range) }
    }

    /**
     * Lets text field [field] of [layer] take only one of [options], in that
     * order, or nothing; with null or none, any text (ADR 0004: a GeoPackage
     * enum constraint, which GDAL and QGIS read). Blank and repeated options
     * go. Edits keep to it from then on; values already in the layer stay.
     * Saved at once, not undone, like a range. The options as kept.
     */
    fun setFieldOptions(layer: String, field: String, options: List<String>?): List<String>? {
        require(layers.any { it.name == layer }) { "there is no layer $layer" }
        val found = VectorLayerStore(dataset, layer).fields.firstOrNull { it.name == field } ?: throw IllegalArgumentException("$layer has no field $field")
        require(found.type == FieldType.STRING) { "only text fields have options, and $field is ${found.type.name.lowercase()}" }
        val kept = options?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.ifEmpty { null }
        changing { FieldConstraints.setOptions(dataset, layer, field, kept) }
        return kept
    }

    // [change] all or nothing: a column renamed or dropped without GeoCrew's rows would leave them pointing nowhere.
    private fun <T> changing(change: () -> T): T = dataset.transaction(change)

    /** The fields [style] draws or labels layer [id] by that the layer has not. */
    internal fun missing(id: String, style: JsonElement): Set<String> {
        if (style !is JsonObject) return emptySet()
        val fields = VectorLayerStore(dataset, layers.first { it.id == id }.name).fields.map { it.name }
        val named = listOf("field", "label").mapNotNull { (style[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty) }
        val ruled = (rulesOf(style) + listOfNotNull(labelExprOf(style))).flatMap(Filters::quotedNames).filter { n -> !n.equals("fid", ignoreCase = true) && fields.none { it.equals(n, ignoreCase = true) } }
        return named.filter { it !in fields }.toSet() + ruled
    }

    // Layer [id]'s style with field [from] called [to] instead; with [to] null, no longer drawn by it (one colour, as
    // before it was) nor labelled with it (as by default), and without the rules that ask for it. A style that uses another
    // field is left as it is, and so is a rule that names the field without double quotes ([Filters.bareName]) when it is renamed.
    internal fun restyle(id: String, from: String, to: String?) {
        val style = styles[id] ?: return
        val drawnBy = (style["field"] as? JsonPrimitive)?.contentOrNull == from
        val labelled = (style["label"] as? JsonPrimitive)?.contentOrNull == from
        val rules = (style["rules"] as? JsonArray)?.mapNotNull { rule ->
            val where = ((rule as? JsonObject)?.get("where") as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull rule
            when {
                to != null -> JsonObject(rule + ("where" to JsonPrimitive(Filters.renamed(where, from, to))))
                Filters.uses(where, from) -> null
                else -> rule
            }
        }
        val ruled = rules != null && JsonArray(rules) != style["rules"]
        val words = labelExprOf(style)
        val newWords = words?.let { if (to != null) Filters.renamed(it, from, to) else it.takeUnless { w -> Filters.uses(w, from) } }
        if (!drawnBy && !labelled && !ruled && words == newWords) return
        val changed = buildJsonObject {
            for ((key, value) in style) {
                val ours = (key == "field" && drawnBy) || (key == "label" && labelled)
                when {
                    ours && to != null -> put(key, to)
                    ours -> Unit
                    key == "label_expr" -> newWords?.let { put(key, it) }
                    to == null && drawnBy && key in setOf("classes", "ranges") -> Unit
                    key == "rules" && ruled -> if (!rules.isNullOrEmpty()) put(key, JsonArray(rules))
                    key == "kind" && ruled && rules.isNullOrEmpty() -> put(key, "single")
                    to == null && drawnBy && key == "kind" -> put(key, "single")
                    else -> put(key, value)
                }
            }
        }
        dataset.sql("UPDATE ${ProjectFormat.STYLE_TABLE} SET style = ${quote(changed.toString())} WHERE layer_id = ${quote(id)}")
    }

    /**
     * Makes layer [name] from [template], its fields named in [language], in CRS
     * [srs] (the template's when null), in the open file: layers being edited
     * carry on, unsaved edits and all.
     */
    fun createLayer(name: String, template: LayerTemplate, language: String, srs: String? = null): Layer = changes.known {
        checkNewName(name)
        if (srs != null) Crs.describe(srs) // a CRS GDAL does not know is refused before anything is made
        added(name, template.geometryType, srs ?: template.crs, template.id, template.fields(language))
        layers = readLayers(dataset)
        putOnTop(name)
        layers.single { it.name == name }
    }

    /**
     * A name for a layer brought in as [wanted]: as it is when it can name a
     * layer, else cut to length, with GeoPackage's and GeoCrew's own prefixes
     * and a symbol at its start kept off by a "_" before them, and numbered when taken (路线 2, 路线 3, ...).
     */
    fun freeLayerName(wanted: String): String = freeName(wanted, dataset.layers)

    /** The names of every layer's table in the file, the hidden ones' too: names no other layer can have. */
    internal val tableNames: List<String> get() = dataset.layers

    /**
     * Copies layer [sourceLayer] of [source] into the project as new layer
     * [name] (ADR 0002's import): its geometry type, its CRS, the fields
     * GeoCrew can edit, and every feature, in one transaction. Like a new
     * layer it is saved at once and not undone; a copy that fails leaves no
     * layer behind. Refused for a layer that does not say its CRS. [shape] gives,
     * for that CRS, what each geometry is to be changed into, if anything;
     * [added] hears the fid each feature had there and the one it has here,
     * and [at] which of how many is next: what it throws ends the copy.
     * [offMap], when given, hears how many have a place the map cannot show, and
     * [beijing], of a layer on Beijing 1954, where it lies of the places that is known in.
     * [dress], when given, makes of the fields and features read what is to go in.
     * [place] is for a layer that does not say its CRS: the one it is in, by the
     * user, and whether it has the northing before the easting.
     */
    fun importLayer(source: VectorDataset, sourceLayer: String, name: String, from: String? = null, shape: (srs: String) -> ((JsonObject) -> JsonObject)? = { null }, added: (Long, Long) -> Unit = { _, _ -> }, at: (Int, Int) -> Unit = { _, _ -> }, offMap: ((Int) -> Unit)? = null, beijing: (Beijing54.Lie) -> Unit = {}, place: Pair<String, Boolean>? = null, dress: ((List<Field>, List<Feature>) -> Pair<List<Field>, List<Feature>>)? = null): Layer = changes.known {
        checkNewName(name)
        val info = Json.parseToJsonElement(source.layerInfo(sourceLayer)).jsonObject
        // One in coordinates of its own would come in and then never show: not on the map, nor in a KML or GeoJSON of it.
        val said = Unplaced.srsOf(source, sourceLayer)
        val srs = said ?: place?.first ?: throw NoCrs("$sourceLayer does not say where on the earth it is")
        val declared = (info["geometryType"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: "GEOMETRY"
        // Fields GeoCrew cannot edit (binary, lists) stay behind; so does a second field of the same name in another case.
        val read = info.getValue("fields").jsonArray.map { f ->
            Field(f.jsonObject.getValue("name").jsonPrimitive.content, FieldType.of(f.jsonObject.getValue("type").jsonPrimitive.content))
        }.filter { it.type != FieldType.OTHER && it.name.isNotBlank() }.distinctBy { it.name.lowercase() }
        val change = if (said == null && place?.second == true) Shapes::swapped else shape(srs)
        val (fields, features) = (pagedFrom(source, sourceLayer) ?: packedFeatures(source.features(sourceLayer))).map(Feature::straight).let { all -> if (change == null) all else all.map { f -> f.copy(geometry = f.geometry?.let(change)) } }.let { all -> if (dress == null) read to all else dress(read, all) }
        // A field called like the layer's own feature id or geometry column takes a number: its values are not those.
        val names = freeOfReserved(fields.map { it.name })
        offMap?.let { say ->
            val onMap = Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
            say(onMap.zip(features).count { (g, f) -> f.geometry != null && (g == null || !Crs.onEarth(g)) })
            Crs.lieOnBeijing54(srs, onMap)?.let(beijing)
        }
        // A Shapefile calls a layer of multi-part lines or areas single-part: such a layer comes in as multi-part.
        val multi = features.any { (it.geometry?.get("type") as? JsonPrimitive)?.contentOrNull?.startsWith("Multi") == true }
        val geometry = if (multi && !declared.startsWith("MULTI") && !declared.startsWith("GEOMETRY")) "MULTI$declared" else declared
        added(name, geometry, srs, null, fields.map { it.copy(name = names.getValue(it.name)) })
        try {
            // Where it came from, as the layer's info says it: GeoPackage's own description of the table.
            if (!from.isNullOrBlank()) dataset.sql("UPDATE gpkg_contents SET description = ${quote(from)} WHERE table_name = ${quote(name)}")
            dataset.transaction {
                for ((i, f) in features.withIndex()) {
                    at(i, features.size)
                    val properties = f.properties.filterKeys { it in names }.mapKeys { names.getValue(it.key) }
                    added(f.fid, dataset.add(name, buildJsonObject { put("geometry", f.geometry ?: JsonNull); put("properties", JsonObject(properties)) }.toString()))
                }
            }
        } catch (e: Throwable) {
            dropHalfMade(name)
            throw e
        }
        layers = readLayers(dataset)
        putOnTop(name)
        layers.single { it.name == name }
    }

    /**
     * Makes layer [name] without shapes, with [fields] and a feature for each of [rows], of which [values] gives the values
     * by the field's place; saved at once and not undone, as an import is. One that fails leaves no layer behind.
     */
    internal fun <T> addTable(name: String, from: String, fields: List<Field>, rows: List<T>, values: (T) -> Map<Int, JsonElement>): Layer = changes.known {
        checkNewName(name)
        // A field called like the layer's own feature id takes a number.
        val names = freeOfReserved(fields.map { it.name })
        val called = fields.map { names.getValue(it.name) }
        added(name, NO_SHAPES, Crs.LONGITUDE_LATITUDE, null, fields.mapIndexed { i, f -> f.copy(name = called[i]) })
        try {
            dataset.sql("UPDATE gpkg_contents SET description = ${quote(from)} WHERE table_name = ${quote(name)}")
            dataset.transaction {
                for ((i, row) in rows.withIndex()) {
                    LongWork.at(i, rows.size)
                    dataset.add(name, buildJsonObject { put("geometry", JsonNull); put("properties", JsonObject(values(row).mapKeys { called[it.key] })) }.toString())
                }
            }
        } catch (e: Throwable) {
            dropHalfMade(name)
            throw e
        }
        layers = readLayers(dataset)
        putOnTop(name)
        layers.single { it.name == name }
    }

    // A big layer of another GeoPackage, read in pages; null for a small one, and for any other format, which has no such tables.
    private fun pagedFrom(source: VectorDataset, layer: String): List<Feature>? =
        if (runCatching { rows(source, "SELECT table_name FROM gpkg_geometry_columns WHERE table_name = ${quote(layer)}") }.getOrNull().isNullOrEmpty()) null else paged(source, layer, ::packedFeatures, null)

    /** Takes layers [names] away again, just imported by an import that is not to be after all. */
    internal fun takeBack(names: List<String>) = changes.known {
        for (name in names) {
            deleteLayer(name)
            layers = readLayers(dataset)
        }
    }

    // Takes new layer [name] away again, what filled it having failed; that failure is what the caller throws, not one of this.
    private fun dropHalfMade(name: String) {
        runCatching {
            layers = readLayers(dataset)
            deleteLayer(name)
        }
        // Without it again: the list would go on offering a layer that is not there.
        runCatching { layers = readLayers(dataset) }
    }

    /**
     * About where the project's data lie (longitude, latitude), by the box GeoPackage keeps for each layer: the middle
     * one of the layers' middles. Null with nothing in it.
     */
    internal fun middle(): Pair<Double, Double>? {
        val boxes = rows(dataset, "SELECT table_name, min_x, min_y, max_x, max_y FROM gpkg_contents WHERE data_type = 'features' AND min_x IS NOT NULL")
        val middles = boxes.mapNotNull { box ->
            val srs = layers.firstOrNull { it.name == box["table_name"] }?.srs ?: return@mapNotNull null
            val (west, south, east, north) = listOf("min_x", "min_y", "max_x", "max_y").map { box[it]?.toDoubleOrNull() ?: return@mapNotNull null }
            val at = runCatching { Crs.transform(srs, Crs.LONGITUDE_LATITUDE, doubleArrayOf((west + east) / 2, (south + north) / 2)) }.getOrNull()
            at?.takeIf { it.all(Double::isFinite) && abs(it[0]) <= 180 && abs(it[1]) <= 90 }?.let { it[0] to it[1] }
        }
        return if (middles.isEmpty()) null else middles.map { it.first }.sorted()[middles.size / 2] to middles.map { it.second }.sorted()[middles.size / 2]
    }

    /** Where layer [layer] came from (the file it was imported from), when that was noted; null otherwise. */
    fun source(layer: String): String? =
        rows(dataset, "SELECT description FROM gpkg_contents WHERE table_name = ${quote(layer)}").firstOrNull()?.get("description")?.takeIf { it.isNotBlank() }

    /**
     * Makes layer [name] like layer [like]: its fields, geometry type, CRS and
     * template, and no features. A feature moved between the two keeps every value.
     */
    fun createLayerLike(name: String, like: String): Layer = changes.known {
        checkNewName(name)
        val source = layers.firstOrNull { it.name == like } ?: throw IllegalArgumentException("there is no layer $like")
        val fields = VectorLayerStore(dataset, like).fields.filter { it.type != FieldType.OTHER } // fields GeoCrew cannot edit stay behind
        added(name, source.geometry ?: "POINT", source.srs ?: "EPSG:4490", source.template, fields)
        for (f in fields) {
            f.range?.let { FieldConstraints.set(dataset, name, f.name, it) }
            f.options?.let { FieldConstraints.setOptions(dataset, name, f.name, it) }
        }
        layers = readLayers(dataset)
        copyForm(source, layers.single { it.name == name })
        // Its style too, so a feature moved across keeps its look.
        styles[source.id]?.let { style ->
            val made = layers.single { it.name == name }.id
            dataset.sql("INSERT OR REPLACE INTO ${ProjectFormat.STYLE_TABLE} (layer_id, style) VALUES (${quote(made)}, ${quote(style.toString())})")
        }
        putOnTop(name)
        layers.single { it.name == name }
    }

    /**
     * Copies layer [layer] into new layer [name]: made like it ([createLayerLike]:
     * fields with their ranges and options, geometry type, CRS, template, style),
     * with every saved feature and its values, in one transaction. The copies'
     * attachments stay with the original features. Like a new layer it is saved
     * at once and not undone; a copy that fails leaves no layer behind.
     */
    fun copyLayer(layer: String, name: String): Layer = changes.known {
        createLayerLike(name, layer)
        try {
            val features = VectorLayerStore(dataset, layer).features()
            val kept = VectorLayerStore(dataset, name).fields.map { it.name }.toSet()
            dataset.transaction {
                for (f in features) {
                    dataset.add(name, buildJsonObject { put("geometry", f.geometry ?: JsonNull); put("properties", JsonObject(f.properties.filterKeys { it in kept })) }.toString())
                }
            }
        } catch (e: Throwable) {
            dropHalfMade(name)
            throw e
        }
        layers = readLayers(dataset)
        layers.single { it.name == name }
    }

    /**
     * Copies the saved features [fids] of layer [layer] into new layer [name],
     * made like it ([createLayerLike]), in their order, with their values and
     * their attachments: each a new attachment of the same files, which are
     * not stored twice. A fid that is not there is passed over. They are read
     * one at a time, so a few of a layer too big to read can be taken, and it
     * can be stopped ([LongWork]) until all are read; refused
     * ([TooManyVertices]) for more than one layer may hold ([Limits]). Saved
     * at once, in one transaction, and not undone; a copy that fails leaves no
     * layer behind.
     */
    internal fun copyFeatures(layer: String, fids: Collection<Long>, name: String): Layer {
        if (fids.size > Limits.FEATURES) throw TooManyVertices(fids.size.toLong())
        val layerId = layers.single { it.name == layer }.id
        val from = VectorLayerStore(dataset, layer, layerId)
        val attached = AttachmentTables.holders(dataset, layerId)
        var vertices = 0L
        val features = fids.sorted().mapIndexedNotNull { i, fid ->
            LongWork.at(i, fids.size)
            val f = from.feature(fid) ?: return@mapIndexedNotNull null
            vertices += Places.positions(f.geometry).size
            if (vertices > Limits.VERTICES) throw TooManyVertices(vertices)
            f to if (fid in attached) from.attachments(fid) else emptyList()
        }
        LongWork.last()
        return changes.known {
            val made = createLayerLike(name, layer)
            try {
                val to = VectorLayerStore(dataset, name, made.id)
                val kept = to.fields.map { it.name }.toSet()
                dataset.transaction {
                    for ((f, attachments) in features) {
                        val copy = to.add(f.geometry, JsonObject(f.properties.filterKeys { it in kept }))
                        if (attachments.isNotEmpty()) to.setAttachments(copy, attachments.map { it.copy(id = UUID.randomUUID().toString()) })
                    }
                }
            } catch (e: Throwable) {
                dropHalfMade(name)
                throw e
            }
            layers = readLayers(dataset)
            layers.single { it.name == name }
        }
    }

    /**
     * Of online project's layer [layer], the fids of the rows this member may
     * not keep a copy of (protocol v1 4.9), as [keepExportable] cuts an
     * export: teammates' unless all may stay after the team, none then; null
     * when nothing of the layer may.
     */
    internal fun notKept(layer: String, now: Long = System.currentTimeMillis()): Set<Long>? {
        val policy = Keeping.policy(dataset) ?: return null
        val id = layers.single { it.name == layer }.id
        return when (policy.level(id, now, leaving = true)) {
            Level.NONE -> null
            Level.OWN, Level.TEAM -> teammates(id, policy.member)
            Level.ALL -> emptySet()
        }
    }

    // The fids of layer [layerId]'s rows that came from the team and are not [member]'s own; one made here and not sent yet is.
    internal fun teammates(layerId: String, member: String): Set<Long> {
        val table = ProjectFormat.ROWS_TABLE
        if (rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isEmpty()) return emptySet()
        val owners = rows(dataset, "SELECT name FROM pragma_table_info(${quote(table)}) WHERE name = 'owner'").isNotEmpty()
        val mine = if (owners) "owner = ${quote(member)} OR (owner IS NULL AND seq = 0)" else "seq = 0"
        // As (fid + 0): GDAL takes a column named fid for the feature id.
        return rows(dataset, "SELECT (fid + 0) AS row_fid FROM $table WHERE layer_id = ${quote(layerId)} AND NOT ($mine)")
            .mapNotNullTo(HashSet()) { it["row_fid"]?.toDoubleOrNull()?.toLong() }
    }

    /**
     * Renames layer [layer] to [to] in the file (GDAL keeps GeoPackage's own tables
     * in step) and in GeoCrew's; its id, fields' ids and display stay. Open the
     * project again afterwards, see [Projects.reopen].
     */
    fun renameLayer(layer: String, to: String) {
        require(layers.any { it.name == layer }) { "there is no layer $layer" }
        checkNewName(to, besides = layer)
        // All or nothing: a table renamed without GeoCrew's rows would drop out of the project.
        Children.apart({ dataset }, ::relearn) { dataset.transaction {
            FieldConstraints.renamingTable(dataset, layer, to) {
                // SQLite takes table names in any case as the same, so a change of case goes by way of another name.
                val via = if (to.equals(layer, ignoreCase = true)) "geocrew_renaming" else layer
                if (via != layer) dataset.sql("ALTER TABLE ${ProjectFormat.identifier(layer)} RENAME TO ${ProjectFormat.identifier(via)}")
                dataset.sql("ALTER TABLE ${ProjectFormat.identifier(via)} RENAME TO ${ProjectFormat.identifier(to)}")
            }
            dataset.sql("UPDATE ${ProjectFormat.LAYERS_TABLE} SET table_name = ${quote(to)} WHERE table_name = ${quote(layer)}")
            dataset.sql("UPDATE ${ProjectFormat.FIELDS_TABLE} SET table_name = ${quote(to)} WHERE table_name = ${quote(layer)}")
            AttachmentTables.tableRenamed(dataset, layers.single { it.name == layer }.id, to)
            LayerFilters.layerRenamed(this, layer, to)
        } }
    }

    /**
     * Deletes layer [layer] with all its features, from the file and from
     * GeoCrew's tables, and its journal. It cannot be undone. Open the project
     * again afterwards, see [Projects.reopen].
     */
    fun deleteLayer(layer: String) = Children.apart({ dataset }, ::relearn) { deleteAlone(layer) }

    private fun deleteAlone(layer: String) {
        val found = layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
        AttachmentTables.droppingTable(dataset, found.id) {
            FieldConstraints.droppingTable(dataset, layer) { dataset.sql("DROP TABLE ${ProjectFormat.identifier(layer)}") }
        }
        dataset.sql("DELETE FROM ${ProjectFormat.FIELDS_TABLE} WHERE table_name = ${quote(layer)}")
        dataset.sql("DELETE FROM ${ProjectFormat.LAYERS_TABLE} WHERE table_name = ${quote(layer)}")
        dataset.sql(ProjectFormat.DISPLAY_SCHEMA)
        dataset.sql("DELETE FROM ${ProjectFormat.DISPLAY_TABLE} WHERE layer_id = ${quote(found.id)}")
        dataset.sql(ProjectFormat.STYLE_SCHEMA)
        dataset.sql("DELETE FROM ${ProjectFormat.STYLE_TABLE} WHERE layer_id = ${quote(found.id)}")
        dataset.sql(ProjectFormat.FILTER_SCHEMA)
        dataset.sql("DELETE FROM ${ProjectFormat.FILTER_TABLE} WHERE layer_id = ${quote(found.id)}")
        TableLooks.forget(dataset, found.id)
        setForm(found.id, JsonNull)
        Outbox.forgetLayer(dataset, found.id)
        File(journals, "${found.id}.jsonl").delete()
    }

    // A new layer goes on top of a list that has been put in order, as in QGIS; an unordered list keeps the order layers were made.
    private fun putOnTop(name: String) {
        if (!mixed && !LayerTree.ordered(treeNodes(layers, groups))) return
        writePlaces(LayerTree.move(nodes(), layers.single { it.name == name }.id, null, 0))
        reload()
    }

    // [besides]: a layer being renamed, whose own name, in any case, does not count as taken.
    private fun checkNewName(name: String, besides: String? = null) {
        require(name.isNotBlank() && name == name.trim() && name.length <= ProjectFormat.MAX_NAME) {
            "a layer name has 1 to ${ProjectFormat.MAX_NAME} characters, without spaces at either end"
        }
        require(!ProjectFormat.startsWithSymbol(name)) { "a layer name cannot start with a symbol" }
        require(RESERVED_PREFIXES.none { name.startsWith(it, ignoreCase = true) }) { "a layer name cannot start with ${RESERVED_PREFIXES.joinToString()}" }
        require(dataset.layers.none { it.equals(name, ignoreCase = true) && it != besides }) { "the project already has a layer $name" }
    }

    /** How many features [layer] has in its file. */
    fun count(layer: String): Long = rowCount(dataset, layer)

    /** The values of text field [field] of [layer], as saved, that have more than [bytes] bytes in UTF-8. */
    internal fun textOver(layer: String, field: String, bytes: Int): List<String> {
        val f = ProjectFormat.identifier(field)
        return rows(dataset, "SELECT $f AS v FROM ${ProjectFormat.identifier(layer)} WHERE LENGTH(CAST($f AS BLOB)) > $bytes").mapNotNull { it["v"] }
    }

    /** How big layer [layer] is in its file. */
    internal fun size(layer: String, where: String? = null): Size = sizeOf(dataset, layer, where)

    /**
     * Whether layer [layer] (its id) has edits left in its journal: kept from a crash or a save cut short, they come back
     * when it is edited next (ADR 0005).
     */
    internal fun journaled(layer: String): Boolean {
        val file = journal(layer)
        return file.isFile && FileJournal(file).holdsEdits()
    }

    // The journal of layer [layer] (its id), moved aside first when it cannot be read (a damaged file, or one another
    // version of the app wrote): its edits cannot come back, and it would hold up editing the layer, and every pull, for
    // good. It stays beside the others for a person to look at.
    private fun journal(layer: String): File {
        val file = File(journals, "$layer.jsonl")
        if (file.isFile && runCatching { FileJournal(file).entries() }.isFailure) {
            val aside = File(journals, "$layer.jsonl.unreadable-${System.currentTimeMillis()}")
            Log.w("GeoCrew", "the journal of layer $layer cannot be read: moved to ${aside.name}")
            file.renameTo(aside)
        }
        return file
    }

    /** What editing [layer] needs: its store, and its journal in the app's own files, named by the layer's id. */
    fun target(layer: String): EditTarget {
        val found = layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
        journals.mkdirs()
        return EditTarget(VectorLayerStore({ dataset }, found.name, found.id, changes), FileJournal(journal(found.id)), found.srs)
    }

    /**
     * Links the project to team workspace [workspace] (protocol v1): from then
     * on every save records what the workspace is to be sent ([Outbox]). For
     * the join flow (M3).
     */
    internal fun link(workspace: String) {
        dataset.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES (${quote(Outbox.WORKSPACE_KEY)}, ${quote(workspace)})")
    }

    /**
     * The project no longer linked to a workspace: it left the team (protocol
     * v1 5.2) and stays here as this phone's own. What it kept for syncing
     * goes (row ids, what it had to send, conflicts, the team's structure),
     * so that shared with a team again it goes whole; the layers the team
     * deleted stay hidden.
     */
    internal fun unlink() {
        dataset.sql("DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key IN (${quote(Outbox.WORKSPACE_KEY)}, ${quote(ProjectFormat.PULLED_KEY)}, ${quote(ProjectFormat.BACKFILL_KEY)}, ${quote(ProjectFormat.NARROWED_KEY)}, ${quote(ProjectFormat.DRAWN_KEY)})")
        for (table in listOf(
            ProjectFormat.ROWS_TABLE, ProjectFormat.OUTBOX_TABLE, ProjectFormat.SENDING_TABLE, ProjectFormat.CONFLICTS_TABLE,
            ProjectFormat.SYSTEM_ROWS_TABLE, ProjectFormat.LAYER_SCHEMA_TABLE, ProjectFormat.UPLOADS_TABLE, ProjectFormat.PENDING_ATTACHMENTS_TABLE,
        )) {
            dropTable(table)
        }
    }

    // GDAL runs a DROP TABLE itself and fails for a table that is not there, IF EXISTS or not: looked for first.
    private fun dropTable(table: String) {
        if (rows(dataset, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()) dataset.sql("DROP TABLE $table")
    }

    /** What the project has to send its workspace, oldest edit first: row id, layer id, field id, value (JSON) and edit time. */
    internal val outbox: List<Map<String, String?>> get() = Outbox.pending(dataset)

    /** The row id of feature [fid] of layer [layerId] in the workspace, once it has one. */
    internal fun rowId(layerId: String, fid: Long): String? = Outbox.rowId(dataset, layerId, fid)

    /** The feature of layer [layerId] that the workspace's row [row] is, once it has been here. */
    internal fun fidOf(layerId: String, row: String): Long? = Outbox.fidOf(dataset, layerId, row)

    /**
     * Makes layer [name] as a team's workspace has it (protocol v1 7.1, 7.2):
     * with its id [id], geometry type (as GDAL names it, such as POINT), CRS,
     * and [fields] (id, name, type) by their ids, so that rows and fields go by
     * the same ids here and there. Saved at once, not undone.
     */
    internal fun createSharedLayer(id: String, name: String, geometry: String, crs: String, fields: List<Triple<String, String, FieldType>>): Layer {
        checkNewName(name)
        Crs.describe(crs) // a CRS GDAL does not know is refused before anything is made
        val described = buildJsonArray {
            for ((_, field, type) in fields) add(buildJsonObject { put("name", field); put("type", type.name.lowercase()) })
        }
        fieldsPerLayer()
        if (geometry == NO_SHAPES) emptyTable(dataset, name, fields.map { (_, field, type) -> Field(field, type) }) else dataset.createLayer(name, geometry, crs, described.toString())
        dataset.sql("INSERT INTO ${ProjectFormat.LAYERS_TABLE} VALUES (${quote(name)}, ${quote(id)}, NULL)")
        for ((fieldId, field, _) in fields) {
            dataset.sql("INSERT INTO ${ProjectFormat.FIELDS_TABLE} VALUES (${quote(name)}, ${quote(field)}, ${quote(fieldId)})")
        }
        if (geometry == NO_SHAPES) relearn()
        // A layer whose records came before it is known as theirs from now on.
        Children.register(dataset)
        layers = readLayers(dataset)
        return layers.single { it.name == name }
    }

    // Field ids unique within their layer, not among all layers, as a workspace has them (protocol v1 7.2): another
    // layer of the team's may use an id one here uses. A project made before kept them unique among all: made again.
    private fun fieldsPerLayer() {
        val made = rows(dataset, "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ${quote(ProjectFormat.FIELDS_TABLE)}").firstOrNull()?.get("sql").orEmpty()
        if (made.contains("UNIQUE (table_name, id)")) return
        dataset.transaction {
            ProjectFormat.FIELDS_PER_LAYER.forEach(dataset::sql)
        }
    }

    /** [block] with the project's file, for sync (ProjectSync), which writes GeoCrew's own tables in it. */
    internal fun <T> data(block: (VectorDataset) -> T): T = block(dataset)

    /** [data] for writing GeoCrew's own tables: no layer's features change but through its store ([Changes]). */
    internal fun <T> records(block: (VectorDataset) -> T): T = changes.known { block(dataset) }

    /** Layer [layer]'s fields by name, to the stable ids sync knows them by. */
    internal fun fieldIds(layer: String): Map<String, String> = Outbox.fieldIds(dataset, layer)

    /** The ids of the shared layers the team deleted, kept in the file and hidden (protocol v1 5.6). */
    internal fun hiddenLayers(): Set<String> = hiddenLayers(dataset)

    /**
     * Shared layer [id] hidden, the team having deleted it, or with [hidden]
     * false shown again, the team having restored it (protocol v1 5.6): its
     * table and what it had to send stay. Open the project again afterwards,
     * see [Projects.reopen].
     */
    internal fun hideLayer(id: String, hidden: Boolean) {
        dataset.sql(ProjectFormat.HIDDEN_LAYERS_SCHEMA)
        dataset.sql(
            if (hidden) {
                "INSERT OR IGNORE INTO ${ProjectFormat.HIDDEN_LAYERS_TABLE} (layer_id) VALUES (${quote(id)})"
            } else {
                "DELETE FROM ${ProjectFormat.HIDDEN_LAYERS_TABLE} WHERE layer_id = ${quote(id)}"
            },
        )
    }

    /**
     * What a team's project kept off the phone keeps while it is closed (ADR
     * 0018, 0019; protocol v1 4.9), layer by layer as its [Keeping] rules say
     * at [now]: on a layer kept nowhere, only the rows with changes still to
     * send, refused ones too; on one keeping one's own, those and the rows
     * this member made; on the others, everything. With [leaving] the phone
     * left the team: team-kept layers keep one's own rows, and changes still
     * to send keep nothing more. The attachments the rows still here need stay
     * with their files, and the files still to upload. Whenever rows go, the
     * conflicts and what a pull brings again go too, the next pull starts
     * over, and the file is compacted, so nothing deleted stays in it. A
     * project without rules keeps only what it has to send.
     */
    internal fun prune(now: Long = System.currentTimeMillis(), leaving: Boolean = false) {
        val ds = dataset
        fun has(table: String) = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()
        val policy = Keeping.policy(ds)
        if (policy != null && !policy.puts(now, leaving)) return
        val keep = HashSet<String>()
        if (!leaving && has(ProjectFormat.OUTBOX_TABLE)) rows(ds, "SELECT row FROM ${ProjectFormat.OUTBOX_TABLE}").mapNotNullTo(keep) { it["row"] }
        if (!leaving && has(ProjectFormat.SENDING_TABLE)) rows(ds, "SELECT row FROM ${ProjectFormat.SENDING_TABLE}").mapNotNullTo(keep) { it["row"] }
        val tables = rows(ds, "SELECT table_name, id FROM ${ProjectFormat.LAYERS_TABLE}").mapNotNull { r -> r["id"]?.let { it to r["table_name"].orEmpty() } }
        if (has(ProjectFormat.ROWS_TABLE)) {
            val owners = rows(ds, "SELECT name FROM pragma_table_info(${quote(ProjectFormat.ROWS_TABLE)}) WHERE name = 'owner'").isNotEmpty()
            for ((layerId, table) in tables) {
                val level = policy?.level(layerId, now, leaving) ?: Level.NONE
                if (level >= Level.TEAM) continue
                val mine = policy?.member.takeIf { level == Level.OWN }
                // As (fid + 0): GDAL takes a column named fid for the feature id and leaves it out of the fields.
                val gone = rows(ds, "SELECT (fid + 0) AS row_fid, uuid${if (owners) ", owner" else ""} FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = ${quote(layerId)}")
                    .filter { it["uuid"] !in keep && (mine == null || it["owner"] != mine) }.mapNotNull { it["row_fid"] }
                val map = AttachmentTables.mapping(layerId)
                for (chunk in gone.chunked(500)) {
                    val fids = chunk.joinToString()
                    ds.sql("DELETE FROM ${ProjectFormat.identifier(table)} WHERE fid IN ($fids)")
                    ds.sql("DELETE FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = ${quote(layerId)} AND fid IN ($fids)")
                    if (has(map)) ds.sql("DELETE FROM ${ProjectFormat.identifier(map)} WHERE base_id IN ($fids)")
                }
            }
        }
        // Attachments no feature has any more, unless a change of theirs is still to go.
        if (has(AttachmentTables.TABLE)) {
            val held = tables.map { AttachmentTables.mapping(it.first) }.filter(::has)
                .joinToString(" UNION ") { "SELECT related_id FROM ${ProjectFormat.identifier(it)}" }
            val unheld = if (held.isEmpty()) "1" else "id NOT IN ($held)"
            val sending = if (keep.isEmpty()) "1" else "uuid NOT IN (${keep.joinToString { quote(it) }})"
            ds.sql("DELETE FROM ${AttachmentTables.TABLE} WHERE $unheld AND $sending")
        }
        for (table in listOf(ProjectFormat.CONFLICTS_TABLE, ProjectFormat.PENDING_ATTACHMENTS_TABLE)) if (has(table)) ds.sql("DELETE FROM $table")
        // The system rows kept: the shared layers' and those of attachments still here.
        if (has(ProjectFormat.SYSTEM_ROWS_TABLE)) {
            val attachments = if (has(AttachmentTables.TABLE)) " AND uuid NOT IN (SELECT uuid FROM ${AttachmentTables.TABLE})" else ""
            ds.sql(
                "DELETE FROM ${ProjectFormat.SYSTEM_ROWS_TABLE} WHERE uuid NOT IN (SELECT id FROM ${ProjectFormat.LAYERS_TABLE})$attachments" +
                    if (keep.isEmpty()) "" else " AND uuid NOT IN (${keep.joinToString { quote(it) }})",
            )
        }
        ds.sql("DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key IN (${quote(ProjectFormat.PULLED_KEY)}, ${quote(ProjectFormat.BACKFILL_KEY)}, ${quote(ProjectFormat.DRAWN_KEY)})")
        ds.sql("VACUUM")
        // Only the files still to upload stay, and those of the attachments still here.
        val uploads = HashSet<String>()
        if (has(ProjectFormat.UPLOADS_TABLE)) {
            rows(ds, "SELECT sha, type FROM ${ProjectFormat.UPLOADS_TABLE}").mapNotNullTo(uploads) { r ->
                r["sha"]?.let { AttachmentFiles.fileOf(attachments, it, r["type"].orEmpty()).name }
            }
        }
        if (has(AttachmentTables.TABLE)) {
            for (r in rows(ds, "SELECT file, thumb, type FROM ${AttachmentTables.TABLE}")) {
                r["file"]?.let { uploads += AttachmentFiles.fileOf(attachments, it, r["type"].orEmpty()).name }
                r["thumb"]?.let { uploads += AttachmentFiles.fileOf(attachments, it, "image/jpeg").name }
            }
        }
        attachments.listFiles().orEmpty().filter { it.isFile && it.name !in uploads }.forEach { it.delete() }
    }

    /**
     * A copy's rows cut down to what this member may take away (protocol v1
     * 4.9), by the [Keeping] rules it was copied with: nothing of a layer
     * kept nowhere; of one keeping one's own or the team's, only one's own
     * rows, those made here and not sent yet with them; all of the others.
     * Only ever for a copy: the rows go from the file.
     */
    internal fun keepExportable(now: Long = System.currentTimeMillis()) {
        val ds = dataset
        val policy = Keeping.policy(ds) ?: return
        fun has(table: String) = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()
        for (r in rows(ds, "SELECT table_name, id FROM ${ProjectFormat.LAYERS_TABLE}")) {
            val layerId = r["id"] ?: continue
            val table = ProjectFormat.identifier(r["table_name"].orEmpty())
            val map = AttachmentTables.mapping(layerId)
            when (policy.level(layerId, now, leaving = true)) {
                Level.NONE -> {
                    ds.sql("DELETE FROM $table")
                    if (has(map)) ds.sql("DELETE FROM ${ProjectFormat.identifier(map)}")
                }
                Level.OWN, Level.TEAM -> for (chunk in teammates(layerId, policy.member).chunked(500)) {
                    val fids = chunk.joinToString()
                    ds.sql("DELETE FROM $table WHERE fid IN ($fids)")
                    if (has(map)) ds.sql("DELETE FROM ${ProjectFormat.identifier(map)} WHERE base_id IN ($fids)")
                }
                Level.ALL -> {}
            }
        }
        // Nothing of the team's rest in what goes out: the sync's own tables hold other members' values and ids, and an
        // attachment no feature holds any more goes; the file is compacted, so nothing deleted stays in it.
        dropUnheldAttachments(ds, ::has)
        for (table in listOf(
            ProjectFormat.CONFLICTS_TABLE, ProjectFormat.OUTBOX_TABLE, ProjectFormat.SENDING_TABLE, ProjectFormat.ROWS_TABLE,
            ProjectFormat.SYSTEM_ROWS_TABLE, ProjectFormat.PENDING_ATTACHMENTS_TABLE, ProjectFormat.UPLOADS_TABLE, Keeping.TABLE,
        )) {
            if (has(table)) ds.sql("DROP TABLE $table")
        }
        ds.sql("VACUUM")
    }

    /**
     * Deletes from this project's layers every feature but those [keep] names,
     * fids by layer id, with their ties to attachments and the attachments
     * then held by none; a layer not in [keep] stays whole. What it kept for
     * syncing with a team goes too ([unlink]). For a copy to export ([Projects.copied]), never the project itself.
     */
    internal fun keepOnly(keep: Map<String, Set<Long>>) {
        val ds = dataset
        fun has(table: String) = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()
        for (r in rows(ds, "SELECT table_name, id FROM ${ProjectFormat.LAYERS_TABLE}")) {
            val layerId = r["id"] ?: continue
            val wanted = keep[layerId] ?: continue
            val table = ProjectFormat.identifier(r["table_name"].orEmpty())
            val map = AttachmentTables.mapping(layerId)
            // As (fid + 0): GDAL takes a column named fid for the feature id.
            val gone = rows(ds, "SELECT (fid + 0) AS row_fid FROM $table").mapNotNull { it["row_fid"]?.toDoubleOrNull()?.toLong() }.filter { it !in wanted }
            for (chunk in gone.chunked(500)) {
                val fids = chunk.joinToString()
                ds.sql("DELETE FROM $table WHERE fid IN ($fids)")
                if (has(map)) ds.sql("DELETE FROM ${ProjectFormat.identifier(map)} WHERE base_id IN ($fids)")
            }
        }
        dropUnheldAttachments(ds, ::has)
        // The sync's own tables hold values of features left out, those not sent yet and other members'; and part of a
        // project must never sync as the whole.
        unlink()
        dropTable(Keeping.TABLE)
        fixFeatureCounts(ds, layers.map { it.name })
        // SQLite leaves what is deleted in the file's free pages: an exported GeoPackage would still hold it.
        ds.sql("VACUUM")
    }

    /**
     * Leaves this project the layers named in [names] alone: of the others
     * neither features, fields, styles and attachments nor names stay in the
     * file, nor the groups and what was kept for a team. For a copy to hand
     * over ([Projects.copied]), never the project itself.
     */
    internal fun onlyLayers(names: Set<String>) {
        val ds = dataset
        fun has(table: String) = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()
        for (l in layers.toList()) if (l.name !in names) deleteLayer(l.name)
        dropUnheldAttachments(ds, ::has)
        // A group may be named after what was in it.
        val held = if (has(ProjectFormat.DISPLAY_TABLE)) rows(ds, "SELECT parent FROM ${ProjectFormat.DISPLAY_TABLE} WHERE parent IS NOT NULL").mapNotNull { it["parent"] }.toSet() else emptySet()
        if (has(ProjectFormat.GROUPS_TABLE)) for (g in rows(ds, "SELECT id FROM ${ProjectFormat.GROUPS_TABLE}").mapNotNull { it["id"] }) if (g !in held) {
            ds.sql("DELETE FROM ${ProjectFormat.GROUPS_TABLE} WHERE id = ${quote(g)}")
        }
        unlink()
        dropTable(Keeping.TABLE)
        ds.sql("VACUUM")
    }

    // Deletes the attachments no feature of any layer holds.
    private fun dropUnheldAttachments(ds: VectorDataset, has: (String) -> Boolean) {
        if (!has(AttachmentTables.TABLE)) return
        val held = rows(ds, "SELECT id FROM ${ProjectFormat.LAYERS_TABLE}").mapNotNull { it["id"] }.map(AttachmentTables::mapping).filter(has)
            .joinToString(" UNION ") { "SELECT related_id FROM ${ProjectFormat.identifier(it)}" }
        ds.sql("DELETE FROM ${AttachmentTables.TABLE}" + if (held.isEmpty()) "" else " WHERE id NOT IN ($held)")
    }

    /** Whether the project has been closed: its file is no longer open. */
    var closed = false
        private set

    override fun close() {
        closed = true
        dataset.close()
    }

    companion object {
        // Tables of GeoPackage, its spatial indexes, SQLite and GeoCrew itself.
        val RESERVED_PREFIXES = listOf("gpkg_", "rtree_", "sqlite_", "geocrew_")

        /**
         * A layer name like [wanted] that none of [taken] has (in any case) and
         * that a table can have: "泉点", or "泉点 2", "泉点 3"... when taken.
         */
        fun freeName(wanted: String, taken: Collection<String>): String {
            var base = wanted.trim().ifEmpty { "layer" }.take(ProjectFormat.MAX_NAME - 4).trim()
            if (ProjectFormat.startsWithSymbol(base) || RESERVED_PREFIXES.any { base.startsWith(it, ignoreCase = true) }) base = "_$base"
            return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { n -> taken.none { it.equals(n, ignoreCase = true) } }
        }

        /** A group's key in the display table, where its layers name it as their parent. */
        fun groupKey(id: String) = "group:$id"
    }
}

/** A layer brought into a project that does not say its CRS: there is no knowing where it is. */
class NoCrs(message: String) : IllegalArgumentException(message)
