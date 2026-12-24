package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.EditLocationAlt
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.ai.QuickButton
import org.geocrew.core.files.manual.Help

/** How map tool [tool] shows now: some change name and icon, some cannot be used, and a measuring tool in use is on. */
@Composable
fun mapToolState(
    tool: MapTool,
    settings: AppSettings,
    team: TeamState,
    measuring: MeasuringState,
    history: Pair<Boolean, Boolean>,
    opened: Boolean,
    track: Track?,
): ToolState {
    val plain = ToolState(stringResource(tool.label), tool.icon)
    return when (tool) {
        MapTool.UNDO -> plain.copy(enabled = history.first)
        MapTool.REDO -> plain.copy(enabled = history.second)
        MapTool.ADD_FEATURE, MapTool.SPEAK -> plain.copy(enabled = opened)
        MapTool.SNAP -> plain.copy(on = settings.snapping)
        // A locked map is always north up.
        MapTool.NORTH_UP -> plain.copy(enabled = !settings.rotationLocked)
        MapTool.LOCK_ROTATION -> if (settings.rotationLocked) ToolState(stringResource(R.string.tool_unlock_rotation), Icons.Rounded.ScreenRotation, on = true) else plain
        MapTool.EDITORS -> plain.copy(on = team.editorsShown, enabled = team.linked)
        MapTool.CHAT -> plain.copy(enabled = team.linked)
        MapTool.WEB_LOGIN -> plain.copy(enabled = team.linked)
        MapTool.SHARE_POSITION -> if (team.sharing) ToolState(stringResource(R.string.tool_stop_sharing_position), Icons.Rounded.LocationOff, on = true) else plain.copy(enabled = team.linked)
        // An online project's data does not leave the app (ADR 0018).
        MapTool.EXPORT, MapTool.PDF -> plain.copy(enabled = team.exportable)
        MapTool.SCREENSHOT -> plain.copy(enabled = !team.online)
        MapTool.MEASURE_DISTANCE -> plain.copy(on = measuring.mode == MeasureMode.DISTANCE)
        MapTool.MEASURE_AREA -> plain.copy(on = measuring.mode == MeasureMode.AREA)
        MapTool.AZIMUTH -> plain.copy(on = measuring.mode == MeasureMode.AZIMUTH)
        MapTool.PICK -> plain.copy(on = measuring.mode == MeasureMode.PICK)
        MapTool.CIRCLE -> plain.copy(on = measuring.mode == MeasureMode.CIRCLE, enabled = opened)
        MapTool.TRACK -> if (track != null) ToolState(stringResource(R.string.tool_track_finish), Icons.Rounded.Stop, on = track.recording) else plain
        else -> plain
    }
}

/**
 * The map's toolbar: the tools the user put there ([MapTool]) and buttons of
 * their own, translucent, in [columns], the first at the right edge; one that
 * is too long is scrolled. A tool in use is shown on.
 */
@Composable
fun MapToolbar(columns: List<List<BarItem>>, stateOf: @Composable (MapTool) -> ToolState, onTool: (MapTool) -> Unit, onOwn: (QuickButton) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(TOOL_GAP), verticalAlignment = Alignment.Top) {
        for (column in columns.reversed()) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(TOOL_GAP)) {
                for (item in column) {
                    if (item is BarItem.Own) {
                        OwnButton(item.button) { onOwn(item.button) }
                        continue
                    }
                    val tool = (item as BarItem.Tool).tool
                    val shown = stateOf(tool)
                    RoundButton(
                        shown.icon, shown.label, onClick = { onTool(tool) }, enabled = shown.enabled,
                        container = if (shown.on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        content = if (shown.on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** The map's menu in levels (backlog: tiered menus of GIS and map tools); groups fill up tool by tool. */
@Composable
fun MapMenu(
    project: String,
    settings: AppSettings,
    team: TeamState,
    stateOf: @Composable (MapTool) -> ToolState,
    onTool: (MapTool) -> Unit,
    onToolbar: () -> Unit,
    onAnalysis: (ActionSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    @Composable
    fun entry(tool: MapTool): MenuTool = stateOf(tool).let { MenuTool(it.label, it.icon) { onTool(tool) } }
    val groupIcons = mapOf(
        R.string.menu_edit to Icons.Rounded.EditLocationAlt,
        R.string.menu_map to Icons.Rounded.Map,
        R.string.menu_measure to Icons.Rounded.Straighten,
        R.string.menu_location to Icons.Rounded.GpsFixed,
        R.string.menu_analysis to Icons.Rounded.Calculate,
        R.string.menu_data to Icons.Rounded.Storage,
        R.string.project_section to Icons.Rounded.Folder,
    )
    MenuSheet(
        title = project,
        entries = MapTool.entries.filter { it.group == null }.map { entry(it) } + MapTool.GROUPS.map { group ->
            val tools = MapTool.entries.filter { it.group == group }
                // A locked map is always north up.
                .filterNot { it == MapTool.NORTH_UP && settings.rotationLocked }
                // Who edited what is a team's project's.
                .filterNot { it == MapTool.EDITORS && !team.linked }
                // An online project's data does not leave the app (ADR 0018).
                .filterNot { ((it == MapTool.EXPORT || it == MapTool.PDF) && !team.exportable) || (it == MapTool.SCREENSHOT && team.online) }
                .map { entry(it) }
            val extra: List<MenuEntry> = when (group) {
                R.string.menu_map -> listOf(MenuTool(stringResource(R.string.toolbar_edit), Icons.Rounded.DashboardCustomize, onToolbar))
                // The analysis tools in their six groups, each drawn from its action (ADR 0017).
                R.string.menu_analysis -> analysisGroups(onAnalysis)
                else -> emptyList()
            }
            MenuGroup(stringResource(group), groupIcons.getValue(group), tools + extra)
        },
        help = { group ->
            when (group?.icon) {
                Icons.Rounded.EditLocationAlt -> Help.DRAWING
                Icons.Rounded.Straighten -> Help.MEASURING
                Icons.Rounded.GpsFixed -> Help.POSITION
                Icons.Rounded.Calculate -> Help.ANALYSIS
                Icons.Rounded.Storage -> Help.FILES
                Icons.Rounded.Folder -> Help.PROJECT_SETTINGS
                else -> Help.MENU
            }
        },
        onDismiss = onDismiss,
    )
}

/** How big a tool's button on the map's toolbar is, and the space between two. */
val TOOL_SIZE = 48.dp
val TOOL_GAP = 12.dp
