package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.DraftFile
import org.geocrew.core.edit.FormDraft
import org.geocrew.core.project.ProjectFormat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The form half filled in, beside the project's journals: it outlasts the app's end, each project has its own, and an online project's goes when it is put away. */
@RunWith(AndroidJUnit4::class)
class DraftActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-drafts")
    private val journals = File(context.noBackupFilesDir, "journals-drafts")
    private val online = File(context.noBackupFilesDir, "online-drafts")
    private lateinit var projects: Projects
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (dir in listOf(root, journals, online)) dir.deleteRecursively()
        start()
    }

    // As when the app starts anew.
    private fun start() {
        projects = Projects(root, journals, online)
        val workspace = Workspace(projects)
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            DraftActions(workspace).actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.USER): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    private fun kept(): FormDraft? = ((run(DraftActions.READ) as Outcome.Done).output.jsonObject["draft"] as? JsonObject)?.let(FormDraft::of)

    private fun keep(d: FormDraft) = run(DraftActions.KEEP, buildJsonObject { put("draft", d.json()) }.toString())

    private val draft = FormDraft(FormDraft.Kind.POINT, "x", "露头", 3, vertices = listOf(108.0 to 34.0), typed = FormDraft.Typed(mapOf("描述" to "灰岩")))

    @Test
    fun itIsThereAfterTheAppIsGoneAndEachProjectHasItsOwn() {
        assertTrue(run(DraftActions.READ) is Outcome.Failed, "no project open")
        run(Workspace.CREATE, """{"name": "甲", "language": "zh"}""")
        assertNull(kept())
        assertTrue(keep(draft) is Outcome.Done)
        assertEquals(draft, kept())
        // The app is ended with the project open; the project itself is as it was.
        start()
        run(Workspace.OPEN, """{"name": "甲"}""")
        assertEquals(draft, kept())
        run(Workspace.CLOSE)
        run(Workspace.CREATE, """{"name": "乙", "language": "zh"}""")
        assertNull(kept())
        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "甲"}""")
        assertEquals(draft, kept())
        run(DraftActions.DROP)
        assertNull(kept())
        assertTrue(File(root, "${ProjectFormat.PROJECTS}/甲").walkTopDown().none { it.name.startsWith("draft") }, "never in the project's folder, which is shared")
    }

    @Test
    fun anOnlineProjectsGoesWhenItIsPutAway() {
        run(Workspace.CREATE, """{"name": "在线", "language": "zh"}""")
        run(Workspace.CLOSE)
        val moved = projects.move(projects.open("在线", snapshot = false), online = true)
        val file = File(moved.journals, "draft.json")
        DraftFile(file).write(draft)
        projects.close(moved)
        assertTrue(!file.exists() && online.walkTopDown().none { it.name.startsWith("draft") } && journals.walkTopDown().none { it.name.startsWith("draft") })
    }

    @Test
    fun nobodyElseMayReadOrWriteIt() {
        run(Workspace.CREATE, """{"name": "甲", "language": "zh"}""")
        keep(draft)
        assertTrue(run(DraftActions.READ, caller = Caller.AI) !is Outcome.Done)
        assertTrue(keep(draft) is Outcome.Done && run(DraftActions.KEEP, """{"draft": {"version": 9}}""") is Outcome.Failed)
        assertEquals(draft, kept())
    }
}
