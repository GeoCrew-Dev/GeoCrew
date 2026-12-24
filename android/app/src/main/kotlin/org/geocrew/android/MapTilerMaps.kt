package org.geocrew.android

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.MapTiler

private fun styleName(style: MapTiler.Style): Int = when (style) {
    MapTiler.Style.SATELLITE -> R.string.maptiler_satellite
    MapTiler.Style.HYBRID -> R.string.maptiler_hybrid
    MapTiler.Style.OUTDOOR -> R.string.maptiler_outdoor
    MapTiler.Style.TOPO -> R.string.maptiler_topo
    MapTiler.Style.STREETS -> R.string.maptiler_streets
}

/** Why a map was not added, in the user's words. */
@Composable
internal fun mapSourceFailures(): Map<String, String> = mapOf(
    MapSourceActions.NO_KEY to stringResource(R.string.maptiler_no_key),
    MapSourceActions.KEY_REFUSED to stringResource(R.string.maptiler_key_refused),
    MapSourceActions.NO_CONNECTION to stringResource(R.string.maptiler_no_connection),
    MapSourceActions.NO_ANSWER to stringResource(R.string.maptiler_no_answer),
    MapSourceActions.NOT_KEPT to stringResource(R.string.map_source_not_kept),
)

/** Adds one of MapTiler's maps, with the user's own key; MapTiler is asked whether the key is good first. [onAdded] gets the map's kind. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MapTilerDialog(graph: AppGraph, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val reasons = mapSourceFailures()
    val failures = failures()
    val had = remember { graph.ownMaps.hasKey(MapTiler.ID) }
    var style by remember { mutableStateOf<MapTiler.Style?>(null) }
    var key by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val typed = key.trim()
    val name = style?.let { "MapTiler " + stringResource(styleName(it)) }
    fun add() {
        val chosen = style ?: return
        val id = UUID.randomUUID().toString()
        asking = true
        failure = null
        scope.launch {
            try {
                if (typed.isNotEmpty()) graph.ownMaps.offer(MapTiler.ID, listOf(typed))
                val added = graph.invoke(MapSourceActions.ADD, buildJsonObject { put("id", id); put("name", name); put("provider", MapTiler.ID); put("map", chosen.id) })
                if (added is Outcome.Done) onAdded(MapSource.PREFIX + id) else failure = (added as? Outcome.Failed)?.code?.let(reasons::get) ?: failures.of(added)
            } finally {
                // Kept by now if it was good; one that was not, or that nobody waited for, is forgotten.
                graph.ownMaps.withdraw(MapTiler.ID)
                asking = false
            }
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.maptiler_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (one in MapTiler.Style.entries) FilterChip(selected = one == style, onClick = { style = one }, label = { Text(stringResource(styleName(one))) })
                }
                KeyField(key, onChange = { key = it; failure = null }, label = stringResource(R.string.maptiler_key), had = had, wrong = failure ?: if (typed.isNotEmpty() && !MapTiler.isKey(typed)) stringResource(R.string.maptiler_key_wrong) else null)
                Text(stringResource(R.string.maptiler_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = ::add, enabled = !asking && style != null && (if (typed.isEmpty()) had else MapTiler.isKey(typed))) {
                Text(stringResource(if (asking) R.string.maptiler_checking else R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A key being typed: shown as dots, so that no picture of the screen has it, and never filled in with the one kept. */
@Composable
internal fun KeyField(value: String, onChange: (String) -> Unit, label: String, had: Boolean, wrong: String?) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, isError = wrong != null,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        supportingText = (wrong ?: if (had) stringResource(R.string.map_key_kept) else null)?.let { { Text(it) } },
    )
}

/** Puts another key in place of the one [map] uses, as every map of its provider does. */
@Composable
internal fun MapKeyDialog(graph: AppGraph, map: MapSource, onDismiss: () -> Unit) {
    var key by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val typed = key.trim()
    val wrong = map.provider == MapTiler.ID && typed.isNotEmpty() && !MapTiler.isKey(typed)
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.map_key_change)) },
        text = {
            KeyField(
                key, onChange = { key = it; failed = false }, label = map.name, had = false,
                wrong = if (failed) stringResource(R.string.map_source_not_kept) else if (wrong) stringResource(R.string.maptiler_key_wrong) else null,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    // The other keys of an address with several stay.
                    graph.ownMaps.offer(map.keyName, listOf(typed) + graph.ownMaps.keysOf(map.keyName).drop(1))
                    if (runCatching { graph.ownMaps.keep(map.keyName) }.isSuccess) {
                        onDismiss()
                    } else {
                        graph.ownMaps.withdraw(map.keyName)
                        failed = true
                    }
                },
                enabled = typed.isNotEmpty() && !wrong,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * MapTiler's logo, which its free accounts have to show on the map with a link to
 * its site: drawn by the web view from MapTiler's own address, as its guide has
 * it, so it is never ours to redraw. With no connection its name stands there.
 */
@SuppressLint("SetJavaScriptEnabled") // it stays off; lint takes any setting of it for turning it on
@Composable
internal fun MapTilerLogo(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.javaScriptEnabled = false
                settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        openPage(context, MapTiler.SITE)
                        return true
                    }
                }
                loadDataWithBaseURL(null, LOGO, "text/html", "utf-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}

/** Opens [page] in the browser; nothing without one. */
internal fun openPage(context: Context, page: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
}

private const val LOGO = """<html><body style="margin:0;overflow:hidden;font:12px sans-serif"><a href="${MapTiler.SITE}" style="color:#fff;text-shadow:0 0 3px #000">""" +
    """<img src="https://api.maptiler.com/resources/logo.svg" alt="MapTiler" style="height:100vh;display:block"></a></body></html>"""
