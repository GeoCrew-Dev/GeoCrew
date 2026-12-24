package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddTask
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.Goals
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.WayTo
import org.geocrew.storage.Workspace

/** The time now, once a minute: what tells a task late. */
@Composable
internal fun rememberMinute(): Instant {
    val now by produceState(Instant.now()) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000)
            value = Instant.now()
        }
    }
    return now
}

/** The way to task [t] of [project] from [from] (longitude and latitude, when known); null for one without a place. */
internal fun wayToTask(project: String, t: JsonObject, from: Shapes.Xy?): Guide? =
    Goals.of(t["geometry"] as? JsonObject, from)?.let { Guide(project, taskName(t, 30), it.x, it.y) }

/**
 * The tasks of the team project's members (protocol v1 14): those the user
 * has to do first, then what others are on, then what is over. Each shows
 * everything about it. [onGive] leads to the map, to pick where the next one
 * is; [onWay] and [onShow] to its place.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(graph: AppGraph, project: String, onBack: () -> Unit, onGive: () -> Unit, onWay: (Guide) -> Unit, onShow: (Zoom) -> Unit) {
    val context = LocalContext.current
    val desk = rememberTaskDesk(graph)
    val phone by rememberPhonePosition(remember { mayLocate(context) })
    val here = phone?.let { Shapes.Xy(it.longitude, it.latitude) }
    val now = rememberMinute()

    LaunchedEffect(project) {
        val opened = graph.open(project)
        val id = ((graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject)?.text("id")
        if (opened !is Outcome.Done || id == null) return@LaunchedEffect
        desk.load(cached = true)
        desk.catchUp()
        graph.followTeam(id) { m ->
            when (m.text("type")) {
                "hello" -> withContext(Dispatchers.Main) { desk.catchUp(quiet = true) }
                "tasks_changed" -> withContext(Dispatchers.Main) { desk.load(quiet = true) }
                "access_changed" -> withContext(Dispatchers.Main) { desk.load(again = true, quiet = true) }
            }
        }
    }
    // Seen here, they are no news on the map any more; whoever gave them learns that they were seen.
    LaunchedEffect(desk.list) {
        if (desk.news.isNotEmpty()) desk.told()
        desk.tasks.forEach(desk::seen)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.task_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (desk.busy) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 3.dp)
                    HelpButton(Help.TASKS)
                },
            )
        },
        floatingActionButton = {
            if (desk.canAssign) {
                ExtendedFloatingActionButton(onClick = onGive) {
                    Icon(Icons.Rounded.AddTask, null, Modifier.padding(end = 8.dp))
                    Text(stringResource(R.string.task_give))
                }
            }
        },
    ) { padding ->
        val tasks = desk.tasks
        // Mine to do, a refused report of mine among them; what others are on; and what is over.
        val mine = tasks.filter { t -> t.text("cancelled") != "true" && taskMine(t).let { it != null && (it.text("step") != "done" || it.text("failed") != null) } }
        val (over, others) = (tasks - mine.toSet()).partition { it.text("closed") == "true" || it.text("gone") == "true" }
        val sections = listOf(R.string.task_for_me to mine, R.string.task_under_way to others, R.string.task_over to over)
        if (tasks.isEmpty() && desk.list != null) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.task_none), style = MaterialTheme.typography.titleMedium)
                    if (desk.canAssign) Text(stringResource(R.string.task_none_give), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    if (desk.offline) Text(stringResource(R.string.task_offline), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
            }
            return@Scaffold
        }
        // Room under the last card for the button over it.
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (desk.offline) item(key = "offline") { Text(stringResource(R.string.task_offline), color = MaterialTheme.colorScheme.error) }
            for ((title, listed) in sections) {
                if (listed.isEmpty()) continue
                item(key = title) { Text(stringResource(title) + " (${listed.size})", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp)) }
                items(listed, key = { it.text("id").orEmpty() }) { t ->
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Box(Modifier.padding(16.dp)) {
                            TaskCardContent(
                                t, desk,
                                TaskWays(
                                    onGo = {
                                        if (taskMine(it)?.text("step") in setOf("sent", "seen")) desk.report(it, "doing")
                                        wayToTask(project, it, here)?.let(onWay)
                                    },
                                    onShow = { (it["geometry"] as? JsonObject)?.let(Shapes::box)?.let { b -> onShow(Zoom("", bounds = listOf(b.minX, b.minY, b.maxX, b.maxY))) } },
                                ),
                                away = { metresTo(project, it, here) },
                                now = now,
                            )
                        }
                    }
                }
            }
        }
    }
    TaskDialogs(desk, handOut = !graph.isOnline(project))
}

/** How far task [t] is from [from], in metres: to the nearest of a line or an area. */
internal fun metresTo(project: String, t: JsonObject, from: Shapes.Xy?): Double? {
    from ?: return null
    val to = wayToTask(project, t, from) ?: return null
    return WayTo.of(from, Shapes.Xy(to.longitude, to.latitude), null).metres
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
