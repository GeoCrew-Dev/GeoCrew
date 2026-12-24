package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.ShareLocation
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.geocrew.core.project.maps.Credit as MapCredit
import org.maplibre.android.geometry.LatLng

/** The basemap's credit, readable on a dark basemap and on a light one: white, outlined in black, as a screenshot writes it. */
@Composable
internal fun Credit(text: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelSmall
    val outline = Stroke(with(LocalDensity.current) { 3.dp.toPx() }, join = StrokeJoin.Round)
    Box(modifier) {
        Text(text, style = style.copy(drawStyle = outline), color = Color.Black, modifier = Modifier.clearAndSetSemantics {})
        Text(text, style = style, color = Color.White)
    }
}

/** Who the basemap is by, each opening its page when it has one, and its provider's logo where its terms ask for it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MapCredits(credit: List<MapCredit>, byMapTiler: Boolean, modifier: Modifier = Modifier) {
    if (credit.isEmpty()) return
    val context = LocalContext.current
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End), itemVerticalAlignment = Alignment.CenterVertically) {
        if (byMapTiler) MapTilerLogo(Modifier.size(width = 67.dp, height = 20.dp))
        for (one in credit) Credit(one.text, one.link?.let { link -> Modifier.clickable { openPage(context, link) } } ?: Modifier)
    }
}

/** The map's top row, fixed and opaque: leave, the project's name with whether it has edits to save ([modified]) or syncs, and save. */
@Composable
fun MapTitleRow(project: String, modified: Boolean, team: TeamState, onLeave: () -> Unit, onSave: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RoundButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.map_leave), onClick = onLeave, solid = true)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) { Title(project, modified, team.syncShown) }
        // Said all the while this phone's position goes to the team.
        if (team.sharing) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.ShareLocation, stringResource(R.string.sharing_position_on), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(8.dp))
        RoundButton(
            Icons.Rounded.Save, stringResource(R.string.save), onClick = onSave, solid = true, enabled = modified,
            container = if (modified) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            content = if (modified) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * What stands under the title: the panel of the tool in use (a point being
 * placed, a shape drawn, a measurement), or where to set the basemap's key
 * when there is none ([keyed]); and with none in use the [track] recording.
 */
@Composable
fun MapToolPanels(
    adding: PlacingState,
    draw: DrawingState,
    measuring: MeasuringState,
    track: Track?,
    keyed: Boolean,
    modifier: Modifier = Modifier,
    onLocate: () -> Unit,
    onMoveVertex: () -> Unit,
    onCircled: () -> Unit,
    onSettings: () -> Unit,
    onPauseTrack: () -> Unit,
    onResumeTrack: () -> Unit,
    onFinishTrack: () -> Unit,
    onDiscardTrack: () -> Unit,
) {
    Column(modifier) {
        if (adding.placing) {
            Spacer(Modifier.height(8.dp))
            PlacingHint(
                layer = adding.target.orEmpty(),
                center = { draw.center },
                onChangeLayer = { adding.picking = true },
                locating = adding.locating,
                accuracy = adding.fix?.takeIf { f -> draw.center?.let { f.at(it.longitude, it.latitude) } == true }?.accuracy,
                onLocate = onLocate,
                onAverage = { adding.averaging = true },
            )
        } else if (draw.drawing != null) {
            Spacer(Modifier.height(8.dp))
            DrawPanel(
                drawing = draw.drawing ?: return@Column,
                canUndo = draw.history.isNotEmpty(),
                onUndo = draw::undo,
                onClose = draw::cancel,
                onMove = onMoveVertex,
                onDelete = draw::deleteVertex,
                onUnpick = draw::unpick,
            )
        } else if (measuring.mode != null) {
            Spacer(Modifier.height(8.dp))
            MeasurePanel(
                mode = measuring.mode ?: MeasureMode.DISTANCE,
                points = measuring.points,
                onUndo = measuring::undo,
                onClear = measuring::clear,
                onClose = measuring::stop,
                onCircled = onCircled,
            )
        } else if (!keyed) {
            Spacer(Modifier.height(8.dp))
            NoKey(onSettings)
        }
        track?.takeIf { !adding.placing && draw.drawing == null && measuring.mode == null }?.let { t ->
            Spacer(Modifier.height(8.dp))
            TrackPanel(
                t,
                onPause = onPauseTrack,
                onResume = onResumeTrack,
                onFinish = onFinishTrack,
                onDiscard = onDiscardTrack,
            )
        }
    }
}

/** The map's bottom row: the menu, placing a point and the AI; or while a point is placed or a shape drawn, what that needs. */
@Composable
fun MapBottomButtons(
    adding: PlacingState,
    draw: DrawingState,
    opened: Boolean,
    modifier: Modifier = Modifier,
    onPlace: () -> Unit,
    onAddVertex: () -> Unit,
    onReshaped: (Drawing) -> Unit,
    onMenu: () -> Unit,
    onAdd: () -> Unit,
    onAi: () -> Unit,
) {
    // As tall in every mode as the place button, so the buttons beside it stay where they are when it changes.
    Row(
        modifier.fillMaxWidth().padding(16.dp).height(72.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (adding.placing) {
            RoundButton(Icons.Rounded.Close, stringResource(R.string.cancel), onClick = { adding.placing = false }, size = 56.dp, solid = true)
            // The content form: the icon-and-text form hides its text from screen readers.
            ExtendedFloatingActionButton(
                onClick = onPlace,
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Rounded.Check, null)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.place_here))
            }
            Spacer(Modifier.size(56.dp)) // keeps the confirm button in the middle
        } else if (draw.drawing?.moving == true) {
            // Moving a vertex: put it at the crosshair, or leave it where it was.
            RoundButton(Icons.Rounded.Close, stringResource(R.string.cancel), onClick = draw::stopMoving, size = 56.dp, solid = true)
            ExtendedFloatingActionButton(
                onClick = draw::putVertex,
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Rounded.Check, null)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.draw_put_here))
            }
            Spacer(Modifier.size(56.dp)) // keeps the button in the middle
        } else if (draw.drawing != null) {
            val d = draw.drawing
            RoundButton(Icons.Rounded.Close, stringResource(R.string.cancel), onClick = draw::cancel, size = 56.dp, solid = true)
            ExtendedFloatingActionButton(
                onClick = onAddVertex,
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Rounded.Add, null)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.draw_add_vertex))
            }
            RoundButton(
                Icons.Rounded.Check, stringResource(R.string.draw_finish),
                onClick = {
                    val done = draw.drawing
                    draw.drawing = null
                    if (done?.fid != null) onReshaped(done) else draw.draft = done
                },
                size = 56.dp, solid = true, enabled = d?.complete == true,
                container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        } else {
            RoundButton(
                Icons.Rounded.Menu, stringResource(R.string.map_menu), onClick = onMenu,
                size = 56.dp, solid = true, container = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            RoundButton(
                Icons.Rounded.AddLocationAlt, stringResource(R.string.map_place), onClick = onAdd,
                size = 72.dp, solid = true, container = MaterialTheme.colorScheme.primary, content = MaterialTheme.colorScheme.onPrimary,
                enabled = opened,
            )
            RoundButton(
                Icons.Rounded.AutoAwesome, stringResource(R.string.map_ai), onClick = onAi,
                size = 56.dp, solid = true, container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

/** The project's name, and whether it has edits to save or is being synced; fixed and opaque. */
@Composable
private fun Title(project: String, modified: Boolean, syncing: Boolean) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp) {
        Row(Modifier.height(48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                project,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (modified || syncing) {
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(if (modified) R.string.map_unsaved_short else R.string.map_syncing_short),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (modified) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** What to do while placing a point, and where the crosshair is. */
@Composable
private fun PlacingHint(layer: String, center: () -> LatLng?, onChangeLayer: () -> Unit, locating: Boolean, accuracy: Float?, onLocate: () -> Unit, onAverage: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp,
        modifier = Modifier.widthIn(max = 560.dp),
    ) {
        // Each control beside what it is about: the change of layer by the layer's name, "my position" by the
        // coordinates, which go one to a line, label and value together.
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Icon(Icons.Rounded.OpenWith, null, modifier = Modifier.padding(top = 12.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Which layer the point goes into, so it does not land in the wrong one.
                    Text(stringResource(R.string.place_into, layer), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onChangeLayer) { Text(stringResource(R.string.place_change_layer)) }
                }
                Text(stringResource(R.string.place_hint), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        center()?.let {
                            for (line in listOf(
                                stringResource(R.string.place_longitude, DEGREES.format(Locale.ROOT, it.longitude)),
                                stringResource(R.string.place_latitude, DEGREES.format(Locale.ROOT, it.latitude)),
                            )) {
                                Text(line, style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                    IconButton(onClick = onAverage, enabled = !locating) { Icon(Icons.Rounded.Timer, stringResource(R.string.average_open)) }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(onClick = onLocate, enabled = !locating) {
                            if (locating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Rounded.MyLocation, stringResource(R.string.my_position))
                        }
                        accuracy?.let { Text("±${accuracyText(it)} m", style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
    }
}

/** No basemap without the user's Tianditu key: where to set it. */
@Composable
private fun NoKey(onSettings: () -> Unit) {
    // A colour with alpha matches no theme colour, so the text colour is given: it would be black on dark.
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = TRANSLUCENT),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = translucentEdge(),
        modifier = Modifier.widthIn(max = 560.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Key, null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.map_no_key), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onSettings) { Text(stringResource(R.string.map_set_key)) }
        }
    }
}

private const val DEGREES = "%.7f"
