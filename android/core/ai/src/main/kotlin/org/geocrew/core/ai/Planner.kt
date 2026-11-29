package org.geocrew.core.ai

import kotlinx.serialization.json.JsonObject
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/** One step the model asks for: an action of the registry with its parameters, and what the user is shown of it. */
data class Step(val action: String, val params: JsonObject, val name: String, val risk: Risk)

/** What the model made of what the user said. */
sealed interface Plan {
    /** Actions to run once the user says yes (ADR 0011, "do it" with a confirmation card); [note] is the model's word, if any. */
    data class Do(val steps: List<Step>, val note: String?) : Plan

    /** No action: the model asks back or answers in words. */
    data class Say(val text: String) : Plan

    /** The model asked for something the app does not have or wrote parameters that are not JSON: nothing runs. */
    data class Unclear(val what: String) : Plan
}

/**
 * Turns what the user says into actions of the registry (ADR 0010, 0011):
 * the actions open to the AI are the model's tools, and its tool calls the
 * plan. Nothing runs here: the app shows the plan and runs it on the user's
 * yes, so a misunderstanding is caught before it does anything.
 */
class Planner(private val client: ModelClient) {
    /** What the last request cost, as the service said: prompt and reply tokens; null when it did not say. */
    var usage: Pair<Int, Int>? = null
        private set

    /** The actions the AI may call as tools: open to it, by names the API takes. */
    fun tools(specs: List<ActionSpec>): List<Tool> = open(specs).map { s ->
        Tool(toolName(s.id), "${s.name}. ${s.description}".take(1024), s.params)
    }

    /**
     * Asks the model what to do about [said]. [context] tells it where the
     * user is (the open project, its layers), as the app knows it.
     */
    fun plan(said: String, specs: List<ActionSpec>, context: String): Plan {
        // Only what was offered: a call naming anything else is not run, whatever the model wrote.
        val byTool = open(specs).associateBy { toolName(it.id) }
        val reply = client.chat(
            listOf(ChatMessage.System(SYSTEM), ChatMessage.System("Where the user is now:\n$context"), ChatMessage.User(said)),
            tools(specs),
        )
        usage = reply.promptTokens?.let { it to (reply.replyTokens ?: 0) }
        if (reply.calls.isEmpty()) return Plan.Say(reply.text ?: "")
        val steps = reply.calls.map { c ->
            val spec = byTool[c.name] ?: return Plan.Unclear(c.name)
            val params = c.arguments ?: return Plan.Unclear(spec.id)
            Step(spec.id, params, spec.name, spec.risk)
        }
        return Plan.Do(steps, reply.text)
    }

    private fun open(specs: List<ActionSpec>) = specs.filter { it.stability != Stability.INTERNAL }

    companion object {
        /** An action id as a tool name: the API takes letters, digits, _ and - only, so a dot becomes "__". */
        fun toolName(id: String): String = id.replace(".", "__").take(64)

        private val SYSTEM = """
            You operate GeoCrew, a field GIS app, for its user, through the tools you are given: each is an action of the app.
            Call tools to do what the user asks; the app shows your calls to the user, who confirms before anything runs.
            Use only the tools given, with parameters that match their schemas; never invent ids, names or values the user did not give or the context does not show.
            When the request is unclear, or no tool fits, do not call tools: ask one short question, in the user's language.
            Do not do arithmetic yourself; leave numbers as the user gave them.
            Keep any words to one or two short sentences, in the user's language.
        """.trimIndent()
    }
}
