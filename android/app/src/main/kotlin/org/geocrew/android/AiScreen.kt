package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Rule
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Risk
import org.geocrew.core.ai.QuickButton
import org.geocrew.core.ai.Step
import org.geocrew.core.ai.Turn
import org.geocrew.core.files.manual.Help

/** Where the user is, as the model is told: the map, and the feature [selected] on it by its layer and fid; nothing of what is in it (ADR 0028). */
internal fun whereTold(selected: Pair<String, Long>?): String =
    "On the screen: the map." + (selected?.let { (layer, fid) -> "\nSelected: the feature with fid $fid of layer \"$layer\". \"This\", \"here\" or \"it\" means that one." } ?: "\nNo feature is selected.")

/**
 * The AI assistant (ADR 0011), a conversation about the open project: the user says what to do or asks; the model picks
 * actions of the registry; a card lists them, and nothing runs before the user's yes. They then run as the AI's (ADR
 * 0010), and what is said of them is made from what they did, not written by the model. [where] is told the model.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiScreen(graph: AppGraph, where: String, onFeature: (layer: String, fid: Long) -> Unit, onTable: (layer: String, fids: Set<Long>) -> Unit, onDismiss: () -> Unit) {
    val talk = graph.assistant
    val settings = graph.ai
    val failures = failures()
    var clearing by rememberSaveable { mutableStateOf(false) }
    var ruling by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { talk.show() }
    ReadsAloud(graph, talk)
    // What a button pressed on the map says is asked once the page has its conversation.
    LaunchedEffect(talk.toSay) {
        val words = talk.toSay ?: return@LaunchedEffect
        talk.show()
        talk.toSay = null
        talk.ask(where, words)
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.map_ai)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = {
                        if (talk.turns.isNotEmpty()) IconButton(onClick = { clearing = true }) { Icon(Icons.Rounded.DeleteSweep, stringResource(R.string.ai_clear)) }
                        IconButton(onClick = { ruling = true }) { Icon(Icons.AutoMirrored.Rounded.Rule, stringResource(R.string.rules)) }
                        HelpButton(Help.ASSISTANT)
                    },
                )
            },
            bottomBar = {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) { Asking(graph, talk, settings, where) }
                }
            },
        ) { padding ->
            // Not too wide to read across, in landscape.
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                    // Shown the whole time the leader keeps what is said here (ADR 0011), however far the user scrolls.
                    talk.team?.logDays?.let { Text(pluralStringResource(R.plurals.ai_logged, it, it), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    Said(talk, where, onFeature, onTable, onRun = { talk.run(failures::of) }, onButton = graph.settings::putButton)
                }
            }
        }
        talk.notice?.let { to -> WordsGoDialog(talk, to, where) }
        talk.recordNow?.let { days ->
            AppDialog(
                onDismissRequest = { talk.recordNow = null },
                icon = { Icon(Icons.Rounded.AutoAwesome, null) },
                title = { Text(stringResource(R.string.map_ai)) },
                text = { Text(stringResource(R.string.ai_logged_now) + "\n\n" + pluralStringResource(R.plurals.ai_logged, days, days)) },
                confirmButton = { TextButton(onClick = { talk.recordNow = null }) { Text(stringResource(R.string.ok)) } },
            )
        }
        if (clearing) {
            AppDialog(
                onDismissRequest = { clearing = false },
                title = { Text(stringResource(R.string.ai_clear_title)) },
                text = { Text(stringResource(R.string.ai_clear_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        clearing = false
                        talk.clear()
                    }) { Text(stringResource(R.string.ai_clear)) }
                },
                dismissButton = { TextButton(onClick = { clearing = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        if (settings.asking) AiModelsDialog(settings)
        if (ruling) RulesDialog(graph) { ruling = false }
    }
}

// What came of the last thing said is read out, as much of it as the user wants; not what was there when the page opened.
@Composable
private fun ReadsAloud(graph: AppGraph, talk: Assistant) {
    val context = LocalContext.current
    val aloud = graph.speech.aloud
    val mouth = remember { Mouth(context) }
    DisposableEffect(mouth) { onDispose { mouth.close() } }
    val t = talk.turns.lastOrNull()
    var before by remember { mutableStateOf(t?.at to t?.state) }
    val asks = stringResource(R.string.ai_will_do)
    val done = stringResource(R.string.ai_done)
    val steps = t?.steps.orEmpty().map { stepName(it) }
    val changed = if (t != null && t.alone) t.steps.mapIndexed { i, s -> aloneText(s, t.back.getOrNull(t.steps.lastIndex - i)) } else emptyList()
    val counts = t?.answers.orEmpty().mapNotNull { a -> (a.output["count"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.let { pluralStringResource(R.plurals.ai_answer_count, it, it) } }
    LaunchedEffect(t?.at, t?.state) {
        if (t == null || before == (t.at to t.state)) return@LaunchedEffect
        before = t.at to t.state
        if (aloud == Aloud.NOTHING || t.state == Turn.State.ASKING || t.state == Turn.State.RUNNING || t.state == Turn.State.DECLINED) return@LaunchedEffect mouth.hush()
        val short = when {
            t.failure != null -> listOf(t.failure!!)
            changed.isNotEmpty() -> changed
            t.state == Turn.State.WAITING -> listOf(asks) + steps
            steps.isNotEmpty() -> listOf(done) + steps
            else -> counts
        }
        val said = if (aloud == Aloud.ALL || short.isEmpty()) listOfNotNull(t.text) + short else short
        mouth.say(said.joinToString("。"), AppLanguage.speaking(context) != "en")
    }
}

// Where the words go, asked before the first go there.
@Composable
private fun WordsGoDialog(talk: Assistant, to: WordsGo, where: String) {
    AppDialog(
        onDismissRequest = { talk.notice = null },
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(R.string.map_ai)) },
        text = {
            val days = talk.team?.logDays?.takeIf { to.viaTeam }
            Text(stringResource(if (to.viaTeam) R.string.ai_notice_team else R.string.ai_notice, to.host) + (days?.let { "\n\n" + pluralStringResource(R.plurals.ai_logged, it, it) } ?: ""))
        },
        confirmButton = { TextButton(onClick = { talk.agree(where) }) { Text(stringResource(R.string.ai_agree)) } },
        dismissButton = { TextButton(onClick = { talk.notice = null }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** All that was said, the latest at the bottom, which the page follows while a reply is written unless the user scrolled up. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Said(talk: Assistant, where: String, onFeature: (layer: String, fid: Long) -> Unit, onTable: (layer: String, fids: Set<Long>) -> Unit, onRun: () -> Unit, onButton: (QuickButton) -> Unit) {
    val turns = talk.turns
    if (turns.isEmpty()) {
        Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.ai_for_example), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (e in stringArrayResource(R.array.ai_examples)) SuggestionChip(onClick = { talk.draft = e }, label = { Text(e) })
            }
        }
        return
    }
    val list = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { scrolling -> if (!scrolling) follow = !list.canScrollForward } }
    LaunchedEffect(turns.size) { follow = true }
    LaunchedEffect(turns, talk.writing) { if (follow) list.scrollToItem(turns.lastIndex, Int.MAX_VALUE / 2) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        itemsIndexed(turns, key = { i, t -> "$i ${t.at}" }) { i, t ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(Modifier.align(Alignment.End).padding(start = 48.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(t.said, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                }
                Reply(t, last = i == turns.lastIndex, talk, where, onFeature, onTable, onRun, onButton)
            }
        }
    }
}

// What came of one thing the user said.
@Composable
private fun Reply(t: Turn, last: Boolean, talk: Assistant, where: String, onFeature: (layer: String, fid: Long) -> Unit, onTable: (layer: String, fids: Set<Long>) -> Unit, onRun: () -> Unit, onButton: (QuickButton) -> Unit) {
    val words = if (t.state == Turn.State.ASKING) talk.writing else t.text
    if (!words.isNullOrBlank()) SelectionContainer { Text(words) }
    if (t.state == Turn.State.ASKING) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(stringResource(if (words.isNullOrBlank()) R.string.ai_thinking else R.string.ai_writing), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    for (a in t.answers) if (a.action == PhoneReadings.ID) ReadingsCard(a) else AnswerCard(a, onFeature, onTable)
    if (t.steps.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(
                    if (t.undone) R.string.ai_alone_undone else if (t.alone && t.state == Turn.State.DONE && t.ran.all { it.done }) R.string.ai_alone_done else when (t.state) {
                        Turn.State.WAITING -> R.string.ai_will_do
                        Turn.State.RUNNING -> R.string.ai_doing
                        Turn.State.DECLINED -> R.string.ai_declined
                        Turn.State.FAILED -> R.string.ai_not_known_done
                        else -> if (t.ran.all { it.done } && t.ran.size == t.steps.size) R.string.ai_done else R.string.ai_done_part
                    },
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            t.steps.forEachIndexed { i, s ->
                val r = t.ran.getOrNull(i)
                val sign = if (t.state != Turn.State.DONE && r == null) "${i + 1}." else if (r == null) "–" else if (r.done) "✓" else "✗"
                Text("$sign ${stepName(s)}" + (r?.said?.let { "：$it" } ?: ""), color = if (r?.done == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (t.alone) Text(aloneText(s, t.back.getOrNull(t.steps.lastIndex - i)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) else StepValues(s)
            }
            if (last && t.alone && !t.undone && t.state == Turn.State.DONE && t.ran.any { it.done }) TextButton(onClick = { talk.undo() }, Modifier.align(Alignment.End)) { Text(stringResource(R.string.ai_alone_undo)) }
            if (t.state == Turn.State.WAITING && last && !t.alone) Row(Modifier.align(Alignment.End)) {
                TextButton(onClick = { talk.decline() }) { Text(stringResource(R.string.cancel)) }
                TextButton(onClick = onRun) { Text(stringResource(R.string.ai_run)) }
            }
        }
    }
    val why = t.failure ?: if (t.state == Turn.State.FAILED) stringResource(R.string.ai_interrupted) else null
    why?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (t.state == Turn.State.STOPPED) Text(stringResource(R.string.ai_stopped), color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (last && t.state == Turn.State.DONE) KeepAsButton(t, talk.project, talk.kept, onButton)
    // Steps that may have been half done are not asked for again at a press.
    if (last && (t.state == Turn.State.STOPPED || (t.state == Turn.State.FAILED && t.steps.isEmpty()))) TextButton(onClick = { talk.again(where) }) { Text(stringResource(R.string.ai_retry)) }
}

// The last thing said that came to something can go on the map as a button.
@Composable
private fun KeepAsButton(t: Turn, project: String?, again: Boolean, onButton: (QuickButton) -> Unit) {
    var making by rememberSaveable(t.at) { mutableStateOf(false) }
    var made by rememberSaveable(t.at) { mutableStateOf(false) }
    if (made) Text(stringResource(R.string.quick_made), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    else TextButton(onClick = { making = true }) { Text(stringResource(R.string.quick_keep)) }
    // Only steps that all went are worth doing again as they are; and not on a phone that is to keep nothing of the project.
    if (making) OwnButtonDialog(null, t.said, t.steps.takeIf { t.ran.size == it.size && t.ran.all { r -> r.done } && again && QuickButton.repeats(it) }.orEmpty(), project = project, onDismiss = { making = false }) { b ->
        making = false
        made = true
        onButton(b)
    }
}

/** What to say, and with which model and how hard it is to think; a reply on its way is stopped here too. */
@Composable
private fun Asking(graph: AppGraph, talk: Assistant, settings: AiSettings, where: String) {
    val own = settings.current
    val team = talk.team
    if (team != null) {
        Text(stringResource(R.string.ai_using_team, team.model), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (own == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ai_offline_only), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { settings.asking = true }) { Text(stringResource(R.string.ai_set_model)) }
        }
    } else {
        var picking by remember { mutableStateOf(false) }
        Box {
            AssistChip(
                onClick = { picking = true },
                label = { Text(own.model + (own.effort?.let { " · " + effortName(it) } ?: ""), maxLines = 1) },
                trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, stringResource(R.string.ai_pick_model)) },
            )
            DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                val tick: @Composable (Boolean) -> (@Composable () -> Unit)? = { on -> if (on) ({ Icon(Icons.Rounded.Check, stringResource(R.string.chosen)) }) else null }
                if (settings.models.size > 1) {
                    settings.models.forEachIndexed { i, m -> DropdownMenuItem(text = { Text(m.model) }, trailingIcon = tick(m === own), onClick = { settings.choose(i) }) }
                    HorizontalDivider()
                }
                Text(stringResource(R.string.ai_effort), Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                for (e in listOf(null) + own.efforts.map { it.name }) DropdownMenuItem(
                    text = { Text(if (e == null) stringResource(R.string.ai_effort_usual) else effortName(e)) }, trailingIcon = tick(own.effort == e),
                    onClick = {
                        picking = false
                        settings.think(e)
                    },
                )
                HorizontalDivider()
                DropdownMenuItem(text = { Text(stringResource(R.string.ai_model_title)) }, onClick = {
                    picking = false
                    settings.asking = true
                })
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(talk.draft, { talk.draft = it.take(MOST_SAID) }, Modifier.weight(1f), label = { Text(stringResource(R.string.ai_ask)) }, maxLines = 4)
        if (talk.turns.lastOrNull()?.state == Turn.State.ASKING) {
            FilledIconButton(onClick = { talk.stop() }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Stop, stringResource(R.string.ai_stop)) }
        } else {
            MicButton(graph) { heard -> talk.draft = listOf(talk.draft.trim(), heard).filter { it.isNotEmpty() }.joinToString(" ").take(MOST_SAID) }
            FilledIconButton(onClick = { talk.ask(where) }, Modifier.size(48.dp), enabled = talk.draft.isNotBlank() && !talk.busy) { Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.ai_send)) }
        }
    }
}

// The most one can say at a time.
private const val MOST_SAID = 1_000

// A step's values as a line for the card: the step's label says what they are. Long ones are cut to [most] letters, and end in … then.
internal fun paramsText(params: JsonObject, most: Int = Int.MAX_VALUE): String = params.values.joinToString(" · ") { v ->
    ((v as? JsonPrimitive)?.contentOrNull ?: v.toString()).let { if (it.length > most) it.take(most) + "…" else it }
}

/** A step's values on a card that asks for a yes: all of them where they go out, are deleted or are many, as the yes is to all; else the long ones cut, and whole at a tap. */
@Composable
internal fun StepValues(s: Step) {
    val all = ruleStepText(s.action, s.params) ?: paramsText(s.params)
    val short = ruleStepText(s.action, s.params) ?: paramsText(s.params, 40)
    var whole by rememberSaveable(all) { mutableStateOf(s.risk == Risk.SEND || s.risk == Risk.DELETE || s.risk == Risk.BULK) }
    if (all.isEmpty()) return
    Text(if (whole) all else short, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (!whole && short != all) TextButton(onClick = { whole = true }) { Text(stringResource(R.string.ai_step_whole)) }
}
