package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.sync.Level

/**
 * What the phone keeps of a team's tasks or calls, one file a project. By
 * the project's id with its sign-in, not in the project, which people copy
 * and share. An online project's stands in its folder as [folded], sealed
 * with it when it is closed (ADR 0018); one whose member may keep nothing of
 * some layer (keep_rows none) has it only while it is open ([putAway]).
 */
internal class TeamFile(private val workspace: Workspace, private val accounts: SyncAccounts, private val dir: File, private val suffix: String, private val folded: String) {
    private fun loose(project: String) = File(dir, safe(project) + suffix)

    private fun file(project: String, folder: File, online: Boolean) = if (online && keepsSome(project)) File(folder, folded) else loose(project)

    private fun keepsSome(project: String) = accounts.teamOf(project)?.access?.let { it.leastKept > Level.NONE } == true

    fun read(project: String, folder: File, online: Boolean): JsonObject? = read(file(project, folder, online))

    fun write(project: String, folder: File, online: Boolean, o: JsonObject) {
        val file = file(project, folder, online)
        write(file, o)
        // The project moved in or out of the online ones: what was kept the other way is not left lying there.
        for (other in listOf(loose(project), File(folder, folded))) if (other != file) other.delete()
    }

    /** For a team the phone is no longer in. */
    fun delete(project: String) {
        loose(project).delete()
        workspace.current?.takeIf { it.id == project }?.let { File(it.folder, folded).delete() }
    }

    /** Online [project] is closed: what is not sealed with it goes. */
    fun putAway(project: String) {
        loose(project).delete()
    }

    fun read(f: File): JsonObject? = f.takeIf { it.isFile }?.let { runCatching { Json.parseToJsonElement(it.readText()) as? JsonObject }.getOrNull() }

    // Written under another name first: one cut short never stands for what the phone kept.
    fun write(f: File, o: JsonObject) {
        f.parentFile?.mkdirs()
        val part = File(f.path + ".part")
        part.writeText(o.toString())
        check(part.renameTo(f) || (f.delete() && part.renameTo(f))) { "cannot keep ${f.name}" }
    }

    fun safe(project: String) = project.replace(Regex("[^A-Za-z0-9_-]"), "_")
}
