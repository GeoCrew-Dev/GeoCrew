package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Attachment
import org.geocrew.core.edit.Editing
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.SyncClient
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two phones of a team that each go on for themselves, points added, changed,
 * moved and deleted, fields added, renamed and deleted, layers drawn and named
 * anew, and sync now and then with a real GeoCrew server: once both have
 * synced with nothing new they hold the same. The steps are random, from the
 * seeds in the instrumentation argument convergenceSeeds (1..3 without it).
 * The server is given as for [LiveSyncTest]; skipped without it.
 */
@RunWith(AndroidJUnit4::class)
class LiveConvergenceTest {
    private val args = InstrumentationRegistry.getArguments()
    private val server: String? = args.getString("geocrewServer")?.takeIf { it.isNotBlank() }
    private val seeds = args.getString("convergenceSeeds")?.split("..")?.let { (a, b) -> a.toInt()..b.toInt() } ?: 1..3
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private inner class Phone(val name: String, private val random: Random, private val log: MutableList<String>) {
        val workspace = Workspace(
            Projects(
                File(context.filesDir, "GeoCrew-$name").apply { deleteRecursively() },
                File(context.noBackupFilesDir, "journals-$name").apply { deleteRecursively() },
                File(context.noBackupFilesDir, "online-$name").apply { deleteRecursively() },
            ),
        )
        private val registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            AttachmentActions(workspace, context.filesDir).actions.forEach(::register)
            SyncActions(workspace, File(context.noBackupFilesDir, "sync-$name").apply { deleteRecursively() }).actions.forEach(::register)
        }
        private var made = 0

        fun invoke(action: String, params: String): Outcome {
            val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
            log += "$name $action $params -> ${if (done is Outcome.Done) "done" else done.toString()}"
            return done
        }

        fun run(action: String, params: String = "{}"): JsonObject {
            val done = invoke(action, params)
            assertTrue(done is Outcome.Done, "$action: $done")
            return done.output as? JsonObject ?: JsonObject(emptyMap())
        }

        // Something a user might do, saved as it is done; what the app refuses (a name taken, say) it refuses.
        fun step() {
            val project = workspace.current!!
            val layer = project.layers.randomOrNull(random)?.name ?: return newLayer()
            val store = project.target(layer).store
            val features = store.features()
            val fields = store.fields.map { it.name }.filter { it != "点名" }
            val field = fields.randomOrNull(random)
            fun edit(action: String, params: String) {
                invoke(Editing.START, """{"layer": "$layer"}""")
                invoke(action, params)
                when (random.nextInt(8)) {
                    0 -> invoke(ActionRegistry.UNDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}""")
                    1 -> for (id in listOf(ActionRegistry.UNDO, ActionRegistry.REDO)) invoke(id, """{"scope": "${Workspace.PROJECT_SCOPE}"}""")
                }
                // Left unsaved now and then: a sync brings nothing in till it is saved.
                when (random.nextInt(10)) {
                    0 -> Unit
                    1 -> run(Editing.DISCARD, """{"layer": "$layer"}""")
                    else -> run(Editing.SAVE, """{"layer": "$layer"}""")
                }
            }
            fun point() = """{"type": "Point", "coordinates": [${114 + random.nextInt(1000) / 1000.0}, ${30 + random.nextInt(1000) / 1000.0}]}"""
            when (random.nextInt(20)) {
                0, 1, 2 -> edit(Editing.ADD, """{"layer": "$layer", "geometry": ${point()}, "properties": {"点名": "$name${made++}"}}""")
                3, 4, 5, 6 -> if (features.isNotEmpty() && field != null) {
                    val value = if (random.nextInt(4) == 0) "null" else """"${random.nextInt(100)}""""
                    edit(Editing.VALUES, """{"layer": "$layer", "fid": ${features.random(random).fid}, "values": {"$field": $value}}""")
                }
                7 -> if (features.isNotEmpty()) edit(Editing.GEOMETRY, """{"layer": "$layer", "fid": ${features.random(random).fid}, "geometry": ${point()}}""")
                8 -> if (features.isNotEmpty()) edit(Editing.DELETE, """{"layer": "$layer", "fid": ${features.random(random).fid}}""")
                9 -> invoke(Workspace.FIELD_ADD, """{"layer": "$layer", "name": "${NAMES.random(random)}", "type": "${if (random.nextInt(4) == 0) "integer" else "string"}"}""")
                10 -> if (field != null) change(layer, field, NAMES.random(random))
                11 -> if (field != null && random.nextBoolean()) change(layer, field, null)
                12 -> if (field != null) {
                    invoke(Workspace.LAYER_STYLE, """{"layer": "$layer", "style": {"color": "#757575", "field": "$field", "classes": [{"value": "${random.nextInt(9)}", "color": "#e53935"}], "label": "${fields.random(random)}"}}""")
                }
                14, 15 -> if (features.isNotEmpty()) {
                    val fid = features.random(random).fid
                    val had = store.attachments(fid)
                    val list = if (had.isNotEmpty() && random.nextBoolean()) had.drop(1).map(::json) else had.map(::json) + file()
                    edit(Editing.ATTACHMENTS, """{"layer": "$layer", "fid": $fid, "attachments": $list}""")
                }
                16 -> settle()
                17 -> if (random.nextInt(4) == 0) {
                    saveAll()
                    val here = invoke(Workspace.LAYER_DELETE, """{"layer": "$layer"}""")
                    if (here is Outcome.Failed && here.code == Workspace.ONLINE_ONLY) invoke(SyncActions.LAYER_DELETE, """{"layer": "$layer"}""")
                }
                18 -> if (random.nextInt(3) == 0) newLayer()
                19 -> {
                    // Closed and opened again, which what is unsaved keeps from it.
                    val at = project.name
                    if (invoke(Workspace.CLOSE, "{}") is Outcome.Done) run(Workspace.OPEN, """{"name": "$at"}""")
                }
                13 -> if (random.nextInt(3) == 0) invoke(Workspace.LAYER_RENAME, """{"layer": "$layer", "to": "${LAYERS.random(random)}"}""")
            }
        }

        fun saveAll() = run(Editing.SAVE_ALL)

        private fun json(a: Attachment) = """{"id": "${a.id}", "file": "${a.file}", "type": "${a.type}", "size": ${a.size}, "name": "${a.name}"}"""

        private fun newLayer() {
            invoke(Workspace.LAYER_CREATE, """{"name": "${LAYERS.random(random)}", "language": "zh"}""")
        }

        // A file to keep with a feature.
        private fun file(): String {
            val f = File(context.cacheDir, "note.txt").apply { writeText("$name ${made++}") }
            val stored = run(AttachmentActions.IMPORT, """{"path": "${f.path}"}""")
            return JsonObject(stored.filterKeys { it in setOf("file", "type", "size", "name") }).toString()
        }

        // One of the conflicts there are, one way or the other.
        private fun settle() {
            val list = (invoke(SyncActions.CONFLICTS, "{}") as? Outcome.Done)?.output as? JsonObject ?: return // not shared yet
            val all = list.getValue("conflicts").jsonArray.map { it.jsonObject }
            val one = all.randomOrNull(random) ?: return
            invoke(SyncActions.RESOLVE, """{"conflict": ${one.getValue("id")}, "choose": "${if (random.nextBoolean()) "kept" else "lost"}"}""")
        }

        // With the team when it has the field, as the app does it, else here.
        private fun change(layer: String, field: String, to: String?) {
            val params = """{"layer": "$layer", "field": "$field"${if (to == null) "" else """, "to": "$to""""}}"""
            val here = invoke(if (to == null) Workspace.FIELD_DELETE else Workspace.FIELD_RENAME, params)
            if (here is Outcome.Failed && here.code == Workspace.ONLINE_ONLY) invoke(if (to == null) SyncActions.FIELD_DELETE else SyncActions.FIELD_RENAME, params)
        }

        // What the project holds, by the ids the team knows things by.
        fun holds(): Map<String, Any?> {
            val project = workspace.current!!
            return project.layers.associate { l ->
                val ids = project.fieldIds(l.name)
                val rows = project.target(l.name).store.features().associate { f ->
                    project.data { Outbox.rowId(it, l.id, f.fid) } to Triple(f.geometry, f.properties.filterValues { it !is JsonNull }.mapKeys { ids[it.key] ?: it.key }.toSortedMap(), project.target(l.name).store.attachments(f.fid).map { it.id to it.file }.toSet())
                }
                l.id to mapOf("name" to l.name, "fields" to ids.entries.associate { it.value to it.key }.toSortedMap(), "style" to project.styles[l.id], "rows" to rows)
            }.toSortedMap()
        }

        fun waiting() = run(SyncActions.STATUS).let { s -> listOf("waiting", "structure").sumOf { s.getValue(it).jsonPrimitive.int } }
    }

    @Test
    fun whatTwoPhonesHoldComesToTheSame() {
        val base = server ?: return
        NativeData.setup(context)
        for (seed in seeds) {
            val log = mutableListOf<String>()
            val random = Random(seed)
            val a = Phone("甲", random, log)
            val b = Phone("乙", random, log)
            try {
                a.run(Workspace.CREATE, """{"name": "殊途$seed", "language": "zh"}""")
                a.run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
                a.run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}""")
                repeat(6) { a.step() }
                a.saveAll()
                val invite = a.run(SyncActions.SHARE, """{"server": "$base", "nickname": "甲", "device": "a"}""").getValue("invite_code").jsonPrimitive.content
                // Members may change the fields and how layers are drawn as well.
                val account = checkNotNull(SyncAccounts(File(context.noBackupFilesDir, "sync-甲")).of(a.workspace.current!!.id))
                val client = SyncClient(HttpTransport(base))
                val role = client.baseRole(account.workspace, account.token)
                client.setBaseRole(account.workspace, account.token, role.permissions + listOf("edit_schema", "manage_layers").associateWith { Level.ALL }, role.version)
                b.run(SyncActions.JOIN, """{"server": "$base", "invite_code": "$invite", "nickname": "乙", "device": "b", "language": "zh"}""")
                repeat(60) {
                    val phone = if (random.nextBoolean()) a else b
                    if (random.nextInt(6) == 0) phone.run(SyncActions.NOW) else phone.step()
                }
                // Each has the other's last word after a sync of both; a style that followed a rename goes with one more.
                a.saveAll()
                b.saveAll()
                repeat(4) { a.run(SyncActions.NOW); b.run(SyncActions.NOW) }
                assertEquals(0 to 0, a.waiting() to b.waiting())
                val apart = differences(a.holds(), b.holds())
                    // Two layers given one name at once: which of them is "泉点 2" each phone says for itself.
                    .filterNot { "/name: " in it }
                assertTrue(apart.isEmpty(), apart.joinToString("\n"))
                // A style names fields there are.
                for ((id, layer) in a.holds()) {
                    val fields = ((layer as Map<*, *>)["fields"] as Map<*, *>).values
                    val style = layer["style"] as? JsonObject ?: continue
                    for (key in listOf("field", "label")) (style[key] as JsonElement?)?.let { it as JsonPrimitive }?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
                        assertTrue(it in fields, "$key $it of $id: $fields")
                    }
                }
            } catch (e: Throwable) {
                throw AssertionError("seed $seed: ${e.message}\n" + log.joinToString("\n"), e)
            }
        }
    }

    // Where [a] and [b] differ, each with its path.
    private fun differences(a: Any?, b: Any?, at: String = ""): List<String> = when {
        a == b -> emptyList()
        a is Map<*, *> && b is Map<*, *> && a !is JsonElement -> (a.keys + b.keys).flatMap { differences(a[it], b[it], "$at/$it") }
        else -> listOf("$at: $a, and $b")
    }

    private companion object {
        // Few, so that names clash.
        val NAMES = listOf("岩性", "岩石", "描述", "备注", "产状")
        val LAYERS = listOf("野外点", "泉点", "采样点")
    }
}
