package org.geocrew.android

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.geocrew.core.files.manual.Help

private const val SOURCE = "https://github.com/GeoCrew-Dev/GeoCrew"

/** What GeoCrew is, its version, where its code is, the licences and whose map data it shows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(updates: Updates, onBack: () -> Unit, onUpdate: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val noBrowser = stringResource(R.string.about_no_browser)
    fun browse(url: String) {
        val opened = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }.isSuccess
        if (!opened) Toast.makeText(context, noBrowser, Toast.LENGTH_LONG).show()
    }
    // Looking for a newer version: unknown, looking, the newest already, a newer one, or no answer.
    var look by remember { mutableStateOf(if (updates.newer != null) Look.NEWER else Look.NONE) }
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                actions = { HelpButton(Help.ABOUT) },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Spacer(Modifier.height(16.dp))
            // The launcher icon: a white pin on the app's teal.
            Box(
                Modifier.size(96.dp).clip(CircleShape).background(colorResource(R.color.ic_launcher_background)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Place, null, tint = Color.White, modifier = Modifier.size(56.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
            Text(
                stringResource(R.string.about_version, version),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.about_tagline),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ElevatedCard(Modifier.fillMaxWidth()) {
                val colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                if (updates.checks) {
                    val newer = updates.newer
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.update_check)) },
                        supportingContent = {
                            when (look) {
                                Look.NONE -> null
                                Look.LOOKING -> stringResource(R.string.update_looking)
                                Look.NEWEST -> stringResource(R.string.update_newest)
                                Look.NEWER -> newer?.let { stringResource(R.string.update_banner, it.version.toString()) }
                                Look.FAILED -> stringResource(R.string.update_no_answer)
                            }?.let { Text(it) }
                        },
                        leadingContent = { Icon(Icons.Rounded.SystemUpdate, null) },
                        colors = colors,
                        modifier = Modifier.clickable(enabled = look != Look.LOOKING) {
                            // A look by hand, which also tells again of a version set not to be told of.
                            look = Look.LOOKING
                            scope.launch {
                                look = runCatching { updates.checkByHand() }.fold({ if (it != null) Look.NEWER else Look.NEWEST }, { Look.FAILED })
                                // No answer now, but one found before: that one, as it was.
                                if (look == Look.NEWER || (look == Look.FAILED && updates.newer != null)) onUpdate()
                            }
                        },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                }
                ListItem(
                    headlineContent = { Text(stringResource(R.string.about_source)) },
                    supportingContent = { Text(SOURCE.removePrefix("https://")) },
                    leadingContent = { Icon(Icons.Rounded.Code, null) },
                    trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                    colors = colors,
                    modifier = Modifier.clickable { browse(SOURCE) },
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                // The crash reports kept on this phone, packed and handed to the share sheet.
                val crashes = remember { Crashes.reports(Crashes.dir(context)).size }
                val shareTitle = stringResource(R.string.about_crashes_share)
                ListItem(
                    headlineContent = { Text(stringResource(R.string.about_crashes)) },
                    supportingContent = {
                        Text(if (crashes == 0) stringResource(R.string.about_crashes_none) else pluralStringResource(R.plurals.about_crashes_some, crashes, crashes))
                    },
                    leadingContent = { Icon(Icons.Rounded.BugReport, null) },
                    colors = colors,
                    modifier = Modifier.clickable(enabled = crashes > 0) {
                        scope.launch {
                            val packed = withContext(Dispatchers.IO) {
                                runCatching { Crashes.pack(Crashes.dir(context), File(File(context.cacheDir, "diagnostics"), "geocrew-crashes.zip")) }.getOrNull()
                            }
                            packed?.let { shareAll(context, listOf(it), shareTitle) }
                        }
                    },
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                ListItem(
                    headlineContent = { Text(stringResource(R.string.about_licenses)) },
                    supportingContent = { Text(stringResource(R.string.about_licenses_body)) },
                    leadingContent = { Icon(Icons.Rounded.Gavel, null) },
                    colors = colors,
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                // The EPSG Dataset comes with PROJ's proj.db: its terms ask that IOGP be named and the terms made known.
                ListItem(
                    headlineContent = { Text(stringResource(R.string.about_crs_data)) },
                    supportingContent = { Text(stringResource(R.string.about_crs_data_body)) },
                    leadingContent = { Icon(Icons.Rounded.Language, null) },
                    trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                    colors = colors,
                    modifier = Modifier.clickable { browse(EPSG_TERMS) },
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                ListItem(
                    headlineContent = { Text(stringResource(R.string.about_map_data)) },
                    supportingContent = { Text(stringResource(R.string.about_map_data_body)) },
                    leadingContent = { Icon(Icons.Rounded.Map, null) },
                    colors = colors,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// Where the About page's look for a newer version stands.
private enum class Look { NONE, LOOKING, NEWEST, NEWER, FAILED }

/** The terms of use of the EPSG Dataset, which the app carries in PROJ's proj.db. */
private const val EPSG_TERMS = "https://epsg.org/terms-of-use.html"
