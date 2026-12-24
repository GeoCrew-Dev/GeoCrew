package org.geocrew.android

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.geocrew.storage.OriginalActions
import org.geocrew.storage.Originals

/** Why a user's own file is not changed in its place (ADR 0005), by the code layer.original.open and layer.original.write give. */
internal val ORIGINAL_FAILURES: Map<String, Int> = mapOf(
    OriginalActions.FORMAT to R.string.original_format,
    OriginalActions.PROJECT to R.string.original_project,
    OriginalActions.TEAM to R.string.original_team,
    OriginalActions.TWICE to R.string.original_twice,
    Originals.GONE to R.string.original_gone,
    Originals.INCOMPLETE to R.string.original_incomplete,
    Originals.IN_USE to R.string.original_in_use,
    Originals.CHANGED to R.string.original_changed,
    Originals.NO_PLACE to R.string.original_no_place,
    Originals.NO_ROOM to R.string.original_no_room,
)

/** Why one cannot be opened to be changed in its place: as [ORIGINAL_FAILURES], where no layer is of it yet. */
internal val ORIGINAL_REFUSALS: Map<String, Int> = ORIGINAL_FAILURES + mapOf(Originals.IN_USE to R.string.original_in_use_now, Originals.NO_PLACE to R.string.original_no_place_now)

/** Whether [name] is of a kind of file that is changed in its place. */
internal fun changedInPlace(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in setOf("shp", "gpkg")

/** The file of the user's a layer is of, and how many features changed in it wait to be written there. */
data class OriginalInfo(val path: String, val waiting: Int) {
    val name: String get() = File(path).name

    companion object {
        /** Of [layer], as project.current lists it; null for one of no file. */
        fun of(layer: JsonObject): OriginalInfo? = (layer["original"] as? JsonObject)?.let { o ->
            OriginalInfo((o["path"] as? JsonPrimitive)?.contentOrNull ?: return null, (o["waiting"] as? JsonPrimitive)?.intOrNull ?: 0)
        }
    }
}

/**
 * What layer.original.write did, [output], in words: a line for each file,
 * with the copy kept of it and what it could not take; and whether any of it
 * is more than that all is well. Null when there was nothing to write.
 */
internal fun writtenText(resources: Resources, output: JsonObject): Pair<String, Boolean>? {
    var all = true
    val lines = (output["layers"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap { l ->
        fun text(key: String) = (l[key] as? JsonPrimitive)?.contentOrNull
        val file = text("file").orEmpty()
        val failed = text("failed")
        if (failed != null) {
            all = false
            return@flatMap listOf(resources.getString(R.string.original_not_written, file, resources.getString(ORIGINAL_FAILURES[failed] ?: R.string.original_no_place)))
        }
        val short = text("short")?.toIntOrNull() ?: 0
        val without = (l["without"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (short > 0 || without.isNotEmpty()) all = false
        listOfNotNull(
            resources.getString(R.string.original_written, file),
            if (short > 0) resources.getQuantityString(R.plurals.original_short, short, short) else null,
            if (without.isNotEmpty()) resources.getString(R.string.original_without, without.joinToString("、")) else null,
        )
    }
    return if (lines.isEmpty()) null else lines.joinToString("\n") to all
}

/** Says what changing file [name] in its place means, before its layers come into project [into]. */
@Composable
internal fun EditInPlaceDialog(name: String, into: String, onDismiss: () -> Unit, onOpen: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.original_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.original_about, name, into))
                Text(stringResource(R.string.original_about_copy))
            }
        },
        confirmButton = { TextButton(onClick = onOpen) { Text(stringResource(R.string.original_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
