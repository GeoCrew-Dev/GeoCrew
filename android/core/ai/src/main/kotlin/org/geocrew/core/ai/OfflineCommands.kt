package org.geocrew.core.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ActionSpec

/**
 * Commands the assistant understands without a model (ADR 0011, offline
 * commands): a few short phrases, in Chinese or English, each one action.
 * They work with no signal and no model service, and still go through the
 * confirmation card like any plan; nothing leaves the phone.
 */
object OfflineCommands {
    private class Command(val action: String, val params: JsonObject, val phrases: Set<String>)

    // The map's undo history is the project's (the map's undo and redo buttons use the same scope).
    private val PROJECT = JsonObject(mapOf("scope" to JsonPrimitive("project")))
    private val NONE = JsonObject(emptyMap())

    private val COMMANDS = listOf(
        Command("app.undo", PROJECT, setOf("撤销", "撤回", "撤销一步", "撤销上一步", "undo")),
        Command("app.redo", PROJECT, setOf("重做", "恢复", "重做一步", "redo")),
        Command("edits.save", NONE, setOf("保存", "存一下", "保存修改", "保存全部", "save", "save all")),
        Command("sync.now", NONE, setOf("同步", "立即同步", "马上同步", "sync", "sync now")),
    )

    /** The plan for [said] when it is one of the commands and its action is there; null otherwise. */
    fun match(said: String, specs: List<ActionSpec>): Plan.Do? {
        val words = normalize(said)
        val command = COMMANDS.firstOrNull { words in it.phrases } ?: return null
        val spec = specs.firstOrNull { it.id == command.action } ?: return null
        return Plan.Do(listOf(Step(spec.id, command.params, spec.name, spec.risk)), null)
    }

    // Case, spaces and end punctuation do not count: "撤销。" and " Undo! " are the same command.
    private fun normalize(s: String): String =
        s.trim().lowercase().trimEnd('。', '！', '!', '？', '?', '.', '，', ',', '～', '~').trim().replace(Regex("\\s+"), " ")
}
