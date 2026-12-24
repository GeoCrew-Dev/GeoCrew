package org.geocrew.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** How much of the map shows through the floating buttons. */
const val TRANSLUCENT = 0.72f

/**
 * Shows [text]. One of several lines, or with an [action] to tap, stays until
 * the user puts it away: the four seconds a short one gets are too few to
 * read what was left out of an import.
 */
suspend fun SnackbarHostState.tell(text: String, action: String? = null): SnackbarResult {
    val stays = '\n' in text || action != null
    return showSnackbar(text, action, withDismissAction = stays, duration = if (stays) SnackbarDuration.Indefinite else SnackbarDuration.Short)
}

/** The title of a group of items on a settings screen. */
@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp),
    )
}

/** The edge of something translucent over the map, in place of a shadow, which would show through it, eight-cornered as the system draws one. */
@Composable
internal fun translucentEdge(): BorderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = translucency))

/**
 * A round icon button with a ripple, floating over the map: translucent by
 * default, for the buttons the user will be able to arrange; [solid] for the
 * fixed ones that always stand out (leave, save, the menu, placing a point and
 * the AI). A long press shows what it does.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoundButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
    solid: Boolean = false,
    enabled: Boolean = true,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        modifier = modifier,
    ) {
        Surface(
            shape = CircleShape,
            color = if (solid) container else container.copy(alpha = translucency),
            contentColor = content,
            shadowElevation = if (solid) 3.dp else 0.dp,
            border = if (solid) null else translucentEdge(),
            modifier = Modifier.size(size),
        ) {
            Box(contentAlignment = Alignment.Center) {
                IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(size)) {
                    Icon(
                        icon,
                        contentDescription = label,
                        tint = if (enabled) content else content.copy(alpha = 0.38f),
                        modifier = Modifier.size(size * 0.5f),
                    )
                }
            }
        }
    }
}

/** A row of a list that is one of several to choose from: read out with whether it is the one chosen, which a RadioButton in it (onClick = null) only shows. */
internal fun Modifier.choice(chosen: Boolean, enabled: Boolean = true, onClick: () -> Unit): Modifier = selectable(chosen, enabled, Role.RadioButton, onClick = onClick)

/** A row that a Switch in it (onCheckedChange = null) belongs to: the whole of it turns it, and it is read out with its words and whether it is on. */
internal fun Modifier.switched(on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit): Modifier = toggleable(on, enabled, Role.Switch, onValueChange = onChange)

/** What a screen reader calls a switch or a slider that stands beside its words. */
internal fun Modifier.named(name: String): Modifier = semantics { contentDescription = name }
