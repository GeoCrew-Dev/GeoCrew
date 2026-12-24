package org.geocrew.android

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Whose name stands under each feature's label on a team project's map (protocol v1 8.2). */
enum class NamesShown(@param:StringRes val label: Int) {
    NONE(R.string.names_none),
    EDITOR(R.string.names_editor),
    COLLECTOR(R.string.names_collector),
}

/** Asks whose names the map shows; [onPick] at once, with no more to confirm. */
@Composable
internal fun NamesDialog(shown: NamesShown, onDismiss: () -> Unit, onPick: (NamesShown) -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tool_editors)) },
        text = {
            Column {
                for (n in NamesShown.entries) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(n == shown, role = Role.RadioButton) { onPick(n) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(n == shown, onClick = null)
                        Text(stringResource(n.label), Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
