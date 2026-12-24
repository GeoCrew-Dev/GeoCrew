package org.geocrew.android

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.util.Locale
import kotlinx.coroutines.delay
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.gnss.Averaged
import org.geocrew.core.project.gnss.Averages
import org.geocrew.core.project.gnss.Reading
import org.geocrew.core.project.gnss.Solution

/** How long to stand there, in seconds: the choices, from ten seconds to ten minutes. */
internal val STANDING = listOf(10, 30, 60, 120, 300, 600)

private enum class Standing { CHOOSING, MEASURING, DONE }

/**
 * Stands on one spot and takes the mean of the positions that come
 * ([Averages]): how long is chosen first, and it can be stopped at any time.
 * What it comes to shows all the while: how many readings there are, those left
 * out, how they scatter, and how far off the mean is by that. [onUse] gets the
 * mean, when the user takes it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AverageDialog(onDismiss: () -> Unit, onUse: (Fix) -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val touch = LocalHapticFeedback.current
    var seconds by rememberSaveable { mutableIntStateOf(60) }
    var stage by remember { mutableStateOf(Standing.CHOOSING) }
    val readings = remember { mutableStateListOf<Reading>() }
    // Whether those are a receiver's: they are not mixed with the phone's own.
    var receiver by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf(0L) }
    // Readings that the user's own rule leaves out: no fixed solution.
    var refused by remember { mutableIntStateOf(0) }
    var began by remember { mutableStateOf<Long?>(null) }
    var gone by remember { mutableIntStateOf(0) }
    // Why nothing comes, once nothing has for a while.
    var problem by remember { mutableStateOf<String?>(null) }

    fun start() {
        readings.clear()
        refused = 0
        began = null
        gone = 0
        problem = null
        stage = Standing.MEASURING
    }
    if (stage == Standing.MEASURING) {
        DisposableEffect(Unit) {
            val wasOn = view.keepScreenOn
            view.keepScreenOn = true
            val end = listenToPositions(context, 1_000, context.mainExecutor) { at ->
                if (stage != Standing.MEASURING) return@listenToPositions
                val from = at.provider == Receiver.PROVIDER
                if (from != receiver) {
                    readings.clear()
                    refused = 0
                    began = null
                    receiver = from
                }
                if (from && receiverOf(context)?.settings?.fixedOnly == true && at.solution != Solution.FIXED) {
                    refused++
                } else {
                    readings += at.toReading()
                    last = at.time
                    if (began == null) began = SystemClock.elapsedRealtime()
                    problem = null
                }
            }
            onDispose {
                end?.invoke()
                view.keepScreenOn = wasOn
            }
        }
        LaunchedEffect(Unit) {
            var quiet = 0L
            var had = 0
            while (true) {
                delay(250)
                val from = began
                if (from != null) gone = ((SystemClock.elapsedRealtime() - from) / 1000).toInt()
                quiet = if (readings.size != had) 0 else quiet + 250
                had = readings.size
                if (quiet >= QUIET_MS) problem = noFixReason(context)
                if (from != null && gone >= seconds) {
                    stage = Standing.DONE
                    touch.performHapticFeedback(HapticFeedbackType.LongPress)
                    break
                }
            }
        }
    }

    val mean = remember(readings.size, readings.firstOrNull()) { Averages.of(readings) }
    AppDialog(
        // Not lost by a touch beside it, after minutes of standing there; going back, a swipe from the edge too, only stops, with what there is.
        onDismissRequest = { if (stage == Standing.MEASURING && readings.size > 1) stage = Standing.DONE else onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = stage == Standing.CHOOSING),
        twoPane = true,
        icon = { Icon(Icons.Rounded.Timer, null) },
        title = { TitleWithHelp(stringResource(R.string.average_title), Help.AVERAGE) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (stage == Standing.CHOOSING) {
                    Text(stringResource(R.string.average_how_long), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (s in STANDING) FilterChip(selected = seconds == s, onClick = { seconds = s }, label = { Text(standingText(s)) })
                    }
                    Text(stringResource(R.string.average_stand), style = MaterialTheme.typography.bodyMedium)
                    return@Column
                }
                if (stage == Standing.MEASURING) {
                    LinearProgressIndicator(progress = { (gone.toFloat() / seconds).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text(
                        if (began == null) stringResource(R.string.average_waiting) else pluralStringResource(R.plurals.average_left, (seconds - gone).coerceAtLeast(0), (seconds - gone).coerceAtLeast(0)),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (refused > 0) Text(pluralStringResource(R.plurals.average_not_fixed, refused, refused))
                mean?.let { MeanOf(it, readings) }
            }
        },
        confirmButton = {
            when (stage) {
                Standing.CHOOSING -> TextButton(onClick = ::start) { Text(stringResource(R.string.average_start)) }
                Standing.MEASURING -> TextButton(enabled = readings.size > 1, onClick = { stage = Standing.DONE }) { Text(stringResource(R.string.average_stop)) }
                Standing.DONE -> TextButton(
                    enabled = mean != null,
                    onClick = { mean?.let { onUse(Fix(it.longitude, it.latitude, it.accuracy?.toFloat(), last, it.height, receiver, it.solution, it)) } },
                ) { Text(stringResource(R.string.average_use)) }
            }
        },
        dismissButton = {
            Row {
                if (stage == Standing.DONE) TextButton(onClick = { stage = Standing.CHOOSING }) { Text(stringResource(R.string.average_again)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** What [mean] comes to of [readings]: a picture of how they lie, and the numbers. */
@Composable
private fun MeanOf(mean: Averaged, readings: List<Reading>) {
    val scatter = mean.scatter
    val dots = MaterialTheme.colorScheme.primary
    val lines = MaterialTheme.colorScheme.onSurfaceVariant
    if (scatter != null) {
        val described = stringResource(R.string.average_scatter, fineText(scatter.toFloat()))
        Canvas(Modifier.fillMaxWidth().height(120.dp).clipToBounds().semantics { contentDescription = described }) {
            // What was used fills the height; what strayed may be off the picture.
            val reach = maxOf(mean.farthest, scatter, 0.001) * 1.15
            val metre = size.height / 2 / reach
            for (r in readings) {
                val (east, north) = Averages.offset(r, mean)
                drawCircle(dots, 2.5.dp.toPx(), center + Offset((east * metre).toFloat(), (-north * metre).toFloat()), alpha = 0.5f)
            }
            drawCircle(lines, (scatter * metre).toFloat(), style = Stroke(1.5.dp.toPx()))
            val arm = 7.dp.toPx()
            drawLine(lines, center - Offset(arm, 0f), center + Offset(arm, 0f), 2.dp.toPx())
            drawLine(lines, center - Offset(0f, arm), center + Offset(0f, arm), 2.dp.toPx())
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(pluralStringResource(R.plurals.average_used, mean.used, mean.used))
        if (mean.strayed > 0) Text(pluralStringResource(R.plurals.average_strayed, mean.strayed, mean.strayed))
        if (mean.weaker > 0) Text(pluralStringResource(R.plurals.average_weaker, mean.weaker, mean.weaker))
        if (scatter != null) Text(stringResource(R.string.average_scatter, fineText(scatter.toFloat())))
        mean.error?.let { Text(stringResource(R.string.average_error, fineText(it.toFloat())), style = MaterialTheme.typography.titleMedium) }
        // The mean's error says nothing of what is wrong with every reading.
        if (scatter != null) Text(stringResource(R.string.average_not_all), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** [seconds] as people say them: 30 seconds, 2 minutes. */
@Composable
private fun standingText(seconds: Int): String =
    if (seconds < 60) pluralStringResource(R.plurals.average_seconds, seconds, seconds) else pluralStringResource(R.plurals.average_minutes, seconds / 60, seconds / 60)

/** Metres as finely as a mean goes: to the millimetre below a decimetre. */
internal fun fineText(metres: Float): String = if (metres < 0.0995f) String.format(Locale.ROOT, "%.3f", metres) else accuracyText(metres)

// With nothing for so long, the reason is said.
private const val QUIET_MS = 10_000L
