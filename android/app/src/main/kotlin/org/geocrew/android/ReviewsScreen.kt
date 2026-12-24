package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Workspace

/**
 * The team's reviews (protocol v1 15): what was returned to the user, with
 * what is missing, then to others, then, for those who may review, what is
 * still to be looked at, by layer. [onFeature] opens one on the map, where
 * its form passes or returns it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewsScreen(graph: AppGraph, project: String, onBack: () -> Unit, onFeature: (layer: String, fid: Long) -> Unit) {
    val desk = rememberReviewDesk(graph)
    val scope = rememberCoroutineScope()
    LaunchedEffect(project) {
        desk.pendingToo = true
        val opened = graph.open(project)
        val id = ((graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject)?.text("id")
        if (opened !is Outcome.Done || id == null) return@LaunchedEffect
        desk.load(cached = true, quiet = true)
        desk.load()
        graph.followTeam(id) { m ->
            when (m.text("type")) {
                "hello", "reviews_changed" -> withContext(Dispatchers.Main) { desk.load(quiet = true) }
                "access_changed" -> withContext(Dispatchers.Main) { desk.load(again = true, quiet = true) }
            }
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.review_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (desk.busy) {
                        CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 3.dp)
                    } else {
                        // What changed on the server comes by itself; a row it is about comes with a sync.
                        IconButton(onClick = { scope.launch { graph.sync(); desk.load() } }) { Icon(Icons.Rounded.Refresh, stringResource(R.string.team_sync_now)) }
                    }
                },
            )
        },
    ) { padding ->
        val list = desk.list ?: return@Scaffold
        val layers = list.objects("layers")
        val (mine, others) = list.objects("features").partition { it.text("mine") == "true" }
        val todo = if (list.text("can_review") == "true") desk.pending.groupBy { it.text("layer").orEmpty() } else emptyMap()
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (list.text("offline") == "true") item(key = "offline") { Text(stringResource(R.string.review_offline), color = MaterialTheme.colorScheme.error) }
            desk.failure?.let { item(key = "failure") { Text(it, color = MaterialTheme.colorScheme.error) } }
            if (layers.isEmpty() || mine.isEmpty() && others.isEmpty() && todo.isEmpty()) {
                item(key = "none") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(if (layers.isEmpty()) R.string.review_none else R.string.review_clear), style = MaterialTheme.typography.titleMedium)
                            if (layers.isEmpty() && list.text("can_set") == "true") Text(stringResource(R.string.review_none_leader), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            section("mine", mine, mine.size, onFeature) { stringResource(R.string.review_for_me) }
            section("others", others, others.size, onFeature) { stringResource(R.string.review_others) }
            for (l in layers) {
                val name = l.text("layer").orEmpty()
                section("todo-$name", todo[name].orEmpty(), l.text("pending")?.toIntOrNull() ?: 0, onFeature) { stringResource(R.string.review_pending, name) }
            }
        }
    }
}

// The features [listed], of [all] there are, under their title; nothing when there are none.
private fun LazyListScope.section(key: String, listed: List<JsonObject>, all: Int, onFeature: (String, Long) -> Unit, title: @Composable () -> String) {
    if (listed.isEmpty()) return
    item(key = key) { Text(title() + " ($all)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp)) }
    items(listed, key = { key + "/" + it.text("layer") + "/" + it.text("fid") }) { f -> ReviewCard(f) { f.text("fid")?.toLongOrNull()?.let { onFeature(f.text("layer").orEmpty(), it) } } }
    if (all > listed.size) item(key = "$key-more") { Text(stringResource(R.string.review_more, all - listed.size), color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun ReviewCard(f: JsonObject, onClick: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Without a name, its layer and number.
            Text(f.text("name") ?: "${f.text("layer")} ${f.text("fid")}", style = MaterialTheme.typography.titleSmall)
            val note = f.text("note").orEmpty()
            if (note.isNotEmpty()) Text(if (f.text("before") == "returned") stringResource(R.string.review_before, note) else note)
            val about = listOfNotNull(
                f.text("layer"),
                f.text("collector")?.let { stringResource(R.string.review_collected, it) },
                if (f.text("at") != null) reviewWho(f) else null,
            )
            Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
