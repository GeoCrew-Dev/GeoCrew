package org.geocrew.android

import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.geocrew.core.project.gnss.Corrections
import org.geocrew.core.project.gnss.ReceiverStatus
import org.geocrew.core.project.gnss.Solution

/**
 * What the outside receiver's position is worth just now, on the map all the
 * while it is used: its solution and how far off it may be, or that it has
 * none, and for how long no corrections came. In another colour unless it is
 * a fixed one: points are put down by it. A tap opens its page.
 */
@Composable
internal fun ReceiverStrip(receiver: Receiver, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtimeNanos()
            delay(1_000)
        }
    }
    val status = receiver.status
    val fix = status?.position(maxOf(now, status.fixAt))
    val solution = when {
        fix != null -> stringResource(solutionName(fix.solution))
        status?.link == ReceiverStatus.Link.CONNECTING -> stringResource(R.string.rtk_connecting)
        status?.link == ReceiverStatus.Link.CONNECTED -> stringResource(R.string.rtk_strip_none)
        else -> stringResource(R.string.rtk_strip_lost)
    }
    val off = fix?.accuracy?.let { "±${accuracyText(it.toFloat())} m" }
    val corrections = status?.corrections
    val silent = if (!receiver.settings.corrected || corrections == null) null else when {
        corrections.state == Corrections.State.REFUSED -> stringResource(R.string.rtk_strip_refused)
        corrections.at == 0L -> null
        else -> ageSeconds(corrections.at, now).takeIf { it > SILENT_S }?.let { pluralStringResource(R.plurals.rtk_strip_silent, it, it) }
    }
    val good = fix?.solution == Solution.FIXED && silent == null
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen, modifier = modifier, shape = MaterialTheme.shapes.large, shadowElevation = 3.dp,
        color = if (good) colors.primaryContainer else colors.errorContainer, contentColor = if (good) colors.onPrimaryContainer else colors.onErrorContainer,
    ) {
        Text(listOfNotNull(solution, off, silent).joinToString(" · "), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
    }
}

// Corrections come every second; a gap of a few means nothing yet.
private const val SILENT_S = 10
