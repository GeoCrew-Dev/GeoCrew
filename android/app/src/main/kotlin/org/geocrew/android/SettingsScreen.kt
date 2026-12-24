package org.geocrew.android

import android.text.format.Formatter
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Rule
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FrontHand
import androidx.compose.material.icons.rounded.HowToReg
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SettingsBrightness
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.geocrew.core.files.manual.Help

/** The app's settings: appearance, language, the map's key and where projects are. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(graph: AppGraph, onBack: () -> Unit, onAbout: () -> Unit, onPermissions: () -> Unit) {
    val context = LocalContext.current
    val settings = graph.settings
    var askKey by remember { mutableStateOf(false) }
    var relocating by remember { mutableStateOf(false) }
    var reading by rememberSaveable { mutableStateOf(false) }
    var sampling by remember { mutableStateOf(false) }
    var askCache by remember { mutableStateOf(false) }
    var clearingCache by remember { mutableStateOf(false) }
    // How much the map's tile cache holds; read again after it is cleared.
    var cacheUsed by remember { mutableStateOf<Long?>(null) }
    var cacheReads by remember { mutableIntStateOf(0) }
    LaunchedEffect(cacheReads) { cacheUsed = withContext(Dispatchers.IO) { MapCache.used(context) } }
    val scope = rememberCoroutineScope()
    var ruling by rememberSaveable { mutableStateOf(false) }
    var trusting by rememberSaveable { mutableStateOf(false) }
    var cacheFailed by remember { mutableStateOf(false) }
    var askLanguage by remember { mutableStateOf(false) }
    var askSnap by remember { mutableStateOf(false) }
    var askTrackInterval by remember { mutableStateOf(false) }
    var askTrackStep by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(TiandituKey.read(context)) }
    val language = remember { AppLanguage.current(context) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                actions = { HelpButton(Help.SETTINGS) },
            )
        },
    ) { padding ->
        // List items take the screen's own colour, so the page has no bands.
        val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item { SectionHeader(stringResource(R.string.settings_appearance)) }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.bodyLarge)
                    val modes = listOf(
                        Triple(ThemeMode.SYSTEM, R.string.theme_system, Icons.Rounded.SettingsBrightness),
                        Triple(ThemeMode.LIGHT, R.string.theme_light, Icons.Rounded.LightMode),
                        Triple(ThemeMode.DARK, R.string.theme_dark, Icons.Rounded.DarkMode),
                    )
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        modes.forEachIndexed { index, (mode, label, icon) ->
                            SegmentedButton(
                                selected = settings.themeMode == mode,
                                onClick = { settings.setTheme(mode) },
                                shape = SegmentedButtonDefaults.itemShape(index, modes.size),
                                icon = { Icon(icon, null, modifier = Modifier.size(18.dp)) },
                            ) { Text(stringResource(label)) }
                        }
                    }
                }
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_dynamic_color)) },
                    supportingContent = { Text(stringResource(R.string.settings_dynamic_color_body)) },
                    leadingContent = { Icon(Icons.Rounded.Palette, null) },
                    trailingContent = { Switch(checked = settings.dynamicColor, onCheckedChange = settings::setDynamic) },
                    modifier = Modifier.clickable { settings.setDynamic(!settings.dynamicColor) },
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_contrast)) },
                    supportingContent = { Text(stringResource(R.string.settings_contrast_body)) },
                    leadingContent = { Icon(Icons.Rounded.Contrast, null) },
                    trailingContent = { Switch(checked = settings.highContrast, onCheckedChange = settings::changeHighContrast) },
                    modifier = Modifier.clickable { settings.changeHighContrast(!settings.highContrast) },
                )
            }
            item {
                val activity = LocalActivity.current
                fun wear(on: Boolean) {
                    settings.changeGloves(on)
                    activity?.recreate()
                }
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_gloves)) },
                    supportingContent = { Text(stringResource(R.string.settings_gloves_body)) },
                    leadingContent = { Icon(Icons.Rounded.FrontHand, null) },
                    trailingContent = { Switch(checked = settings.gloves, onCheckedChange = ::wear) },
                    modifier = Modifier.clickable { wear(!settings.gloves) },
                )
            }
            if (graph.updates.checks) {
                item {
                    ListItem(
                        colors = clear,
                        headlineContent = { Text(stringResource(R.string.update_auto)) },
                        supportingContent = { Text(stringResource(R.string.update_auto_body)) },
                        leadingContent = { Icon(Icons.Rounded.SystemUpdate, null) },
                        trailingContent = { Switch(checked = graph.updates.auto, onCheckedChange = graph.updates::changeAuto) },
                        modifier = Modifier.clickable { graph.updates.changeAuto(!graph.updates.auto) },
                    )
                }
                item {
                    ListItem(
                        colors = clear,
                        headlineContent = { Text(stringResource(R.string.update_nightly)) },
                        supportingContent = { Text(stringResource(R.string.update_nightly_body)) },
                        leadingContent = { Icon(Icons.Rounded.Science, null) },
                        trailingContent = { Switch(checked = graph.updates.nightly, onCheckedChange = graph.updates::changeNightly) },
                        modifier = Modifier.clickable { graph.updates.changeNightly(!graph.updates.nightly) },
                    )
                }
            }
            item { SectionHeader(stringResource(R.string.settings_language)) }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_language)) },
                    supportingContent = {
                        Text(if (AppLanguage.canChoose) languageName(language) else stringResource(R.string.settings_language_unavailable))
                    },
                    leadingContent = { Icon(Icons.Rounded.Translate, null) },
                    modifier = Modifier.clickable(enabled = AppLanguage.canChoose) { askLanguage = true },
                )
            }
            item { SectionHeader(stringResource(R.string.settings_map)) }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_tianditu_key)) },
                    supportingContent = { Text(stringResource(if (key != null) R.string.key_set else R.string.key_not_set)) },
                    leadingContent = { Icon(Icons.Rounded.Key, null) },
                    modifier = Modifier.clickable { askKey = true },
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_map_cache)) },
                    supportingContent = {
                        Text(stringResource(R.string.map_cache_value, Formatter.formatShortFileSize(context, cacheUsed ?: 0), cacheSize(settings.mapCacheMb)))
                    },
                    leadingContent = { Icon(Icons.Rounded.Cached, null) },
                    trailingContent = { TextButton(onClick = { clearingCache = true }) { Text(stringResource(R.string.map_cache_clear)) } },
                    modifier = Modifier.clickable { askCache = true },
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_snap_reach)) },
                    supportingContent = { Text(snapReachName(settings.snapReach)) },
                    leadingContent = { Icon(Icons.Rounded.FilterCenterFocus, null) },
                    modifier = Modifier.clickable { askSnap = true },
                )
            }
            item { SectionHeader(stringResource(R.string.tool_track)) }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_track_interval)) },
                    supportingContent = { Text(stringResource(R.string.track_interval_value, settings.trackInterval)) },
                    leadingContent = { Icon(Icons.Rounded.Timer, null) },
                    modifier = Modifier.clickable { askTrackInterval = true },
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_track_step)) },
                    supportingContent = { Text(stringResource(R.string.track_step_value, settings.trackStep)) },
                    leadingContent = { Icon(Icons.Rounded.Straighten, null) },
                    modifier = Modifier.clickable { askTrackStep = true },
                )
            }
            item { SectionHeader(stringResource(R.string.team_section)) }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_files_wifi)) },
                    supportingContent = { Text(stringResource(R.string.settings_files_wifi_body)) },
                    leadingContent = { Icon(Icons.Rounded.Wifi, null) },
                    trailingContent = { Switch(checked = settings.filesOnWifi, onCheckedChange = settings::changeFilesOnWifi) },
                    modifier = Modifier.clickable { settings.changeFilesOnWifi(!settings.filesOnWifi) },
                )
            }
            item { SectionHeader(stringResource(R.string.map_ai)) }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.ai_model_title)) },
                    supportingContent = {
                        val (_, calls, tokens) = graph.ai.monthUse
                        Text(
                            if (graph.ai.model.isEmpty()) stringResource(R.string.ai_model_not_set)
                            else graph.ai.model + " · " + pluralStringResource(R.plurals.ai_month_use, calls, calls, tokens),
                        )
                    },
                    leadingContent = { Icon(Icons.Rounded.AutoAwesome, null) },
                    modifier = Modifier.clickable { graph.ai.asking = true },
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.ai_trust)) },
                    supportingContent = { Text(trustName(settings.trust)) },
                    leadingContent = { Icon(Icons.Rounded.HowToReg, null) },
                    modifier = Modifier.clickable { trusting = true },
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.speech)) },
                    supportingContent = { Text(stringResource(if (graph.speech.service != null) R.string.speech_service else R.string.speech_phone) + " · " + stringResource(when (graph.speech.aloud) { Aloud.NOTHING -> R.string.speech_aloud_nothing; Aloud.RESULT -> R.string.speech_aloud_result; Aloud.ALL -> R.string.speech_aloud_all })) },
                    leadingContent = { Icon(Icons.Rounded.RecordVoiceOver, null) },
                    modifier = Modifier.clickable { graph.speech.asking = true },
                )
            }
            item {
                val rules = graph.rules.rules
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.rules)) },
                    supportingContent = { Text(if (rules.isEmpty()) stringResource(R.string.rules_about) else rules.joinToString(stringResource(R.string.list_separator)) { it.text }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.AutoMirrored.Rounded.Rule, null) },
                    modifier = Modifier.clickable { ruling = true },
                )
            }
            item { SectionHeader(stringResource(R.string.settings_storage)) }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_projects_folder)) },
                    supportingContent = { Text(graph.root.path) },
                    leadingContent = { Icon(Icons.Rounded.Folder, null) },
                )
            }
            if (graph.inOwnFolder) {
                item {
                    ListItem(
                        colors = clear,
                        headlineContent = { Text(stringResource(R.string.relocate_item)) },
                        supportingContent = { Text(stringResource(if (graph.hasAllFilesAccess) R.string.relocate_item_body else R.string.relocate_item_permission)) },
                        leadingContent = { Icon(Icons.Rounded.DriveFileMove, null) },
                        // Without the permission there is nowhere to move them: it is given on that page.
                        modifier = Modifier.clickable { if (graph.hasAllFilesAccess) relocating = true else onPermissions() },
                    )
                }
            }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.settings_permissions)) },
                    leadingContent = { Icon(Icons.Rounded.VerifiedUser, null) },
                    modifier = Modifier.clickable(onClick = onPermissions),
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.manual)) },
                    supportingContent = { Text(stringResource(R.string.manual_body)) },
                    leadingContent = { Icon(Icons.AutoMirrored.Rounded.MenuBook, null) },
                    modifier = Modifier.clickable { reading = true },
                )
            }
            item {
                val sample = graph.firstSteps.project
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.first_sample)) },
                    supportingContent = { Text(sample?.let { stringResource(R.string.first_sample_there, it) } ?: stringResource(R.string.first_sample_body)) },
                    leadingContent = { Icon(Icons.Rounded.Checklist, null) },
                    // One at a time: it is on the home screen already.
                    modifier = if (sample == null) Modifier.clickable { sampling = true } else Modifier,
                )
            }
            item {
                ListItem(
                    colors = clear,
                    headlineContent = { Text(stringResource(R.string.about)) },
                    leadingContent = { Icon(Icons.Rounded.Info, null) },
                    modifier = Modifier.clickable(onClick = onAbout),
                )
            }
        }
    }

    if (relocating) RelocateDialog(graph) { relocating = false }
    if (reading) ManualDialog { reading = false }
    if (sampling) MakeSampleDialog(graph, onDismiss = { sampling = false }) { sampling = false }

    if (askSnap) {
        AppDialog(
            onDismissRequest = { askSnap = false },
            title = { Text(stringResource(R.string.settings_snap_reach)) },
            text = {
                Column {
                    Text(stringResource(R.string.snap_reach_body), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                    for (dp in SNAP_REACHES) {
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                askSnap = false
                                settings.changeSnapReach(dp)
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.snapReach == dp, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(snapReachName(dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { askSnap = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (askTrackInterval) {
        ChoiceDialog(
            title = stringResource(R.string.settings_track_interval),
            body = stringResource(R.string.track_interval_body),
            choices = TRACK_INTERVALS,
            chosen = settings.trackInterval,
            label = { stringResource(R.string.track_interval_value, it) },
            onDismiss = { askTrackInterval = false },
        ) { settings.changeTrackInterval(it) }
    }
    if (askTrackStep) {
        ChoiceDialog(
            title = stringResource(R.string.settings_track_step),
            body = stringResource(R.string.track_step_body),
            choices = TRACK_STEPS,
            chosen = settings.trackStep,
            label = { stringResource(R.string.track_step_value, it) },
            onDismiss = { askTrackStep = false },
        ) { settings.changeTrackStep(it) }
    }
    if (askCache) {
        AppDialog(
            onDismissRequest = { askCache = false },
            title = { Text(stringResource(R.string.map_cache_limit)) },
            text = {
                Column {
                    for (mb in MapCache.CHOICES) {
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                askCache = false
                                settings.changeMapCache(mb)
                                MapCache.limit(context, mb)
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.mapCacheMb == mb, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(cacheSize(mb), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { askCache = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (clearingCache) {
        AppDialog(
            onDismissRequest = { clearingCache = false },
            title = { Text(stringResource(R.string.map_cache_clear_title)) },
            confirmButton = {
                TextButton(onClick = {
                    clearingCache = false
                    scope.launch {
                        if (!MapCache.clear(context)) cacheFailed = true
                        cacheReads++
                    }
                }) { Text(stringResource(R.string.map_cache_clear)) }
            },
            dismissButton = { TextButton(onClick = { clearingCache = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (cacheFailed) {
        AppDialog(
            onDismissRequest = { cacheFailed = false },
            text = { Text(stringResource(R.string.map_cache_clear_failed)) },
            confirmButton = { TextButton(onClick = { cacheFailed = false }) { Text(stringResource(R.string.ok)) } },
        )
    }
    if (graph.ai.asking) AiModelsDialog(graph.ai)
    if (ruling) RulesDialog(graph) { ruling = false }
    if (graph.speech.asking) SpeechDialog(graph) { graph.speech.asking = false }
    if (trusting) TrustDialog(settings) { trusting = false }
    if (askKey) {
        KeyDialog(current = key.orEmpty(), onDismiss = { askKey = false }, onSave = {
            TiandituKey.write(context, it)
            key = it
            askKey = false
        })
    }
    if (askLanguage) {
        AppDialog(
            onDismissRequest = { askLanguage = false },
            icon = { Icon(Icons.Rounded.Translate, null) },
            title = { Text(stringResource(R.string.settings_language)) },
            text = {
                Column {
                    for (choice in AppLanguage.Choice.entries) {
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(selected = choice == language, role = Role.RadioButton, onClick = {
                                    askLanguage = false
                                    AppLanguage.set(context, choice) // Android makes the screens again in it
                                })
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == language, onClick = null)
                            Text(languageName(choice), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { askLanguage = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun languageName(choice: AppLanguage.Choice): String = when (choice) {
    AppLanguage.Choice.SYSTEM -> stringResource(R.string.language_system)
    AppLanguage.Choice.CHINESE -> stringResource(R.string.language_zh)
    AppLanguage.Choice.ENGLISH -> stringResource(R.string.language_en)
}

/** The user's own Tianditu key (ADR 0015). */
@Composable
fun KeyDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    val valid = TiandituKey.isValid(text.trim())
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.Rounded.Key, null) },
        title = { Text(stringResource(R.string.key_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.key_hint)) },
                singleLine = true,
                isError = text.isNotEmpty() && !valid,
                supportingText = { if (text.isNotEmpty() && !valid) Text(stringResource(R.string.key_invalid)) },
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// One of a few [choices], with a word on what it does: picking one closes it.
@Composable
private fun ChoiceDialog(title: String, body: String, choices: List<Int>, chosen: Int, label: @Composable (Int) -> String, onDismiss: () -> Unit, onChoose: (Int) -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                for (choice in choices) {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            onDismiss()
                            onChoose(choice)
                        }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = chosen == choice, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label(choice), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// A snapping distance as people read it: a word for it.
@Composable
private fun snapReachName(dp: Int): String = stringResource(
    when (dp) {
        8 -> R.string.snap_reach_near
        24 -> R.string.snap_reach_far
        32 -> R.string.snap_reach_farther
        else -> R.string.snap_reach_default
    },
)

// A cache size in MB as people read it: 500 MB, 1 GB.
private fun cacheSize(mb: Int): String = if (mb >= 1024 && mb % 1024 == 0) "${mb / 1024} GB" else "$mb MB"
