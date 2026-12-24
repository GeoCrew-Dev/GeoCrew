package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.UUID
import org.geocrew.core.ai.QuickButton
import org.geocrew.core.ai.Step

/** What stands on the map's toolbar: one of the map's tools, or a button of the user's own ([QuickButton]). */
sealed interface BarItem {
    val id: String

    data class Tool(val tool: MapTool) : BarItem {
        override val id get() = tool.id
    }

    data class Own(val button: QuickButton) : BarItem {
        override val id get() = OWN + button.id
    }

    companion object {
        private const val OWN = "own:"

        /** The toolbar kept as [ids], with the user's [own] buttons; one of them that the ids leave out comes last. The default for null. */
        fun of(ids: String?, own: List<QuickButton>): List<BarItem> {
            val kept = ids?.split(',')?.mapNotNull { id -> if (id.startsWith(OWN)) own.firstOrNull { OWN + it.id == id }?.let(::Own) else MapTool.of(id)?.let(::Tool) } ?: MapTool.DEFAULT.map(::Tool)
            return (kept + own.map(::Own)).distinct()
        }

        fun ids(items: List<BarItem>): String = items.joinToString(",") { it.id }
    }
}

/** The beginning of a button's [name] that goes on the button: two Chinese characters, or three letters of a word. */
internal fun shortName(name: String): String = name.trim().let { if (it.take(2).any { c -> c.code > 0x2E80 }) it.take(2) else it.substringBefore(' ').take(3) }

/** One of the user's own buttons on the map, looking like the others, with the beginning of its name for an icon; a long press shows all of it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OwnButton(button: QuickButton, onClick: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(), tooltip = { PlainTooltip { Text(button.name) } }, state = rememberTooltipState()) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = TRANSLUCENT),
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = translucentEdge(),
            // Read out by its whole name, once.
            modifier = Modifier.size(48.dp).clearAndSetSemantics {
                contentDescription = button.name
                role = Role.Button
                onClick { onClick(); true }
            },
        ) {
            Column(verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(shortName(button.name), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * Making a button, or changing [button]: its name, and what it says to the assistant. With [steps], as done just now, it
 * may do those again instead, with no model asked.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OwnButtonDialog(button: QuickButton?, said: String = "", steps: List<Step> = emptyList(), onDismiss: () -> Unit, onDone: (QuickButton) -> Unit) {
    val had = button?.steps ?: steps
    var name by rememberSaveable { mutableStateOf(button?.name.orEmpty()) }
    var words by rememberSaveable { mutableStateOf(button?.said ?: said) }
    var repeats by rememberSaveable { mutableStateOf(had.isNotEmpty()) }
    val ready = name.isNotBlank() && (if (repeats) had.isNotEmpty() else words.isNotBlank())
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(if (button == null) R.string.quick_make else R.string.quick_change)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(QuickButton.MOST_NAME) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.quick_name)) }, singleLine = true, supportingText = { Text(stringResource(R.string.quick_name_how)) })
                if (had.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = repeats, onClick = { repeats = true }, label = { Text(stringResource(R.string.quick_repeats)) })
                    FilterChip(selected = !repeats, onClick = { repeats = false }, label = { Text(stringResource(R.string.quick_says)) })
                }
                if (repeats) {
                    StepsList(had)
                    Text(stringResource(R.string.quick_repeats_how), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(words, { words = it.take(500) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.quick_words)) }, supportingText = { Text(stringResource(R.string.quick_words_how)) })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ready, onClick = {
                onDone(QuickButton(button?.id ?: UUID.randomUUID().toString(), name.trim(), words.trim().takeIf { !repeats }, if (repeats) had else emptyList()))
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Steps as the user reads them, each with its values. */
@Composable
internal fun StepsList(steps: List<Step>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEachIndexed { i, s ->
            Text("${i + 1}. ${stepName(s)}")
            (ruleStepText(s.action, s.params) ?: paramsText(s.params)).takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** A step's action by its name in the user's language where the app has one, else its own. */
@Composable
internal fun stepName(s: Step): String = ACTION_LABELS[s.action]?.let { stringResource(it) } ?: s.name

/** What a button of the user's own would do, asked before it does something that cannot be taken back. */
@Composable
internal fun OwnButtonAsks(button: QuickButton, onDismiss: () -> Unit, onRun: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(button.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ai_will_do))
                StepsList(button.steps)
            }
        },
        confirmButton = { TextButton(onClick = onRun) { Text(stringResource(R.string.ai_run)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
