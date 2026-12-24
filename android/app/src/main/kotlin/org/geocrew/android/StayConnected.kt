package org.geocrew.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The switch that keeps the team project whose sync.status is [team]
 * connected in the background ([TeamLineService]). Turned on, the phone is asked
 * for what it needs: notifications, and to run without being put to sleep.
 */
@Composable
internal fun StayConnected(graph: AppGraph, team: JsonObject?, enabled: Boolean, colors: ListItemColors, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val on = (team?.get("background") as? JsonPrimitive)?.contentOrNull == "true"
    fun turnOn() {
        onChange(true)
        // As for a track: the first time, the phone asks whether the app may run unrestricted.
        if (!unrestricted(context) && !graph.settings.batteryPrompted) {
            graph.settings.markBatteryPrompted()
            askUnrestricted(context)
        }
    }
    // Connected either way: without notifications the page says what is missing.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { turnOn() }
    // Looked at again on coming back from the phone's settings.
    val muted = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED) && !NotificationManagerCompat.from(context).areNotificationsEnabled()
    ListItem(
        headlineContent = { Text(stringResource(R.string.team_background)) },
        supportingContent = {
            Column {
                Text(stringResource(R.string.team_background_about))
                if (on && muted) {
                    Text(stringResource(R.string.team_background_muted), color = MaterialTheme.colorScheme.error, modifier = Modifier.clickable { openNotificationSettings(context) })
                }
            }
        },
        leadingContent = { Icon(Icons.Rounded.NotificationsActive, null) },
        trailingContent = { Switch(checked = on, onCheckedChange = null, enabled = enabled) },
        colors = colors,
        modifier = Modifier.toggleable(on, enabled = enabled, role = Role.Switch) { wanted ->
            val asks = wanted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            when {
                asks -> notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                wanted -> turnOn()
                else -> onChange(false)
            }
        },
    )
}
