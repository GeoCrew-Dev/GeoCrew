package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.DraftFile
import org.geocrew.core.edit.FormDraft

/**
 * A form half filled in, or a shape half drawn, kept while it is not saved
 * ([FormDraft]): one a project, in the app's own files beside its journals,
 * which an online project's do not outlast its being closed (ADR 0018). For
 * the app itself alone: nobody else types into its forms.
 */
class DraftActions(private val workspace: Workspace) {
    val actions: List<Action> = listOf(
        DraftAction(KEEP, "Keep a half-filled form", """{"type": "object", "additionalProperties": false, "required": ["draft"], "properties": {"draft": {"type": "object"}}}""") { file, p ->
            val draft = FormDraft.of(p.getValue("draft").jsonObject) ?: throw IllegalArgumentException("no draft this version knows")
            file.write(draft)
            JsonObject(emptyMap())
        },
        DraftAction(READ, "Read the half-filled form kept", NOTHING) { file, _ -> JsonObject(mapOf("draft" to (file.read()?.json() ?: JsonNull))) },
        DraftAction(DROP, "Drop the half-filled form kept", NOTHING) { file, _ ->
            file.drop()
            JsonObject(emptyMap())
        },
    )

    private inner class DraftAction(id: String, title: String, params: String, private val body: (DraftFile, JsonObject) -> JsonObject) : Action {
        override val spec = ActionSpec(id, title, "$title of the open project; the app's own, while the user types", Json.parseToJsonElement(params).jsonObject, Risk.VIEW, Stability.INTERNAL)

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
            return try {
                ActionResult.Done(body(DraftFile(File(project.journals, NAME)), params))
            } catch (e: IOException) {
                ActionResult.Failed(NOT_KEPT, e.message ?: "cannot write it")
            }
        }
    }

    companion object {
        const val KEEP = "form.draft_keep"
        const val READ = "form.draft_read"
        const val DROP = "form.draft_drop"
        const val NO_PROJECT = "no_project"
        const val NOT_KEPT = "not_kept"
        private const val NAME = "draft.json"
        private const val NOTHING = """{"type": "object", "additionalProperties": false}"""
    }
}
