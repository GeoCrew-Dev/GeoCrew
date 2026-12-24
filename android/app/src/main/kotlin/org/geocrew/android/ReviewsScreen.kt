package org.geocrew.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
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
    // The features picked to be reviewed together, by layer and number; null while none are being picked.
    var picked by remember { mutableStateOf<Set<Pair<String, Long>>?>(null) }
    // What came of marking several is said at the end: until then the picking stays.
    BackHandler(enabled = picked != null) { if (!desk.busy) picked = null }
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
                    if (picked != null) {
                        IconButton(onClick = { picked = null }, enabled = !desk.busy) { Icon(Icons.Rounded.Close, stringResource(R.string.cancel)) }
                    } else if (desk.busy) {
                        CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 3.dp)
                    } else {
                        // What changed on the server comes by itself; a row it is about comes with a sync.
                        IconButton(onClick = { scope.launch { graph.sync(); desk.load() } }) { Icon(Icons.Rounded.Refresh, stringResource(R.string.team_sync_now)) }
                    }
                    if (picked == null) HelpButton(Help.REVIEWS)
                },
            )
        },
        bottomBar = {
            // Those reviewed meanwhile by someone else are picked no more.
            val here = desk.pending.map(::placeIn).toSet()
            picked?.let { p -> SeveralBar(desk, p intersect here) { left -> picked = left } }
        },
    ) { padding ->
        val list = desk.list ?: return@Scaffold
        val layers = list.objects("layers")
        val (mine, others) = list.objects("features").partition { it.text("mine") == "true" }
        val todo = if (list.text("can_review") == "true") desk.pending.groupBy { it.text("layer").orEmpty() } else emptyMap()
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (list.text("offline") == "true") item(key = "offline") { Text(stringResource(R.string.review_offline), color = MaterialTheme.colorScheme.error) }
            desk.failure?.let { item(key = "failure") { Text(it, color = MaterialTheme.colorScheme.error) } }
            val picking = picked
            // One after the other is how to look at them; many of a kind are passed at once.
            if (picking == null && todo.values.sumOf { it.size } > 1) item(key = "several") { OutlinedButton(onClick = { picked = emptySet() }) { Text(stringResource(R.string.review_several)) } }
            if (picking != null) {
                for ((layer, features) in todo) {
                    val all = layers.firstOrNull { it.text("layer") == layer }?.text("pending")?.toIntOrNull() ?: 0
                    pickable(layer, features, maxOf(all, features.size), picking) { picked = it }
                }
                return@LazyColumn
            }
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

internal fun placeIn(f: JsonObject): Pair<String, Long> = f.text("layer").orEmpty() to (f.text("fid")?.toLongOrNull() ?: -1)

// The features [features] of [layer], of [waiting] still to be reviewed, to pick from: one with a change that has not gone cannot be.
private fun LazyListScope.pickable(layer: String, features: List<JsonObject>, waiting: Int, picked: Set<Pair<String, Long>>, onPicked: (Set<Pair<String, Long>>) -> Unit) {
    val can = features.filter { it.text("unsent") != "true" }.map(::placeIn).toSet()
    val all = can.isNotEmpty() && picked.containsAll(can)
    item(key = "pick-$layer") {
        Row(Modifier.fillMaxWidth().toggleable(all, enabled = can.isNotEmpty(), role = Role.Checkbox) { onPicked(if (it) picked + can else picked - can) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(all, onCheckedChange = null, enabled = can.isNotEmpty())
            Text(stringResource(R.string.review_pending, layer) + " ($waiting)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 12.dp))
        }
    }
    // Said beside what picks them all: the box is for those listed here only.
    if (waiting > features.size) item(key = "pick-$layer-more") { Text(stringResource(R.string.review_listed, features.size, waiting - features.size), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp)) }
    items(features, key = { "pick/" + it.text("layer") + "/" + it.text("fid") }) { f ->
        val it = placeIn(f)
        ReviewCard(f, picked = it in picked) { if (it in can) onPicked(if (it in picked) picked - it else picked + it) }
    }
}

// What to do with the features [picked]: passing asks once more, returning why. [onLeft] gets those still to look at; null when all are done.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeveralBar(desk: ReviewDesk, picked: Set<Pair<String, Long>>, onLeft: (Set<Pair<String, Long>>?) -> Unit) {
    var asking by remember { mutableStateOf<String?>(null) }
    var why by rememberSaveable { mutableStateOf("") }
    var done by remember { mutableStateOf<Pair<String, ReviewDesk.Several>?>(null) }
    fun send(state: String) {
        asking = null
        desk.markSeveral(state, if (state == "returned") why else "", picked) {
            if (it.left.isEmpty()) why = ""
            done = state to it
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        FlowRow(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(pluralStringResource(R.plurals.review_picked, picked.size, picked.size), modifier = Modifier.padding(end = 8.dp))
            if (desk.busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
            Button(enabled = picked.isNotEmpty() && !desk.busy, onClick = { asking = "passed" }) { Text(stringResource(R.string.review_pass)) }
            OutlinedButton(enabled = picked.isNotEmpty() && !desk.busy, onClick = { asking = "returned" }) { Text(stringResource(R.string.review_return)) }
        }
    }
    if (asking == "passed") {
        AppDialog(
            onDismissRequest = { asking = null },
            title = { Text(pluralStringResource(R.plurals.review_pass_several, picked.size, picked.size)) },
            text = { Text(stringResource(R.string.review_pass_several_body)) },
            confirmButton = { TextButton(onClick = { send("passed") }) { Text(stringResource(R.string.review_pass)) } },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (asking == "returned") ReturnDialog(why, { why = it }, busy = desk.busy, failure = null, onDismiss = { asking = null }) { send("returned") }
    done?.let { (state, came) ->
        val marked = pluralStringResource(if (state == "passed") R.plurals.review_passed_several else R.plurals.review_returned_several, came.marked, came.marked)
        val not = came.refused.map { (why, n) -> pluralStringResource(R.plurals.review_not_marked, n, n, why) }
        MessageDialog((listOf(marked) + not).joinToString("\n")) {
            done = null
            // Those not marked stay picked, to look at one by one; with none left there is nothing to pick.
            onLeft(came.left.ifEmpty { null })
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
private fun ReviewCard(f: JsonObject, picked: Boolean? = null, onClick: () -> Unit) {
    val unsent = f.text("unsent") == "true"
    val taps = if (picked == null) Modifier.clickable(onClick = onClick) else Modifier.toggleable(picked, enabled = !unsent, role = Role.Checkbox) { onClick() }
    OutlinedCard(Modifier.fillMaxWidth().then(taps)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (picked != null) Checkbox(picked, onCheckedChange = null, enabled = !unsent, modifier = Modifier.padding(start = 16.dp))
            Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                if (picked != null && unsent) Text(stringResource(R.string.review_unsent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
