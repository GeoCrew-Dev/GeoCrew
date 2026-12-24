package org.geocrew.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Risk

/**
 * A button the user put on the map themselves (ADR 0011): what it is called, and either something it says to the
 * assistant ([said]), or [steps] the app does without asking a model. Steps that name layers are for the [project]
 * they were done in (its id): another has layers called the same, with other things in them.
 */
data class QuickButton(val id: String, val name: String, val said: String? = null, val steps: List<Step> = emptyList(), val project: String? = null) {
    /**
     * Whether a press does it at once: only what looks, by the [risk] its action has now, not when the button was made, and
     * what is undone in one step; anything else (a save, a new style, a tool that makes a layer) is shown first and waits for a yes.
     */
    fun atOnce(risk: (action: String) -> Risk?): Boolean = steps.isNotEmpty() && steps.all { s -> risk(s.action).let { it == Risk.VIEW || (it == Risk.EDIT && s.action in UNDONE) } }

    companion object {
        // Changes that go through the edit buffer, and showing a layer or not, which the same button's opposite puts back.
        private val UNDONE = setOf("feature.add", "feature.values", "feature.geometry", "feature.attachments", "layer.display")

        /** Whether [steps] can be done again later: not those for one feature, which by then is another or gone. */
        fun repeats(steps: List<Step>): Boolean = steps.isNotEmpty() && steps.none { "fid" in it.params || "fids" in it.params }

        /** Whether [steps] are for the project they were done in: all but moving the map and tracking name its layers or change what is in it. */
        fun ties(steps: List<Step>): Boolean = steps.any { s -> listOf("map.", "track.", "tool.").none(s.action::startsWith) }

        /** The longest a name may be; the button itself shows its beginning. */
        const val MOST_NAME = 12

        fun write(buttons: List<QuickButton>): String = buildJsonObject {
            putJsonArray("buttons") {
                for (b in buttons) addJsonObject {
                    put("id", b.id)
                    put("name", b.name)
                    b.said?.let { put("said", it) }
                    b.project?.let { put("project", it) }
                    steps("steps", b.steps)
                }
            }
        }.toString()

        /** What [write] wrote; one that does nothing is left out. */
        fun read(text: String): List<QuickButton> {
            val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            return (root?.get("buttons") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { b ->
                fun words(key: String) = (b[key] as? JsonPrimitive)?.contentOrNull
                QuickButton(words("id") ?: return@mapNotNull null, words("name") ?: return@mapNotNull null, words("said"), b.steps("steps"), words("project")).takeIf { !it.said.isNullOrBlank() || it.steps.isNotEmpty() }
            }
        }
    }
}

/** [steps] kept under [key]: each action with its parameters, what it was called and how much it may change. */
internal fun JsonObjectBuilder.steps(key: String, steps: List<Step>) {
    if (steps.isEmpty()) return
    putJsonArray(key) { for (s in steps) addJsonObject { put("action", s.action); put("params", s.params); put("name", s.name); put("risk", s.risk.name) } }
}

/** The steps under [key]. One whose risk is not known counts as one to be asked about. */
internal fun JsonObject.steps(key: String): List<Step> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { s ->
    fun words(k: String) = (s[k] as? JsonPrimitive)?.contentOrNull
    Step(words("action") ?: return@mapNotNull null, s["params"] as? JsonObject ?: return@mapNotNull null, words("name").orEmpty(), Risk.entries.firstOrNull { it.name == words("risk") } ?: Risk.DELETE)
}
