package org.geocrew.android

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.tracks.TrackGpx
import org.geocrew.storage.AttachmentActions

/** Whether there still is a project called [name], in the GeoCrew folder or an online one in the app's own files. */
internal fun projectThere(context: Context, graph: AppGraph, name: String): Boolean =
    File(graph.root, "${ProjectFormat.PROJECTS}/$name").isDirectory || File(context.noBackupFilesDir, "online/$name").isDirectory

/** Whether deleting [paths] takes the project of [track] in the folder [projects] with it: its folder, one it is in, or its file. */
internal fun takesProjectOf(track: Track, projects: File, paths: Collection<String>): Boolean {
    val folder = File(projects, track.projectName)
    val file = File(folder, "${track.projectName}.gpkg")
    return paths.any { file == File(it) || folder.startsWith(File(it)) }
}

/** Puts the times and heights of [track]'s points into the open project as a GPX file (ADR 0004), and gives it as the attachment its line gets; null when it cannot. */
internal suspend fun keepTrackFile(context: Context, graph: AppGraph, track: Track): JsonObject? = withContext(Dispatchers.IO) {
    val temp = File(File(context.cacheDir, "incoming").apply { mkdirs() }, UUID.randomUUID().toString())
    try {
        val started = Instant.ofEpochMilli(track.started).atZone(ZoneId.systemDefault())
        val written = runCatching {
            temp.bufferedWriter().use { TrackGpx.write(it, track.recorded(started.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))) }
        }
        if (written.isFailure) return@withContext null
        val params = buildJsonObject {
            put("path", temp.path)
            put("name", context.getString(R.string.track_file_name, started.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm"))) + ".gpx")
            put("type", TrackGpx.TYPE)
        }
        (graph.invoke(AttachmentActions.IMPORT, params) as? Outcome.Done)?.output?.jsonObject
    } finally {
        temp.delete()
    }
}
