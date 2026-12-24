package org.geocrew.android

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.serialization.json.putJsonArray
import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.SentimentSatisfied
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.ChatActions
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace

// The team's chat (ADR 0022): its channels and direct messages, and one conversation. Everything goes through the chat
// actions (ADR 0010); the realtime channel says when something new came.

/** The emoji a message can get as a reaction (protocol v1 11.3). */
private val REACTIONS = listOf("👍", "✅", "❓", "❤️")

/** Emoji to put in a message's text. */
private val EMOJI = listOf("👍", "👌", "🙏", "👋", "😀", "😂", "😅", "🤔", "😮", "😢", "❤️", "🔥", "✅", "❌", "❓", "⚠️", "📍", "🚗", "⛰️", "☔", "☀️", "🌧️", "🍚", "💧")

/** The id of the open project, for its realtime channel; null when it cannot open. */
private suspend fun openTeam(graph: AppGraph, project: String): String? {
    val opened = graph.open(project)
    if (opened !is Outcome.Done) return null
    return (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output?.jsonObject?.text("id")
}

@Composable
private fun chatFailures(): (Outcome) -> String {
    val sync = syncTexts()
    val tooLate = stringResource(R.string.chat_too_late)
    val nameTaken = stringResource(R.string.chat_name_taken)
    val empty = stringResource(R.string.chat_say_something)
    return { outcome ->
        when ((outcome as? Outcome.Failed)?.code) {
            "too_late" -> tooLate
            "name_taken" -> nameTaken
            ChatActions.EMPTY -> empty
            else -> sync.of(outcome)
        }
    }
}

/** A channel's name as shown: the lobby in the user's language. */
@Composable
private fun channelName(o: JsonObject): String =
    if (o.text("id") == "lobby") stringResource(R.string.chat_lobby) else o.text("name").orEmpty()

/**
 * The team's chat: the lobby, the channels and the direct messages, with how
 * many are unread. The leader makes channels; anyone starts a direct message
 * with a teammate.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatListScreen(graph: AppGraph, project: String, onBack: () -> Unit, onOpen: (channel: String, title: String) -> Unit) {
    var channels by remember { mutableStateOf<List<JsonObject>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var choosing by remember { mutableStateOf<List<JsonObject>?>(null) }
    var making by remember { mutableStateOf(false) }
    var menuOf by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<JsonObject?>(null) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    val scope = rememberCoroutineScope()
    val failed = chatFailures()
    val lobby = stringResource(R.string.chat_lobby)

    suspend fun load() {
        busy = true
        val done = graph.invoke(ChatActions.CHANNELS)
        busy = false
        if (done is Outcome.Done) channels = done.output.jsonArray.map { it.jsonObject } else failure = failed(done)
    }

    fun act(action: String, params: JsonObject, then: (JsonObject?) -> Unit = {}) = scope.launch {
        busy = true
        val done = graph.invoke(action, params)
        busy = false
        if (done is Outcome.Done) {
            then(done.output as? JsonObject)
            load()
        } else {
            failure = failed(done)
        }
    }

    LaunchedEffect(project) {
        val id = openTeam(graph, project) ?: return@LaunchedEffect run { failure = failed(Outcome.Failed(ChatActions.NO_PROJECT, "")) }
        load()
        graph.followTeam(id) { m ->
            when (m.text("type")) {
                "hello" -> {
                    graph.invoke(ChatActions.FLUSH)
                    withContext(Dispatchers.Main) { load() }
                }
                "message", "message_changed", "channels_changed", "access_changed" -> withContext(Dispatchers.Main) { load() }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.chat_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (busy) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(24.dp), strokeWidth = 3.dp)
                    IconButton(onClick = {
                        scope.launch {
                            val done = graph.invoke(SyncActions.MEMBERS)
                            if (done is Outcome.Done) {
                                choosing = done.output.jsonObject["members"]?.jsonArray.orEmpty().map { it.jsonObject }.filter { it.text("me") != "true" && it.text("direct") != "false" }
                            } else {
                                failure = failed(done)
                            }
                        }
                    }) { Icon(Icons.Rounded.PersonAdd, stringResource(R.string.chat_new_direct)) }
                    IconButton(onClick = { making = true }) { Icon(Icons.Rounded.AddComment, stringResource(R.string.chat_new_channel)) }
                    HelpButton(Help.CHAT)
                },
            )
        },
    ) { padding ->
        val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            items(channels.orEmpty(), key = { it.text("id").orEmpty() }) { ch ->
                val id = ch.text("id").orEmpty()
                val direct = ch.text("kind") == "dm"
                val name = if (id == "lobby") lobby else ch.text("name").orEmpty()
                val unread = ch.long("unread")
                val waiting = ch.long("waiting")
                Box {
                    ListItem(
                        headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = listOfNotNull(
                            stringResource(R.string.chat_leader_only).takeIf { ch.text("announce") == "true" },
                            pluralStringResource(R.plurals.chat_waiting, waiting.toInt(), waiting.toInt()).takeIf { waiting > 0 },
                        ).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { s -> { Text(s) } },
                        leadingContent = { Icon(if (direct) Icons.Rounded.Person else if (ch.text("announce") == "true") Icons.Rounded.Campaign else Icons.Rounded.Forum, null) },
                        trailingContent = if (unread > 0) ({ Badge { Text(if (unread > 99) "99+" else unread.toString()) } }) else null,
                        colors = clear,
                        modifier = Modifier.combinedClickable(
                            onClick = { onOpen(id, name) },
                            // Channels other than the lobby can be renamed or deleted, by those allowed.
                            onLongClick = { if (!direct && id != "lobby") menuOf = id },
                        ),
                    )
                    DropdownMenu(expanded = menuOf == id, onDismissRequest = { menuOf = null }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.chat_rename)) }, onClick = { menuOf = null; renaming = ch })
                        DropdownMenuItem(text = { Text(stringResource(R.string.chat_delete_channel)) }, onClick = { menuOf = null; deleting = ch })
                    }
                }
            }
        }
    }

    choosing?.let { members ->
        AppDialog(
            onDismissRequest = { choosing = null },
            confirmButton = { TextButton(onClick = { choosing = null }) { Text(stringResource(R.string.cancel)) } },
            title = { Text(stringResource(R.string.chat_new_direct)) },
            text = {
                Column {
                    // ADR 0022: the server keeps direct messages as it does the rest, and the screen says so.
                    Text(stringResource(R.string.chat_direct_not_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (members.isEmpty()) Text(stringResource(R.string.chat_no_one))
                    for (m in members) {
                        ListItem(
                            headlineContent = { Text(m.text("nickname").orEmpty()) },
                            leadingContent = { Icon(Icons.Rounded.Person, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                choosing = null
                                act(ChatActions.DIRECT, buildJsonObject { put("member", m.text("id").orEmpty()) }) { ch ->
                                    ch?.let { onOpen(it.text("id").orEmpty(), it.text("name").orEmpty()) }
                                }
                            },
                        )
                    }
                }
            },
        )
    }

    if (making || renaming != null) {
        val start = renaming?.text("name").orEmpty()
        var name by remember { mutableStateOf(start) }
        var leaderOnly by remember { mutableStateOf(false) }
        val done = { making = false; renaming = null }
        AppDialog(
            onDismissRequest = done,
            twoPane = true,
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && name.trim().length <= 32, onClick = {
                    val r = renaming
                    done()
                    if (r == null) {
                        act(ChatActions.CHANNEL_CREATE, buildJsonObject { put("name", name.trim()); put("announce", leaderOnly) })
                    } else {
                        act(ChatActions.CHANNEL_RENAME, buildJsonObject { put("channel", r.text("id").orEmpty()); put("name", name.trim()) })
                    }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = done) { Text(stringResource(R.string.cancel)) } },
            title = { Text(stringResource(if (renaming == null) R.string.chat_new_channel else R.string.chat_rename)) },
            text = {
                Column {
                    OutlinedTextField(name, { name = it.take(32) }, label = { Text(stringResource(R.string.chat_channel_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (renaming == null) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { leaderOnly = !leaderOnly }) {
                            Checkbox(leaderOnly, { leaderOnly = it })
                            Text(stringResource(R.string.chat_leader_only))
                        }
                    }
                }
            },
        )
    }

    deleting?.let { ch ->
        AppDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    act(ChatActions.CHANNEL_DELETE, buildJsonObject { put("channel", ch.text("id").orEmpty()) })
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
            title = { Text(stringResource(R.string.chat_delete_channel_title, ch.text("name").orEmpty())) },
            text = { Text(stringResource(R.string.chat_delete_channel_text)) },
        )
    }

    failure?.let { FailureDialog(it) { failure = null } }
}

@Composable
internal fun FailureDialog(text: String, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
        text = { Text(text) },
    )
}

/**
 * One channel or direct message: its messages, newest at the bottom, and a
 * box to write in. A message gets reactions, a reply, a copy; one's own can
 * be changed in its first five minutes, or deleted. A place in a message
 * opens on the map. Without signal a message waits, marked, and goes later.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ConversationScreen(
    graph: AppGraph, project: String, channel: String, title: String, onBack: () -> Unit,
    onPlace: (lon: Double, lat: Double) -> Unit, onFeature: (layer: String, fid: Long) -> Unit, onCalls: () -> Unit,
) {
    val messages = remember { mutableStateListOf<JsonObject>() }
    var more by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<JsonObject?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    // What is being written, with where the cursor is, so it can be put after an @name picked from the list.
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val typing = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var mentioned by remember { mutableIntStateOf(0) }
    var replyTo by remember { mutableStateOf<JsonObject?>(null) }
    var editing by remember { mutableStateOf<JsonObject?>(null) }
    var menuOf by remember { mutableStateOf<String?>(null) }
    var emoji by remember { mutableStateOf(false) }
    var me by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val failed = chatFailures()
    val list = rememberLazyListState()
    val locate = mayLocate(context)
    val phone by rememberPhonePosition(locate)
    var attaching by remember { mutableStateOf(false) }
    // Teammates picked to @-mention, by nickname, while the message is written; the list to pick from, when open.
    var picked by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var mentioning by remember { mutableStateOf<List<JsonObject>?>(null) }
    var recordingSince by remember { mutableStateOf<Long?>(null) }
    var recordedMs by remember { mutableLongStateOf(0L) }
    var viewing by remember { mutableStateOf<JsonObject?>(null) }
    val recorder = remember { VoiceRecorder(context) }
    val player = remember { VoicePlayer() }
    DisposableEffect(Unit) { onDispose { recorder.cancel(); player.stop() } }
    val micFailed = stringResource(R.string.chat_mic_failed)
    val tooShort = stringResource(R.string.chat_too_short)
    val voiceName = stringResource(R.string.chat_voice_name)
    val stayInApp = stringResource(R.string.chat_stays_in_app)
    val openText = stringResource(R.string.attachment_open_with)
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { graph.settings.markMicAsked() }
    LaunchedEffect(recordingSince) {
        val since = recordingSince ?: return@LaunchedEffect
        while (true) {
            recordedMs = SystemClock.elapsedRealtime() - since
            delay(200)
        }
    }

    // The newest page, as the server and this phone have it; read up to its last message. With [waiting], what was
    // shown stays, and only the ones still on this phone are read again: the server is not asked.
    suspend fun load(waiting: Boolean = false) {
        val done = graph.invoke(ChatActions.MESSAGES, buildJsonObject { put("channel", channel); if (waiting) put("waiting", true) })
        if (done !is Outcome.Done) {
            failure = failed(done)
            return
        }
        val o = done.output.jsonObject
        val got = o["messages"]?.jsonArray.orEmpty().map { it.jsonObject }
        // No signal: what was shown stays, the waiting ones after it.
        val kept = if (waiting || o.text("offline") == "true") messages.filter { it.text("pending") == null } else emptyList()
        // One the server has while its answer is still on the way is shown as sent already: not listed again as waiting.
        val shown = kept.mapNotNull { it.text("id") }.toSet()
        messages.clear()
        messages.addAll(kept + got.filter { it.text("id") !in shown })
        if (waiting) {
            if (messages.isNotEmpty()) list.scrollToItem(messages.size - 1)
            return
        }
        if (o.text("offline") == "true") return
        more = o.text("more") == "true"
        me = o.text("me")
        if (messages.isNotEmpty()) list.scrollToItem(messages.size - 1)
        messages.lastOrNull { it.text("pending") == null }?.long("seq")?.takeIf { it > 0 }?.let { seq ->
            graph.invoke(ChatActions.READ, buildJsonObject { put("channel", channel); put("seq", seq) })
        }
        info = (graph.invoke(ChatActions.CHANNELS) as? Outcome.Done)?.output?.jsonArray?.map { it.jsonObject }?.firstOrNull { it.text("id") == channel }
    }

    // Older messages, put above.
    fun earlier() = scope.launch {
        val first = messages.firstOrNull { it.text("pending") == null }?.long("seq") ?: return@launch
        val done = graph.invoke(ChatActions.MESSAGES, buildJsonObject { put("channel", channel); put("before", first) })
        if (done is Outcome.Done) {
            val o = done.output.jsonObject
            messages.addAll(0, o["messages"]?.jsonArray.orEmpty().map { it.jsonObject })
            more = o.text("more") == "true"
        }
    }

    fun act(action: String, params: JsonObject) = scope.launch {
        val done = graph.invoke(action, params)
        if (done is Outcome.Done) load() else failure = failed(done)
    }

    // Sends a message. In a weak signal it is on its way for half a minute: one not gone within a moment is shown
    // as waiting, or the words just written would seem lost.
    suspend fun post(params: JsonObject): Outcome = coroutineScope {
        val sending = async { graph.invoke(ChatActions.SEND, params) }
        if (withTimeoutOrNull(SENT_SOON_MS) { sending.join() } == null) load(waiting = true)
        // Put behind others on their way, or refused after all: the waiting ones as they now are.
        sending.await().also { if (it !is Outcome.Done || it.output.jsonObject.text("queued") == "true") load(waiting = true) }
    }

    fun send(extra: JsonObject = JsonObject(emptyMap())) = scope.launch {
        val edit = editing
        val typed = field.text
        if (edit != null) {
            editing = null
            field = TextFieldValue("")
            val done = graph.invoke(ChatActions.EDIT, buildJsonObject { put("channel", channel); put("message", edit.text("id").orEmpty()); put("text", typed.trim()) })
            if (done is Outcome.Done) load() else {
                // Refused (too late, no signal): give the words back rather than lose them, unless something new was typed.
                if (field.text.isEmpty()) { field = typedToEnd(typed); editing = edit }
                failure = failed(done)
            }
            return@launch
        }
        val to = replyTo
        val chosen = picked
        val mentions = mentionsIn(typed, chosen)
        val params = buildJsonObject {
            put("channel", channel)
            if (typed.isNotBlank()) put("text", typed.trim())
            if (mentions.isNotEmpty()) putJsonArray("mentions") { mentions.forEach { add(JsonPrimitive(it)) } }
            to?.text("id")?.let { put("reply_to", it) }
            for ((k, v) in extra) put(k, v)
        }
        field = TextFieldValue("")
        picked = emptyMap()
        replyTo = null
        val done = post(params)
        if (done is Outcome.Done) load() else {
            // No signal queues the message (Done); a refusal from the server lands here, so put the words back.
            if (field.text.isEmpty() && replyTo == null) { field = typedToEnd(typed); replyTo = to; picked = chosen }
            failure = failed(done)
        }
    }

    // A file of this phone's to send, as a path, a photo or video with a small picture of it; the chat keeps its own
    // copies by hash, so these go after.
    fun sendFile(file: File, type: String, name: String, durationMs: Long? = null) = scope.launch {
        val thumb = withContext(Dispatchers.IO) { thumbnailOf(file, type) }
        val done = post(buildJsonObject {
            put("channel", channel)
            putJsonArray("files") {
                add(buildJsonObject {
                    put("path", file.path)
                    put("type", type)
                    put("name", name)
                    thumb?.let { put("thumb_path", it.path) }
                    durationMs?.let { put("duration_ms", it) }
                })
            }
        })
        withContext(Dispatchers.IO) {
            thumb?.delete()
            file.delete()
            // A picked file's own folder goes with it.
            file.parentFile?.takeIf { it.parentFile?.name == "outgoing" }?.delete()
        }
        if (done is Outcome.Done) load() else failure = failed(done)
    }

    // What another app gave, copied in first.
    fun sendPicked(uri: Uri?) {
        uri ?: return
        scope.launch {
            val picked = withContext(Dispatchers.IO) { copyIn(context, uri) }
            if (picked == null) failure = failed(Outcome.Failed("", "")) else sendFile(picked.first, picked.second, picked.first.name)
        }
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { sendPicked(it) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { sendPicked(it) }

    // Where a message's file [sha] is on the phone, fetched the first time; null when it cannot be had now.
    suspend fun pathOf(sha: String): String? =
        (graph.invoke(ChatActions.FILE, buildJsonObject { put("sha256", sha) }) as? Outcome.Done)?.output?.jsonObject?.text("path")

    // A file of a message: fetched once, then played, shown, or opened in another app.
    fun openFile(f: JsonObject) {
        scope.launch {
            val done = graph.invoke(ChatActions.FILE, buildJsonObject { put("sha256", f.text("sha256").orEmpty()) })
            if (done !is Outcome.Done) {
                failure = failed(done)
                return@launch
            }
            val path = done.output.jsonObject.text("path").orEmpty()
            val type = f.text("type").orEmpty()
            when {
                f["duration_ms"] != null -> player.toggle(f.text("sha256").orEmpty(), path)
                type.startsWith("image/") -> viewing = buildJsonObject { put("path", path); put("name", f.text("name").orEmpty()) }
                // A team's online project keeps its files in the app (ADR 0018).
                graph.isOnline(project) -> failure = stayInApp
                else -> withContext(Dispatchers.IO) { handOut(context, File(path), f.text("name").orEmpty()) }?.let { openWith(context, it, openText) }
            }
        }
    }

    LaunchedEffect(project, channel) {
        val id = openTeam(graph, project) ?: return@LaunchedEffect run { failure = failed(Outcome.Failed(ChatActions.NO_PROJECT, "")) }
        load()
        graph.followTeam(id) { m ->
            when (m.text("type")) {
                "hello" -> {
                    graph.invoke(ChatActions.FLUSH)
                    withContext(Dispatchers.Main) { load() }
                }
                "message", "message_changed" -> if (m.text("channel") == channel) withContext(Dispatchers.Main) { load() }
                "access_changed", "channels_changed" -> withContext(Dispatchers.Main) { load() }
            }
        }
    }

    val canSend = info?.text("can_send") != "false"
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(if (channel == "lobby") stringResource(R.string.chat_lobby) else title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                // In the lobby (ADR 0022), in the bar: those who may not write there may call for help all the same.
                actions = {
                    if (channel == "lobby") IconButton(onClick = onCalls) { Icon(Icons.Rounded.Sos, stringResource(R.string.call_title), tint = MaterialTheme.colorScheme.error) }
                    HelpButton(Help.CONVERSATION)
                },
            )
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding().imePadding()) {
                HorizontalDivider()
                if (!canSend) {
                    Text(
                        stringResource(if (info?.text("announce") == "true") R.string.chat_leader_only_here else R.string.chat_cannot_send),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                    return@Column
                }
                (replyTo ?: editing)?.let { about ->
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (editing != null) stringResource(R.string.chat_editing) else stringResource(R.string.chat_replying, about.text("author_name").orEmpty()),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = {
                            if (editing != null) field = TextFieldValue("")
                            replyTo = null
                            editing = null
                        }) { Icon(Icons.Rounded.Close, stringResource(R.string.cancel)) }
                    }
                }
                if (emoji) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            EMOJI.chunked(8).forEach { row ->
                                Row {
                                    row.forEach { e ->
                                        Text(e, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.clickable { field = typedToEnd((field.text + e).take(2000)) }.padding(8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { emoji = !emoji }) { Icon(Icons.Rounded.SentimentSatisfied, stringResource(R.string.chat_emoji)) }
                    if (editing == null) {
                        Box {
                            IconButton(onClick = { attaching = true }) { Icon(Icons.Rounded.AddCircleOutline, stringResource(R.string.chat_attach)) }
                            DropdownMenu(expanded = attaching, onDismissRequest = { attaching = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_pick_photo)) },
                                    leadingIcon = { Icon(Icons.Rounded.Image, null) },
                                    onClick = {
                                        attaching = false
                                        pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_pick_file)) },
                                    leadingIcon = { Icon(Icons.Rounded.AttachFile, null) },
                                    onClick = { attaching = false; pickFile.launch(arrayOf("*/*")) },
                                )
                                // In a channel: a direct message has only the one teammate in it.
                                if (info?.text("kind") != "dm") {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_mention)) },
                                        leadingIcon = { Icon(Icons.Rounded.AlternateEmail, null) },
                                        onClick = {
                                            attaching = false
                                            scope.launch {
                                                val done = graph.invoke(SyncActions.MEMBERS)
                                                if (done is Outcome.Done) {
                                                    mentioning = done.output.jsonObject["members"]?.jsonArray.orEmpty().map { it.jsonObject }.filter { it.text("me") != "true" }
                                                } else {
                                                    failure = failed(done)
                                                }
                                            }
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_send_place)) },
                                    leadingIcon = { Icon(Icons.Rounded.Place, null) },
                                    enabled = phone != null,
                                    onClick = {
                                        attaching = false
                                        phone?.let { p -> send(buildJsonObject { putJsonObject("place") { put("lon", p.longitude); put("lat", p.latitude) } }) }
                                    },
                                )
                            }
                        }
                    }
                    val since = recordingSince
                    if (since != null) {
                        Text(
                            stringResource(R.string.chat_release_to_send, (recordedMs / 1000).toInt()),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 16.dp),
                        )
                    } else {
                        TextField(
                            field, { field = if (it.text.length > 2000) it.copy(text = it.text.take(2000)) else it },
                            placeholder = { Text(stringResource(R.string.chat_hint)) },
                            maxLines = 5,
                            modifier = Modifier.weight(1f).focusRequester(typing),
                        )
                    }
                    if (field.text.isBlank() && editing == null) {
                        // Hold to talk: let go to send; a moment is too short to count.
                        Box(
                            Modifier.size(48.dp).clip(CircleShape)
                                .background(if (since != null) MaterialTheme.colorScheme.primary else Color.Transparent)
                                .pointerInput(Unit) {
                                    detectTapGestures(onPress = {
                                        if (!mayRecord(context)) {
                                            askMic.launch(Manifest.permission.RECORD_AUDIO)
                                            return@detectTapGestures
                                        }
                                        if (!recorder.start()) {
                                            failure = micFailed
                                            return@detectTapGestures
                                        }
                                        recordingSince = SystemClock.elapsedRealtime()
                                        tryAwaitRelease()
                                        recordingSince = null
                                        val got = recorder.stop()
                                        if (got == null) {
                                            failure = tooShort
                                        } else {
                                            sendFile(got.first, "audio/mp4", voiceName, got.second)
                                        }
                                    })
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Mic, stringResource(R.string.chat_hold_to_talk),
                                tint = if (since != null) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        IconButton(enabled = field.text.isNotBlank(), onClick = { send() }) { Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.chat_send)) }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
            if (more) item { TextButton(onClick = { earlier() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.chat_earlier)) } }
            if (messages.isEmpty()) item { Text(stringResource(R.string.chat_empty), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp)) }
            items(messages, key = { it.text("id").orEmpty() }) { m ->
                val id = m.text("id").orEmpty()
                Box {
                    Bubble(m, messages, me, player.playing, onPlace, onFeature, onCalls, ::openFile, ::pathOf, onReact = { e, on ->
                        act(ChatActions.REACT, buildJsonObject { put("channel", channel); put("message", id); put("emoji", e); put("on", on) })
                    }, modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { menuOf = id }))
                    // Opened by the bubble, on its side.
                    Box(Modifier.align(if (m.text("mine") == "true") Alignment.TopEnd else Alignment.TopStart).padding(horizontal = 12.dp)) {
                    DropdownMenu(expanded = menuOf == id, onDismissRequest = { menuOf = null }) {
                        if (m.text("pending") != null) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.chat_discard)) }, onClick = {
                                menuOf = null
                                act(ChatActions.DISCARD, buildJsonObject { put("id", id) })
                            })
                            return@DropdownMenu
                        }
                        if (m.text("deleted") == "true") return@DropdownMenu
                        Row(Modifier.padding(horizontal = 8.dp)) {
                            for (e in REACTIONS) {
                                val mine = me != null && m.reactors(e).contains(me)
                                Text(e, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.clip(CircleShape).clickable {
                                    menuOf = null
                                    act(ChatActions.REACT, buildJsonObject { put("channel", channel); put("message", id); put("emoji", e); put("on", !mine) })
                                }.padding(8.dp))
                            }
                        }
                        DropdownMenuItem(text = { Text(stringResource(R.string.chat_reply)) }, onClick = { menuOf = null; replyTo = m; editing = null })
                        if (m.text("text").orEmpty().isNotEmpty()) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.copy)) }, onClick = {
                                menuOf = null
                                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("", m.text("text")))
                            })
                        }
                        if (m.text("mine") == "true") {
                            if (editable(m)) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.chat_edit)) }, onClick = {
                                    menuOf = null
                                    editing = m
                                    replyTo = null
                                    field = typedToEnd(m.text("text").orEmpty())
                                })
                            }
                            DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, onClick = {
                                menuOf = null
                                act(ChatActions.DELETE, buildJsonObject { put("channel", channel); put("message", id) })
                            })
                        }
                    }
                    }
                }
            }
        }
    }

    // Once a teammate is picked and the list has closed, back to the box, with the keyboard up, to go on writing.
    // Not while a voice message is being recorded: the box is not there then.
    LaunchedEffect(mentioned) {
        if (mentioned == 0) return@LaunchedEffect
        delay(50)
        if (runCatching { typing.requestFocus() }.isSuccess) keyboard?.show()
    }
    mentioning?.let { members ->
        AppDialog(
            onDismissRequest = { mentioning = null },
            confirmButton = { TextButton(onClick = { mentioning = null }) { Text(stringResource(R.string.cancel)) } },
            title = { Text(stringResource(R.string.chat_mention_title)) },
            text = {
                Column {
                    if (members.isEmpty()) Text(stringResource(R.string.chat_no_one))
                    for (m in members) {
                        val name = m.text("nickname").orEmpty()
                        ListItem(
                            headlineContent = { Text(name) },
                            leadingContent = { Icon(Icons.Rounded.Person, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable {
                                mentioning = null
                                field = withMentionAtEnd(field, name)
                                picked = picked + (name to m.text("id").orEmpty())
                                mentioned++
                            },
                        )
                    }
                }
            },
        )
    }
    viewing?.let { PhotoViewer(it, handOut = false) { viewing = null } }
    failure?.let { FailureDialog(it) { failure = null } }
}

// Within five minutes of sending, as the server allows (protocol v1 11.3); a little less, for the clocks.
private fun editable(m: JsonObject): Boolean {
    val at = m.text("at")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return false
    return Duration.between(at, Instant.now()) < Duration.ofMinutes(4).plusSeconds(45)
}

// The members who gave a message emoji [e].
private fun JsonObject.reactors(e: String): List<String> =
    ((this["reactions"] as? JsonObject)?.get(e) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

@Composable
private fun Bubble(
    m: JsonObject, all: List<JsonObject>, me: String?, playing: String?, onPlace: (Double, Double) -> Unit,
    onFeature: (String, Long) -> Unit, onCalls: () -> Unit, onFile: (JsonObject) -> Unit,
    pathOf: suspend (String) -> String?, onReact: (String, Boolean) -> Unit, modifier: Modifier,
) {
    val mine = m.text("mine") == "true"
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
    ) {
        if (!mine) Text(m.text("author_name").orEmpty(), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, bottom = 2.dp))
        Surface(
            color = if (mine) colors.primaryContainer else colors.surfaceContainerHigh,
            shape = RoundedCornerShape(16.dp),
            modifier = modifier.widthIn(max = 300.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (m.text("deleted") == "true") {
                    Text(stringResource(R.string.chat_deleted), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    return@Column
                }
                if (mentionsMe(m, me)) {
                    Text(stringResource(R.string.chat_mentions_you), style = MaterialTheme.typography.labelMedium, color = colors.primary, modifier = Modifier.padding(bottom = 2.dp))
                }
                m.text("reply_to")?.let { r ->
                    val quoted = all.firstOrNull { it.text("id") == r }
                    Text(
                        quoted?.let { "${it.text("author_name").orEmpty()}：${it.text("text").orEmpty().ifEmpty { "…" }}" } ?: "…",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                // A call for help, a roll call or an outing (11.6): what it is, and the way to who answered.
                (m["call"] as? JsonObject)?.let { c ->
                    val name = stringResource(when (c.text("kind")) { "help" -> R.string.call_help; "rollcall" -> R.string.call_roll; else -> R.string.call_outing })
                    AssistChip(onClick = onCalls, label = { Text(name) }, leadingIcon = { Icon(callIcon(c), null, tint = if (c.text("kind") == "help") colors.error else colors.primary) })
                }
                m.text("text")?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                for (f in m["files"]?.jsonArray.orEmpty().map { it.jsonObject }) {
                    val seconds = (f["duration_ms"] as? JsonPrimitive)?.longOrNull?.let { ((it + 999) / 1000).toInt() }
                    val type = f.text("type").orEmpty()
                    val icon = when {
                        seconds != null -> if (playing == f.text("sha256")) Icons.Rounded.Stop else Icons.Rounded.PlayArrow
                        type.startsWith("image/") -> Icons.Rounded.Image
                        type.startsWith("video/") -> Icons.Rounded.Movie
                        else -> Icons.Rounded.AttachFile
                    }
                    // A photo or video with a small picture: the picture itself, to tap for the whole.
                    val thumb = f.text("thumb")?.takeIf { seconds == null && (type.startsWith("image/") || type.startsWith("video/")) }
                    if (thumb != null) {
                        Thumb(thumb, video = type.startsWith("video/"), pathOf) { if (m.text("pending") == null) onFile(f) }
                        continue
                    }
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = m.text("pending") == null) { onFile(f) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(icon, null, modifier = Modifier.size(20.dp))
                        Text(
                            if (seconds != null) pluralStringResource(R.plurals.chat_voice, seconds, seconds) else f.text("name").orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
                (m["ref"] as? JsonObject)?.let { ref ->
                    val lon = (ref["lon"] as? JsonPrimitive)?.doubleOrNull
                    val lat = (ref["lat"] as? JsonPrimitive)?.doubleOrNull
                    val here = featureHere(ref)
                    when {
                        ref.text("hidden") == "true" -> Text(stringResource(R.string.chat_hidden), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        lon != null && lat != null -> AssistChip(onClick = { onPlace(lon, lat) }, label = { Text(stringResource(R.string.chat_place)) }, leadingIcon = { Icon(Icons.Rounded.Place, null) })
                        here != null -> AssistChip(onClick = { onFeature(here.first, here.second) }, label = { Text(stringResource(R.string.chat_feature)) }, leadingIcon = { Icon(Icons.Rounded.Place, null) })
                        ref.text("kind") == "feature" -> Text(stringResource(R.string.chat_feature_not_here), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        else -> Text(stringResource(R.string.chat_feature), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(
                            m.text("at")?.let { runCatching { DateUtils.formatDateTime(context, Instant.parse(it).toEpochMilli(), DateUtils.FORMAT_SHOW_TIME) }.getOrNull() },
                            stringResource(R.string.chat_edited).takeIf { m.text("edited") == "true" },
                            stringResource(R.string.chat_not_sent).takeIf { m.text("failed") != null },
                            stringResource(R.string.chat_sending).takeIf { m.text("pending") != null && m.text("failed") == null },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (m.text("failed") != null) colors.error else colors.onSurfaceVariant,
                    )
                }
            }
        }
        val reactions = (m["reactions"] as? JsonObject).orEmpty().filterValues { (it as? JsonArray)?.isNotEmpty() == true }
        if (reactions.isNotEmpty()) {
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (e in reactions.keys) {
                    val names = m.reactors(e)
                    val gave = me != null && me in names
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (gave) colors.secondaryContainer else colors.surfaceContainer,
                        modifier = Modifier.clickable { onReact(e, !gave) },
                    ) { Text("$e ${names.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) }
                }
            }
        }
    }
}

/** Where the feature a message points at ([ref]) is on this phone: its layer's name and fid, once it has been here. */
internal fun featureHere(ref: JsonObject): Pair<String, Long>? {
    if (ref.text("kind") != "feature" || ref.text("hidden") == "true") return null
    val layer = ref.text("layer_name") ?: return null
    return (ref["fid"] as? JsonPrimitive)?.longOrNull?.let { layer to it }
}

/** Whether message [m] @-mentions [me]; one's own messages never. */
internal fun mentionsMe(m: JsonObject, me: String?): Boolean =
    me != null && m.text("mine") != "true" && m.text("deleted") != "true" &&
        (m["mentions"] as? JsonArray).orEmpty().any { (it as? JsonPrimitive)?.contentOrNull == me }

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0

// Names of files as they come: no folder in them.
private val SEPARATORS = Regex("[/\\\\]")

// What another app gave (a photo, a video, a file) copied into the cache under its own name, with its type; null when it cannot be read.
internal fun copyIn(context: Context, uri: Uri): Pair<File, String>? = runCatching {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        ?.replace(SEPARATORS, "_")?.takeIf { it.isNotBlank() } ?: "file"
    val folder = File(context.cacheDir, "outgoing/" + UUID.randomUUID()).apply { mkdirs() }
    val target = File(folder, name)
    checkNotNull(resolver.openInputStream(uri)).use { input -> target.outputStream().use { input.copyTo(it) } }
    target to (resolver.getType(uri) ?: "application/octet-stream")
}.getOrNull()

// A message's file copied where other apps may be handed it, under its own name.
private fun handOut(context: Context, file: File, name: String): File? = runCatching {
    val folder = File(context.cacheDir, "chat-open").apply { mkdirs() }
    file.copyTo(File(folder, name.replace(SEPARATORS, "_").ifBlank { file.name }), overwrite = true)
}.getOrNull()

// A message's photo or video as its small picture ([sha]), fetched once; a plain sign until it has come, asked again a
// while later when it could not be had (no signal, or not sent up yet).
@Composable
internal fun Thumb(sha: String, video: Boolean, pathOf: suspend (String) -> String?, onClick: () -> Unit) {
    val picture by produceState<ImageBitmap?>(null, sha) {
        repeat(THUMB_TRIES) {
            pathOf(sha)?.let { path -> withContext(Dispatchers.IO) { decodeSmall(path) } }?.let {
                value = it
                return@produceState
            }
            delay(THUMB_RETRY_MS)
        }
    }
    Box(
        Modifier.padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val shown = picture
        if (shown != null) {
            Image(shown, null, Modifier.widthIn(max = 240.dp).heightIn(max = 240.dp), contentScale = ContentScale.Fit)
        } else {
            Box(Modifier.size(160.dp, 120.dp).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                Icon(if (video) Icons.Rounded.Movie else Icons.Rounded.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (video && shown != null) Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp))
    }
}

// A small JPEG of a photo or video to send with it (protocol v1 11.3), next to it; null for other files or when it cannot be made.
internal fun thumbnailOf(file: File, type: String): File? = runCatching {
    val size = android.util.Size(THUMB_PX, THUMB_PX)
    val bitmap = when {
        type.startsWith("image/") -> ThumbnailUtils.createImageThumbnail(file, size, null)
        type.startsWith("video/") -> ThumbnailUtils.createVideoThumbnail(file, size, null)
        else -> return null
    }
    val out = File(file.parentFile, ".thumb-" + UUID.randomUUID() + ".jpg")
    out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
    bitmap.recycle()
    out
}.getOrNull()

// A picture read no larger than about [max] pixels on its longer side, whatever size a sender gave it; null if it is none.
internal fun decodeSmall(path: String, max: Int = 2 * THUMB_PX): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > max) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}

// The longer side of a message's small picture, in pixels, as for attachments (protocol v1 9.3).
private const val THUMB_PX = 640

// How often, and how far apart, a small picture that could not be had is asked for again.
private const val THUMB_TRIES = 30
private const val THUMB_RETRY_MS = 10_000L

// A message sent within this is not shown as waiting first.
private const val SENT_SOON_MS = 500L

/**
 * Sends feature [fid] of layer [layer] of the open team project into a
 * channel of the team's chat the user picks, with [title] as its words;
 * [onSent] gets the channel's name. Only the channels the user may write in
 * are offered. Teammates who cannot see the layer see that something is
 * there, not what (protocol v1 11.3).
 */
@Composable
internal fun SendToChatDialog(graph: AppGraph, layer: String, fid: Long, title: String, onDismiss: () -> Unit, onSent: (String) -> Unit) {
    var channels by remember { mutableStateOf<List<JsonObject>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    val failed = chatFailures()
    val notSaved = stringResource(R.string.chat_feature_not_saved)
    val lobby = stringResource(R.string.chat_lobby)
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        val done = graph.invoke(ChatActions.CHANNELS)
        if (done is Outcome.Done) {
            channels = done.output.jsonArray.map { it.jsonObject }.filter { it.text("can_send") != "false" }
        } else {
            failure = failed(done)
        }
    }
    failure?.let { FailureDialog(it, onDismiss) }
    if (failure != null) return
    AppDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.chat_send_feature_title)) },
        text = {
            Column {
                val list = channels.orEmpty()
                when {
                    channels == null || sending -> CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp), strokeWidth = 3.dp)
                    list.isEmpty() -> Text(stringResource(R.string.chat_no_channel_to_send))
                    else -> list.forEach { ch ->
                        val name = if (ch.text("id") == "lobby") lobby else ch.text("name").orEmpty()
                        ListItem(
                            headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Icon(if (ch.text("kind") == "dm") Icons.Rounded.Person else Icons.Rounded.Forum, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable(enabled = !sending) {
                                sending = true
                                scope.launch {
                                    val done = graph.invoke(ChatActions.SEND, buildJsonObject {
                                        put("channel", ch.text("id").orEmpty())
                                        put("text", title.take(2000))
                                        putJsonObject("feature") { put("layer", layer); put("fid", fid) }
                                    })
                                    sending = false
                                    when {
                                        done is Outcome.Done -> onSent(name)
                                        (done as? Outcome.Failed)?.code == ChatActions.NOT_FOUND -> failure = notSaved
                                        else -> failure = failed(done)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
    )
}
