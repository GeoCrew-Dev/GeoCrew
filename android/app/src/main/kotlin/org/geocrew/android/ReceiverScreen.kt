package org.geocrew.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.gnss.Corrections
import org.geocrew.core.project.gnss.NoReceiver
import org.geocrew.core.project.gnss.Ntrip
import org.geocrew.core.project.gnss.NtripAccount
import org.geocrew.core.project.gnss.NtripStream
import org.geocrew.core.project.gnss.ReceiverStatus
import org.geocrew.core.project.gnss.Solution

/** What a position is worth, in words. */
@StringRes
internal fun solutionName(s: Solution): Int = when (s) {
    Solution.FIXED -> R.string.rtk_fixed
    Solution.FLOAT -> R.string.rtk_float
    Solution.DIFFERENTIAL -> R.string.rtk_differential
    Solution.SINGLE -> R.string.rtk_single
    Solution.ESTIMATED -> R.string.rtk_estimated
    Solution.MANUAL, Solution.SIMULATED -> R.string.rtk_made_up
    Solution.NONE -> R.string.rtk_none
}

/** How far off, in metres, as finely as it means something: 0.02 for a fixed solution, 5 for the phone's. */
internal fun accuracyText(metres: Float): String = String.format(Locale.ROOT, if (metres < 0.995f) "%.2f" else if (metres < 9.95f) "%.1f" else "%.0f", metres)

/** Why there is no line to the receiver, and what to do about it. */
@StringRes
private fun noLine(why: NoReceiver.Why?): Int = when (why) {
    NoReceiver.Why.NOT_ALLOWED -> R.string.rtk_not_allowed
    NoReceiver.Why.BLUETOOTH_OFF -> R.string.rtk_bluetooth_off
    NoReceiver.Why.NOT_SUPPORTED -> R.string.rtk_not_supported
    else -> R.string.rtk_gone
}

/** Why there is no position to put a point at, as a string resource with the solution there is in its place: the outside receiver's reasons, or that the phone found none. */
internal fun noFixReason(context: Context): String {
    val r = receiverOf(context) ?: return context.getString(R.string.no_fix)
    val status = r.status
    val fix = status?.position(SystemClock.elapsedRealtimeNanos())
    return when {
        status?.link == ReceiverStatus.Link.FAILED -> context.getString(noLine(status.why))
        status == null || status.link != ReceiverStatus.Link.CONNECTED -> context.getString(R.string.rtk_no_line)
        fix != null && r.settings.fixedOnly -> context.getString(R.string.rtk_not_fixed, context.getString(solutionName(fix.solution)))
        else -> context.getString(R.string.rtk_no_place)
    }
}

/**
 * The outside GNSS receiver (ADR 0025): which one, how it stands, and what is set
 * about it: pole, frame, and the corrections the phone fetches for it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiverScreen(graph: AppGraph, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val receiver = graph.receiver
    val settings = receiver.settings
    val failures = failures()
    val reasons = mapOf(
        MapSourceActions.NOT_KEPT to stringResource(R.string.map_source_not_kept), ReceiverActions.BAD_HOST to stringResource(R.string.ntrip_bad_host), ReceiverActions.INCOMPLETE to stringResource(R.string.ntrip_incomplete),
    )
    var failure by remember { mutableStateOf<String?>(null) }
    suspend fun run(action: String, params: JsonObject = JsonObject(emptyMap())): Boolean {
        val done = graph.invoke(action, params)
        if (done !is Outcome.Done) failure = (done as? Outcome.Failed)?.code?.let(reasons::get) ?: failures.of(done)
        return done is Outcome.Done
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BarsOverSurface()
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.rtk_title)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = { HelpButton(Help.RECEIVER) },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (settings.on) {
                    Standing(receiver)
                    OutlinedButton(onClick = { scope.launch { run(ReceiverActions.DISCONNECT) } }) { Text(stringResource(R.string.rtk_stop)) }
                } else {
                    Picking(receiver) { found, frame ->
                        scope.launch { run(ReceiverActions.CONNECT, buildJsonObject { put("kind", found.kind.name.lowercase()); put("address", found.address); put("name", found.name); put("frame", frame.name.lowercase()) }) }
                    }
                }
                HorizontalDivider()
                Placing(settings) { params -> scope.launch { run(ReceiverActions.SETTINGS, params) } }
                HorizontalDivider()
                CorrectionsForm(receiver) { params -> run(ReceiverActions.CORRECTIONS, params) }
            }
        }
        failure?.let { MessageDialog(it) { failure = null } }
    }
}

// How the receiver in use stands.
@Composable
private fun Standing(receiver: Receiver) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtimeNanos()
            delay(500)
        }
    }
    val settings = receiver.settings
    val status = receiver.status ?: return
    val bad = MaterialTheme.colorScheme.error
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(settings.name, style = MaterialTheme.typography.titleMedium)
        when (status.link) {
            ReceiverStatus.Link.CONNECTING -> Text(stringResource(R.string.rtk_connecting), style = MaterialTheme.typography.bodyLarge)
            ReceiverStatus.Link.LOST -> Text(stringResource(R.string.rtk_lost), style = MaterialTheme.typography.bodyLarge, color = bad)
            ReceiverStatus.Link.FAILED -> Text(
                stringResource(noLine(status.why)),
                style = MaterialTheme.typography.bodyLarge, color = bad,
            )
            ReceiverStatus.Link.CONNECTED -> {
                val fix = status.position(now)
                val silent = status.heardAt == 0L || now - status.heardAt > ReceiverStatus.PATIENCE_S * 1_000_000_000L
                when {
                    fix != null -> {
                        Text(stringResource(solutionName(fix.solution)), style = MaterialTheme.typography.headlineSmall, color = if (fix.solution == Solution.FIXED) MaterialTheme.colorScheme.primary else bad)
                        Text(fix.accuracy?.let { stringResource(R.string.rtk_accuracy, accuracyText(it.toFloat())) } ?: stringResource(R.string.rtk_no_accuracy), style = MaterialTheme.typography.bodyLarge)
                        Text(String.format(Locale.ROOT, "%.8f, %.8f", fix.longitude, fix.latitude), style = MaterialTheme.typography.bodyMedium)
                        val height = fix.ellipsoidal
                        if (height != null) {
                            Text(stringResource(R.string.rtk_heights, metres(height - settings.pole), metres(fix.altitude!! - settings.pole)), style = MaterialTheme.typography.bodyMedium)
                        } else {
                            fix.altitude?.let { Text(stringResource(R.string.rtk_altitude, metres(it - settings.pole)), style = MaterialTheme.typography.bodyMedium) }
                        }
                        fix.correctionAge?.let { Text(stringResource(R.string.rtk_correction_age, String.format(Locale.ROOT, "%.0f", it)), style = MaterialTheme.typography.bodyMedium) }
                    }
                    silent -> Text(stringResource(R.string.rtk_silent), style = MaterialTheme.typography.bodyLarge, color = bad)
                    status.sentences == 0 -> Text(stringResource(R.string.rtk_no_nmea), style = MaterialTheme.typography.bodyLarge, color = bad)
                    status.fix == null -> Text(stringResource(R.string.rtk_no_gga), style = MaterialTheme.typography.bodyLarge, color = bad)
                    else -> Text(stringResource(solutionName(status.fix!!.solution)), style = MaterialTheme.typography.headlineSmall, color = bad)
                }
                status.fix?.satellites?.let { Text(pluralStringResource(R.plurals.rtk_satellites, it, it), style = MaterialTheme.typography.bodyMedium) }
            }
        }
        if (settings.corrected) {
            val c = status.corrections
            Text(
                when (c.state) {
                    Corrections.State.OFF -> stringResource(R.string.ntrip_connecting)
                    // Connecting again, it is still broken off, and for as long.
                    Corrections.State.CONNECTING -> if (c.at == 0L) stringResource(R.string.ntrip_connecting) else ageSeconds(c.at, now).let { s -> pluralStringResource(R.plurals.ntrip_broken, s, s) }
                    Corrections.State.COMING -> ageSeconds(c.at, now).let { s -> if (s > 10) pluralStringResource(R.plurals.ntrip_silent, s, s) else stringResource(R.string.ntrip_coming) }
                    Corrections.State.WAITING -> listOfNotNull(
                        if (c.at == 0L) null else ageSeconds(c.at, now).let { s -> pluralStringResource(R.plurals.ntrip_broken, s, s) },
                        if (c.why == null || c.why == Ntrip.Why.NO_ANSWER) stringResource(R.string.ntrip_waiting).takeIf { c.at == 0L } else stringResource(ntripWhy(c.why)),
                    ).joinToString("\n")
                    Corrections.State.REFUSED -> stringResource(ntripWhy(c.why))
                },
                style = MaterialTheme.typography.bodyLarge, color = if (c.state == Corrections.State.COMING && ageSeconds(c.at, now) <= 10) MaterialTheme.colorScheme.onSurface else bad,
            )
        }
        Text(stringResource(R.string.rtk_only_from_it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun metres(v: Double) = String.format(Locale.ROOT, "%.3f", v)

@StringRes
private fun ntripWhy(why: Ntrip.Why?): Int = when (why) {
    Ntrip.Why.REFUSED -> R.string.ntrip_refused
    Ntrip.Why.NO_STREAM -> R.string.ntrip_no_stream
    Ntrip.Why.NOT_A_CASTER -> R.string.ntrip_not_one
    Ntrip.Why.TURNED_DOWN -> R.string.ntrip_turned_down
    Ntrip.Why.NO_ANSWER, null -> R.string.ntrip_no_answer
}

// Which receiver to use, and in what frame its positions will be.
@SuppressLint("InlinedApi") // Android 12 and later is all there is (ADR 0002)
@Composable
private fun Picking(receiver: Receiver, onUse: (FoundReceiver, Receiver.Frame) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(mayBluetooth(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = mayBluetooth(context) }
    var found by remember { mutableStateOf<List<FoundReceiver>>(emptyList()) }
    LaunchedEffect(allowed) {
        // Paired in the settings, or plugged in, while the page is open.
        while (true) {
            found = usbReceivers(context) + pairedReceivers(context)
            delay(1_500)
        }
    }
    val last = receiver.settings
    var address by rememberSaveable { mutableStateOf(last.address) }
    var frame by rememberSaveable { mutableStateOf(last.frame) }
    val picked = found.firstOrNull { it.address == address && it.supported }
    Text(stringResource(R.string.rtk_pick), style = MaterialTheme.typography.titleMedium)
    for (f in found) {
        Row(
            Modifier.fillMaxWidth().selectable(f == picked, enabled = f.supported, role = Role.RadioButton) { address = f.address }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected = f == picked, onClick = null, enabled = f.supported)
            Column(Modifier.weight(1f)) {
                Text(f.name)
                Text(stringResource(if (!f.supported) R.string.rtk_usb_not_yet else if (f.kind == Receiver.Kind.USB) R.string.rtk_by_usb else R.string.rtk_by_bluetooth), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (!allowed) {
        Text(stringResource(R.string.rtk_ask), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { ask.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)) }) { Text(stringResource(R.string.rtk_allow)) }
    } else {
        Text(stringResource(R.string.rtk_pair_first), color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } }) { Text(stringResource(R.string.rtk_pair)) }
    }
    FrameChoice(frame) { frame = it }
    Button(
        onClick = {
            val f = picked ?: return@Button
            val chosen = frame ?: return@Button
            scope.launch { if (f.kind != Receiver.Kind.USB || askForUsb(context, f.address)) onUse(f, chosen) }
        },
        enabled = picked != null && frame != null,
    ) { Text(stringResource(R.string.rtk_use)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FrameChoice(frame: Receiver.Frame?, onPick: (Receiver.Frame) -> Unit) {
    Column {
        Text(stringResource(R.string.rtk_frame), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((f, name) in listOf(Receiver.Frame.CGCS2000 to R.string.rtk_frame_cgcs2000, Receiver.Frame.WGS84 to R.string.rtk_frame_wgs84, Receiver.Frame.UNKNOWN to R.string.rtk_frame_unknown)) {
                FilterChip(selected = f == frame, onClick = { onPick(f) }, label = { Text(stringResource(name)) })
            }
        }
        Text(
            stringResource(when (frame) { null -> R.string.rtk_frame_ask; Receiver.Frame.CGCS2000 -> R.string.rtk_frame_good; else -> R.string.rtk_frame_off }),
            style = MaterialTheme.typography.bodySmall, color = if (frame == Receiver.Frame.WGS84 || frame == Receiver.Frame.UNKNOWN) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// What is done with its positions: the pole, whether only fixed ones count, and the frame once it is in use.
@Composable
private fun Placing(settings: ReceiverSettings, onChange: (JsonObject) -> Unit) {
    var pole by rememberSaveable { mutableStateOf(if (settings.pole == 0.0) "" else Numbers.significant(settings.pole)) }
    val length = if (pole.isBlank()) 0.0 else Numbers.double(pole)?.takeIf { it in 0.0..Receiver.MOST_POLE }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            pole,
            { typed ->
                pole = typed
                // Kept as it is typed: with a button beside it, the page would be left with it not counted.
                (if (typed.isBlank()) 0.0 else Numbers.double(typed)?.takeIf { it in 0.0..Receiver.MOST_POLE })?.takeIf { it != settings.pole }?.let { onChange(buildJsonObject { put("pole", it) }) }
            },
            Modifier.weight(1f), label = { Text(stringResource(R.string.rtk_pole)) }, singleLine = true, isError = length == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            supportingText = { Text(stringResource(if (length == null) R.string.rtk_pole_wrong else R.string.rtk_pole_hint)) },
        )
    }
    Row(Modifier.fillMaxWidth().toggleable(settings.fixedOnly, role = Role.Switch) { onChange(buildJsonObject { put("fixed_only", it) }) }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.rtk_fixed_only), Modifier.weight(1f))
        Switch(settings.fixedOnly, onCheckedChange = null)
    }
    if (settings.on) FrameChoice(settings.frame) { onChange(buildJsonObject { put("frame", it.name.lowercase()) }) }
}

// The account the phone fetches corrections with, and its streams to pick from.
@Composable
private fun CorrectionsForm(receiver: Receiver, onSave: suspend (JsonObject) -> Boolean) {
    val scope = rememberCoroutineScope()
    val kept = receiver.settings
    var host by rememberSaveable { mutableStateOf(kept.host) }
    var port by rememberSaveable { mutableStateOf(kept.port.toString()) }
    var user by rememberSaveable { mutableStateOf(kept.user) }
    // Never written to what the system keeps of a page: typed again after the app was let go.
    var password by remember { mutableStateOf("") }
    var mount by rememberSaveable { mutableStateOf(kept.mount) }
    var tls by rememberSaveable { mutableStateOf(kept.tls) }
    var streams by remember { mutableStateOf<List<NtripStream>?>(null) }
    var why by remember { mutableStateOf<Ntrip.Why?>(null) }
    var asking by remember { mutableStateOf(false) }
    val read = NtripAccount.host(host)
    val number = port.trim().toIntOrNull()?.takeIf { it in 1..65535 }
    val whole = read != null && number != null && mount.isNotBlank()
    fun params(on: Boolean) = buildJsonObject {
        put("on", on)
        if (whole) {
            put("host", read!!.first)
            put("port", number)
            put("mount", mount.trim())
            put("user", user.trim())
            put("tls", tls)
        }
    }
    Text(stringResource(R.string.ntrip_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.ntrip_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(
        host, { typed -> host = typed; NtripAccount.host(typed)?.second?.let { port = it.toString() } }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ntrip_host)) }, singleLine = true,
        isError = host.isNotBlank() && read == null, supportingText = if (host.isNotBlank() && read == null) ({ Text(stringResource(R.string.ntrip_bad_host)) }) else null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    )
    OutlinedTextField(port, { port = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ntrip_port)) }, singleLine = true, isError = number == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ntrip_user)) }, singleLine = true)
    KeyField(password, { password = it }, stringResource(R.string.ntrip_password), had = receiver.hasPassword && read?.first == kept.host && number == kept.port && user.trim() == kept.user, wrong = null)
    OutlinedTextField(mount, { mount = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ntrip_mount)) }, singleLine = true)
    streams?.let { all ->
        PickList(stringResource(R.string.ntrip_streams), all.map { it.mount }, mount.takeIf { m -> all.any { it.mount == m } }.orEmpty(), required = false, empty = stringResource(R.string.ntrip_no_streams), none = stringResource(R.string.ntrip_pick_stream)) { mount = it }
        all.firstOrNull { it.mount == mount }?.let { s -> Text(listOf(s.place, s.format, s.systems).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall) }
    }
    why?.let { Text(stringResource(ntripWhy(it)), color = MaterialTheme.colorScheme.error) }
    OutlinedButton(
        onClick = {
            val account = receiver.account(read!!.first, number!!, user.trim(), password, tls)
            asking = true
            why = null
            scope.launch {
                try {
                    streams = withContext(Dispatchers.IO) { Ntrip(account).use { it.streams() } }
                } catch (e: Ntrip.Failed) {
                    why = e.why
                } catch (e: java.io.IOException) {
                    why = Ntrip.Why.NO_ANSWER
                } finally {
                    asking = false
                }
            }
        },
        enabled = read != null && number != null && !asking,
    ) { Text(stringResource(if (asking) R.string.ntrip_reading else R.string.ntrip_read)) }
    Row(Modifier.fillMaxWidth().toggleable(tls, role = Role.Switch) { tls = it }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.ntrip_tls), Modifier.weight(1f))
        Switch(tls, onCheckedChange = null)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val typed = params(true)
        val same = kept.corrected && password.isEmpty() && read?.first == kept.host && number == kept.port && mount.trim() == kept.mount && user.trim() == kept.user && tls == kept.tls
        Button(
            onClick = {
                scope.launch {
                    if (password.isNotEmpty()) receiver.offer(read!!.first, number!!, user.trim(), password)
                    try {
                        if (onSave(typed)) password = ""
                    } finally {
                        receiver.withdraw()
                    }
                }
            },
            enabled = whole && !same,
        ) {
            Text(stringResource(if (kept.corrected) R.string.save else R.string.ntrip_start))
        }
        if (kept.corrected) OutlinedButton(onClick = { scope.launch { onSave(buildJsonObject { put("on", false) }) } }) { Text(stringResource(R.string.ntrip_stop)) }
    }
}

// The system asks the user whether the app may use the USB device at [address]; whether it may.
private suspend fun askForUsb(context: Context, address: String): Boolean {
    val manager = context.getSystemService(UsbManager::class.java) ?: return false
    val device = usbDevice(context, address) ?: return false
    if (manager.hasPermission(device)) return true
    return suspendCancellableCoroutine { continuation ->
        val answer = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                context.unregisterReceiver(this)
                if (continuation.isActive) continuation.resume(manager.hasPermission(device))
            }
        }
        ContextCompat.registerReceiver(context, answer, IntentFilter(USB_ASKED), ContextCompat.RECEIVER_NOT_EXPORTED)
        continuation.invokeOnCancellation { runCatching { context.unregisterReceiver(answer) } }
        // The system writes its answer into the intent, so it may change.
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, Intent(USB_ASKED).setPackage(context.packageName), PendingIntent.FLAG_MUTABLE))
    }
}

private const val USB_ASKED = "org.geocrew.android.USB_ASKED"
