package org.geocrew.android

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

// The map screen's small questions and notices, each on its own: what it says and its buttons. What a button does is
// the map screen's, which keeps the state that opens them.

/** A point moving to layer [to] would leave the values of [lost] behind: move it anyway, or not. */
@Composable
internal fun MoveDropsDialog(to: String, lost: List<String>, staying: Int, onMove: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (lost.isEmpty()) R.string.records_stay_title else R.string.move_drops_title)) },
        text = { MoveDropsText(to, lost, staying) },
        confirmButton = { TextButton(onClick = onMove) { Text(stringResource(R.string.move_anyway)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Throw the track being recorded away, or not. */
@Composable
internal fun DiscardTrackDialog(onDiscard: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.track_discard_title)) },
        confirmButton = {
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.track_discard), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Drop the line or area being drawn, with its changes, or not. */
@Composable
internal fun DropDrawingDialog(onDrop: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.draw_drop_title)) },
        confirmButton = {
            TextButton(onClick = onDrop) { Text(stringResource(R.string.draw_drop), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Leaving the project with changes not saved: save them, throw them away, or stay. */
@Composable
internal fun UnsavedDialog(onSave: () -> Unit, onDiscard: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.unsaved_title)) },
        text = { Text(stringResource(R.string.unsaved_body)) },
        confirmButton = { TextButton(onClick = onSave) { Text(stringResource(R.string.save)) } },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                TextButton(onClick = onDiscard) { Text(stringResource(R.string.dont_save), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

/** Where an export went ([text]): share the file, or just close. */
@Composable
internal fun ExportedDialog(text: String, onShare: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.SaveAlt, null) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onShare) { Text(stringResource(R.string.share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** A [message] with an OK, which, like closing it, does [onDismiss]. */
@Composable
internal fun MessageDialog(message: String, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
        text = { Text(message) },
    )
}
