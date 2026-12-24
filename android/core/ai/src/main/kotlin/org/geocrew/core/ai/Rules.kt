package org.geocrew.core.ai

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Something that is to be so from now on (ADR 0011), in the user's own words ([text]). What the app has a setting for is
 * kept as that [setting] and its [value], and holds without a model; anything else is told the model each time. It is for
 * one [project] (its id, and what it was called), or for all; it ends with the day [until], or never; and it can be off.
 */
data class Rule(
    val id: String,
    val text: String,
    val setting: String? = null,
    val value: String? = null,
    val project: String? = null,
    val projectName: String? = null,
    val until: LocalDate? = null,
    val on: Boolean = true,
    /** It is off because the user changed the setting by hand. */
    val overruled: Boolean = false,
) {
    fun ended(today: LocalDate): Boolean = until != null && today > until

    /** Whether it holds [today] in the project [open]. */
    fun holds(open: String?, today: LocalDate): Boolean = on && !ended(today) && (project == null || project == open)

    companion object {
        /** The longest a rule may be, and the most there may be. */
        const val MOST_TEXT = 200
        const val MOST = 50
    }
}

object Rules {
    /** The most the model is told of them, in letters. */
    const val MOST_TOLD = 2_000

    /** What the model is told of [rules] that hold and are no setting, the latest first when they do not all fit. */
    fun told(rules: List<Rule>, open: String?, today: LocalDate): String {
        var left = MOST_TOLD
        val lines = rules.filter { it.setting == null && it.holds(open, today) }.reversed().map { "- " + it.text.replace('\n', ' ') }.takeWhile { l -> (left - l.length - 1).also { left = it } >= 0 }.reversed()
        return if (lines.isEmpty()) "" else "Rules the user set for you; keep to them, as far as they go with what the user says now:\n" + lines.joinToString("\n")
    }

    /**
     * What is to be [set] now, and what the settings that rules hold were before ([before]), to be put back once no rule
     * holds them any more.
     */
    class Turned(val set: Map<String, String>, val before: Map<String, String>)

    /** The settings as [rules] have them: of several for one setting the latest holds. [now] says what a setting is. */
    fun turn(rules: List<Rule>, open: String?, today: LocalDate, before: Map<String, String>, now: (String) -> String?): Turned {
        val hold = LinkedHashMap<String, String>()
        for (r in rules) if (r.setting != null && r.value != null && r.holds(open, today)) hold[r.setting] = r.value
        val set = LinkedHashMap<String, String>()
        val was = LinkedHashMap<String, String>()
        for ((name, value) in hold) {
            val current = now(name) ?: continue
            was[name] = before[name] ?: current
            if (current != value) set[name] = value
        }
        for ((name, value) in before) if (name !in was && now(name) != value) set[name] = value
        return Turned(set, was)
    }

    /**
     * The user made [setting] [now] themselves: the rules that hold it here to something else are off, as what they do now
     * counts. One that says the same as they did, below the one they went against, goes on: for all projects dark, in this
     * one light, and dark by hand here, it is only the second they are done with.
     */
    fun overruled(rules: List<Rule>, setting: String, now: String, open: String?, today: LocalDate): List<Rule> =
        rules.map { if (it.setting == setting && it.value != now && it.holds(open, today)) it.copy(on = false, overruled = true) else it }

    fun write(rules: List<Rule>): String = buildJsonObject {
        putJsonArray("rules") {
            for (r in rules) addJsonObject {
                put("id", r.id)
                put("text", r.text)
                r.setting?.let { put("setting", it) }
                r.value?.let { put("value", it) }
                r.project?.let { put("project", it) }
                r.projectName?.let { put("project_name", it) }
                r.until?.let { put("until", it.toString()) }
                put("on", r.on)
                if (r.overruled) put("overruled", true)
            }
        }
    }.toString()

    /** What [write] wrote. One whose last day cannot be read is off: it may be over. */
    fun read(text: String): List<Rule> {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        return (root?.get("rules") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { r ->
            fun words(key: String) = (r[key] as? JsonPrimitive)?.contentOrNull
            val until = words("until")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            Rule(
                words("id") ?: return@mapNotNull null, words("text") ?: return@mapNotNull null, words("setting"), words("value"), words("project"), words("project_name"), until,
                on = (r["on"] as? JsonPrimitive)?.booleanOrNull != false && (until != null || words("until") == null), overruled = (r["overruled"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }
    }
}
