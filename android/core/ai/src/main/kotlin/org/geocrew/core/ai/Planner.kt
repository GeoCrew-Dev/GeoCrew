package org.geocrew.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionManual
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.action.ToolForm
import org.geocrew.core.ai.tools.ToolActions

/** One step the model asks for: an action of the registry with its parameters, and what the user is shown of it. */
data class Step(val action: String, val params: JsonObject, val name: String, val risk: Risk)

/** What the model made of what the user said. */
sealed interface Plan {
    /** Actions to run once the user says yes (ADR 0011, "do it" with a confirmation card); [note] is the model's word, if any. */
    data class Do(val steps: List<Step>, val note: String?) : Plan

    /** Nothing to do: what was asked was answered from the phone and is on the screen; [note] is the model's word, if any. */
    data class Shown(val note: String?) : Plan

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
 *
 * The model is not sent every action's schema: the first request carries the
 * manual's overview (how to call, the groups with their actions' names) and
 * the [common] actions as tools, with a [DESCRIBE] tool for the rest. Asking
 * to describe an action, or calling one it was not given, sends that action's
 * definition back and offers it as a tool in the next request; after
 * [MAX_ROUNDS] requests with no plan, the planner gives up as not understood.
 *
 * Sums, units, dates and coordinates ([ToolActions], `tool.…`) are worked out at once by [look], which
 * gives what the action came to: they change nothing and show nothing of the
 * user's, and the model needs the answer to go on. At most [MAX_LOOKS] requests
 * more for them.
 *
 * A question about the user's own data ([ASKED], ADR 0028) is answered by [ask]
 * where the user sees it, and the model is not told what came of it: what was
 * collected stays on the phone. [ask] gives null once it has answered, else
 * what was wrong with the question (names of layers and fields, no values) for
 * the model to put it right.
 */
class Planner(
    private val client: ModelClient,
    private val common: List<String> = COMMON,
    private val look: ((action: String, params: JsonObject) -> String)? = null,
    private val ask: ((action: String, params: JsonObject) -> String?)? = null,
) {
    /** What the last plan cost over all its requests, as the service said: prompt and reply tokens; null when it did not say. */
    var usage: Pair<Int, Int>? = null
        private set

    /** The given actions the AI may call as tools: open to it, by names the API takes. */
    fun tools(specs: List<ActionSpec>): List<Tool> = open(specs).map { s ->
        Tool(toolName(s.id), "${s.name}. ${s.description}".take(1024), ToolForm.told(s.params))
    }

    /**
     * Asks the model what to do about [said]. [context] tells it where the
     * user is (the open project, its layers), as the app knows it.
     */
    fun plan(said: String, specs: List<ActionSpec>, context: String): Plan {
        val open = open(specs)
        val manual = ActionManual(open)
        // Only what was offered: a call naming anything else is not run, whatever the model wrote.
        val byTool = open.associateBy { toolName(it.id) }
        val offered = LinkedHashSet(common.mapNotNull(manual::find))
        val messages = mutableListOf(
            ChatMessage.System(SYSTEM),
            ChatMessage.System(manual.overview(common)),
            ChatMessage.System("Where the user is now:\n$context"),
            ChatMessage.User(said),
        )
        usage = null
        var rounds = 0
        var looks = 0
        while (rounds < MAX_ROUNDS) {
            val reply = client.chat(messages, tools(offered.toList()) + DESCRIBE_TOOL)
            reply.promptTokens?.let { p -> usage = (usage?.first ?: 0) + p to (usage?.second ?: 0) + (reply.replyTokens ?: 0) }
            if (reply.calls.isEmpty()) return Plan.Say(reply.text ?: "")
            val steps = mutableListOf<Step>()
            val learnt = LinkedHashSet<ActionSpec>()
            val answers = mutableListOf<String>()
            var reading = false
            var looked = false
            var shown = false
            for (c in reply.calls) {
                if (c.name == DESCRIBE) {
                    reading = true
                    val names = (c.arguments?.get("actions") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    val found = names.map { n -> n to (manual.find(n) ?: byTool[n]) }
                    found.mapNotNullTo(learnt) { it.second }
                    answers += found.joinToString("\n\n") { (n, spec) -> spec?.let { manual.action(it.id) } ?: "There is no action `$n`." }
                        .ifEmpty { "Give the ids of the actions to describe in `actions`." }
                    continue
                }
                val spec = byTool[c.name] ?: return Plan.Unclear(c.name)
                if (spec !in offered) {
                    // Called without its definition: nothing runs until the model has read it.
                    reading = true
                    learnt += spec
                    answers += "Not run: read the action first, then call it again.\n\n" + manual.action(spec.id)
                    continue
                }
                val params = c.arguments ?: return Plan.Unclear(spec.id)
                if (look != null && spec.risk == Risk.VIEW && spec.id.startsWith(TOOL)) {
                    looked = true
                    answers += look.invoke(spec.id, params)
                    continue
                }
                if (ask != null && spec.risk == Risk.VIEW && spec.id in ASKED) {
                    val wrong = ask.invoke(spec.id, params)
                    if (wrong != null) looked = true else shown = true
                    answers += wrong ?: "Answered on the user's screen. Do not ask it again."
                    continue
                }
                steps += Step(spec.id, params, spec.name, spec.risk)
                answers += "Not run yet: call it again once you have read what you asked for."
            }
            if (!reading && !looked) return if (shown && steps.isEmpty()) Plan.Shown(reply.text) else Plan.Do(steps, reply.text)
            // A round of sums alone does not count as one spent on reading, up to a point.
            if (reading || ++looks > MAX_LOOKS) rounds++
            offered += learnt
            messages += ChatMessage.Assistant(reply.text, reply.calls)
            reply.calls.zip(answers).forEach { (c, a) -> messages += ChatMessage.Tool(c.id, a) }
        }
        return Plan.Unclear(DESCRIBE)
    }

    private fun open(specs: List<ActionSpec>) = specs.filter { it.stability != Stability.INTERNAL }

    companion object {
        /** An action id as a tool name: the API takes letters, digits, _ and - only, so a dot becomes "__". */
        fun toolName(id: String): String = id.replace(".", "__").take(64)

        /** How many requests one plan may take: the first, and two more after reading definitions. */
        const val MAX_ROUNDS = 3

        /** The tool the model calls for the full definitions of actions it was not given. */
        const val DESCRIBE = "describe"

        /** The actions given as tools from the first request: what people in the field ask for most. */
        val COMMON = listOf(
            "feature.add", "feature.values", "feature.delete", "layer.create", "layer.display", "layer.style",
            "map.show_all", "map.go_to", "map.measure", "track.start", "track.finish", "project.export", "sync.now", "app.undo",
            ToolActions.CALCULATE, ToolActions.CONVERT, ToolActions.DATE, "tool.coordinates",
            "data.query",
        )

        /** Actions that answer the user from what is on the phone. */
        private val ASKED = setOf("data.query")

        // Actions called so look at nothing but their own parameters: worked out at once, with nothing for the user to agree to.
        private const val TOOL = "tool."

        /** How many requests of sums, units and dates alone one plan may have beside [MAX_ROUNDS]. */
        const val MAX_LOOKS = 4

        private val DESCRIBE_TOOL = Tool(
            DESCRIBE,
            "Gives the full definitions of actions named in the manual that are not among your tools, and makes them tools in the next turn.",
            Json.parseToJsonElement(
                """{"type": "object", "required": ["actions"], "properties": {"actions": {"type": "array", "items": {"type": "string"}, "description": "Action ids, such as layer.import"}}}""",
            ).jsonObject,
        )

        private val SYSTEM = """
            You operate GeoCrew, a field GIS app, for its user, through the tools you are given: each is an action of the app.
            A tool's name is the action's id with each dot written as "__". The manual below lists every action; the common ones are your tools.
            To use another action, first call `describe` with its id: you get its definition, and it is a tool in your next turn.
            Call tools to do what the user asks; the app shows your calls to the user, who confirms before anything runs.
            Use only the tools given, with parameters that match their schemas; never invent ids, names or values the user did not give or the context does not show.
            When the request is unclear, or no action fits, do not call tools: ask one short question, in the user's language.
            Do not do arithmetic, convert units or coordinates, or count days yourself: call tool__calculate, tool__convert, tool__coordinates or tool__date, and use what they give as it is.
            You do not see the user's data. To answer a question about it (how many, which, the nearest, an average), call data__query: the app shows the answer itself.
            Field names must be the project's own, as listed; when none fits, ask. Never make up or guess a figure.
            Keep any words to one or two short sentences, in the user's language.
        """.trimIndent()
    }
}
