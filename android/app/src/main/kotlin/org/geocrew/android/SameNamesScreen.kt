package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.SyncActions

/** The points of [project] that two members gave the same name, name by name: each opens on the map, where whoever's it is can rename it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SameNamesScreen(graph: AppGraph, project: String, onBack: () -> Unit, onFeature: (layer: String, fid: Long) -> Unit) {
    var found by remember { mutableStateOf<JsonObject?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val texts = syncTexts()
    LaunchedEffect(project) {
        graph.open(project)
        val done = graph.invoke(SyncActions.SAME_NAMES)
        if (done is Outcome.Done) found = done.output.jsonObject else if (!overtaken(done)) failure = texts.of(done)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.same_names_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = { HelpButton(Help.SAME_NAMES) },
            )
        },
    ) { padding ->
        val names = found?.objects("names")
        if (names.isNullOrEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                when {
                    failure != null -> Text(failure.orEmpty(), color = MaterialTheme.colorScheme.error)
                    names == null -> CircularProgressIndicator()
                    else -> Text(stringResource(R.string.same_names_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "about") { Text(stringResource(R.string.same_names_about), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(names, key = { it.text("layer") + "/" + it.text("name") }) { n -> NameCard(n) { fid -> onFeature(n.text("layer").orEmpty(), fid) } }
            val more = (found?.text("count")?.toIntOrNull() ?: 0) - names.size
            if (more > 0) item(key = "more") { Text(stringResource(R.string.same_names_more, more), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

// One name, and the points that have it with whose they are.
@Composable
private fun NameCard(n: JsonObject, onFeature: (Long) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column {
            ListItem(
                headlineContent = { Text(n.text("name").orEmpty()) },
                supportingContent = { Text(n.text("layer").orEmpty()) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            )
            for (f in n.objects("features")) {
                val fid = f.text("fid")?.toLongOrNull() ?: continue
                val who = when {
                    f.text("mine") == "true" -> stringResource(R.string.same_names_mine)
                    f.text("left") == "true" -> stringResource(R.string.task_someone_left)
                    else -> f.text("collector")?.let { stringResource(R.string.same_names_of, it) } ?: stringResource(R.string.same_names_unknown)
                }
                Text(
                    who,
                    Modifier.fillMaxWidth().clickable { onFeature(fid) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
