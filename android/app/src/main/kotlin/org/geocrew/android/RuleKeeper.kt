package org.geocrew.android

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.ai.Rule
import org.geocrew.core.ai.Rules

/** A setting of the app that a rule can hold: by the name rules and the assistant know it by, what it may be, and how it is read and set. */
internal enum class HeldSetting(val key: String, val values: List<String>, val read: (AppSettings) -> String, val set: (AppSettings, String) -> Unit) {
    THEME("theme", ThemeMode.entries.map { it.name.lowercase() }, { it.themeMode.name.lowercase() }, { s, v -> s.setTheme(ThemeMode.valueOf(v.uppercase())) }),
    DYNAMIC_COLOR("wallpaper_colors", ON_OFF, { onOff(it.dynamicColor) }, { s, v -> s.setDynamic(v == ON) }),
    LOCK_ROTATION("map_north_up_locked", ON_OFF, { onOff(it.rotationLocked) }, { s, v -> s.lockRotation(v == ON) }),
    SNAPPING("snapping", ON_OFF, { onOff(it.snapping) }, { s, v -> s.changeSnapping(v == ON) }),
    SNAP_REACH("snapping_distance_dp", SNAP_REACHES.map { "$it" }, { "${it.snapReach}" }, { s, v -> s.changeSnapReach(v.toInt()) }),
    TRACK_INTERVAL("track_seconds", TRACK_INTERVALS.map { "$it" }, { "${it.trackInterval}" }, { s, v -> s.changeTrackInterval(v.toInt()) }),
    TRACK_STEP("track_metres", TRACK_STEPS.map { "$it" }, { "${it.trackStep}" }, { s, v -> s.changeTrackStep(v.toInt()) }),
    FILES_ON_WIFI("photos_on_wifi_only", ON_OFF, { onOff(it.filesOnWifi) }, { s, v -> s.changeFilesOnWifi(v == ON) }),
    ;

    companion object {
        fun of(key: String?): HeldSetting? = entries.firstOrNull { it.key == key }
    }
}

private const val ON = "on"
private val ON_OFF = listOf(ON, "off")
private fun onOff(on: Boolean) = if (on) ON else "off"

/**
 * The rules the user set (ADR 0011), kept on this phone, and the settings some of them hold: set while the rule holds,
 * put back when it ends, is off or another project is open, without any model. What the user sets by hand wins: the rule
 * that held it is off then.
 */
class RuleKeeper(app: Application, private val settings: AppSettings, private val open: () -> Pair<String, String>?, private val today: () -> LocalDate = LocalDate::now) {
    private val prefs = app.getSharedPreferences("geocrew-rules", Context.MODE_PRIVATE)
    private var begun = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var rules by mutableStateOf(Rules.read(prefs.getString(RULES, null).orEmpty()))
        private set

    // What the settings that rules hold were before, and what the rules made them.
    private var before = map(BEFORE)
    private var held = map(HELD)

    /** The project open now, by its id and name; null for none. */
    val project: Pair<String, String>? get() = open()

    /** Keeps the settings as the rules have them from now on: as the user changes one, and as days pass. */
    fun begin() {
        if (begun) return
        begun = true
        scope.launch { snapshotFlow { HeldSetting.entries.map { it.read(settings) } }.collect { turn() } }
        scope.launch {
            while (true) {
                delay(60_000)
                turn()
            }
        }
    }

    /** The rules are looked at again: the day, the open project or the settings may have changed. */
    fun turn() {
        val here = open()?.first
        var now = rules
        // Another value than a rule gave it: the user set it by hand.
        for ((key, value) in held) {
            val s = HeldSetting.of(key) ?: continue
            if (s.read(settings) == value) continue
            now = Rules.overruled(now, key, s.read(settings), here, today())
            before = before - key
        }
        val turned = Rules.turn(now, here, today(), before) { HeldSetting.of(it)?.read?.invoke(settings) }
        val next = turned.before.keys.associateWith { key -> turned.set[key] ?: HeldSetting.of(key)!!.read(settings) }
        // Kept before the settings change: were the app to end in between, they would still be put back.
        if (now != rules || turned.before != before || next != held) {
            rules = now
            before = turned.before
            held = next
            prefs.edit().putString(RULES, Rules.write(now)).putString(BEFORE, write(before)).putString(HELD, write(held)).apply()
        }
        for ((key, value) in turned.set) HeldSetting.of(key)?.takeIf { value in it.values }?.set?.invoke(settings, value)
    }

    fun put(rule: Rule) {
        val i = rules.indexOfFirst { it.id == rule.id }
        rules = if (i < 0) rules + rule else rules.toMutableList().also { it[i] = rule }
        kept()
    }

    fun remove(id: String) {
        rules = rules.filterNot { it.id == id }
        kept()
    }

    private fun kept() {
        prefs.edit().putString(RULES, Rules.write(rules)).apply()
        turn()
    }

    /** What the model is told of them. */
    fun told(): String = Rules.told(rules, open()?.first, today())

    private fun map(key: String): Map<String, String> =
        runCatching { Json.parseToJsonElement(prefs.getString(key, null) ?: "{}").jsonObject.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap() }.getOrDefault(emptyMap())

    private fun write(map: Map<String, String>) = JsonObject(map.mapValues { JsonPrimitive(it.value) }).toString()

    // ---- As actions (ADR 0010) ----

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun last(said: String): LocalDate? = when (said) {
        "today" -> today()
        "this_week" -> today().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        "this_month" -> today().with(TemporalAdjusters.lastDayOfMonth())
        else -> dateOf(said)
    }

    // The setting named and its value; what is wrong with them for one there is not.
    private fun setting(p: JsonObject): Any {
        val key = p.text("setting") ?: return Unit
        val s = HeldSetting.of(key) ?: return ActionResult.Failed(BAD, "there is no setting $key; there are ${HeldSetting.entries.joinToString { it.key }}")
        val value = p.text("value")
        return if (value in s.values) s to value!! else ActionResult.Failed(BAD, "$key may be ${s.values.joinToString()}")
    }

    val actions: List<Action> = listOf(
        action(
            ADD, "Make a rule",
            "Keeps something to be so from now on, when the user says so (always, from now on, 以后都, 今后). text is what they said, as they said it. When it is one of these settings, give setting and value too, " +
                "and it holds without you: ${HeldSetting.entries.joinToString("; ") { s -> "${s.key} (${s.values.joinToString()})" }}. Anything else you will be told each time. this_project for this project only; until its last day: " +
                "today, this_week, this_month or 2026-12-31; leave both out unless the user says so",
            """{"type": "object", "additionalProperties": false, "required": ["text"], "properties": {"text": {"type": "string", "maxLength": ${Rule.MOST_TEXT}}, "setting": {"enum": [${HeldSetting.entries.joinToString { "\"${it.key}\"" }}]},
                "value": {"type": "string"}, "this_project": {"type": "boolean"}, "until": {"type": "string"}}}""",
            """{"text": "以后都用深色", "setting": "theme", "value": "dark"}""", """{"text": "这周回答都用一句话", "until": "this_week"}""",
        ) { p ->
            val held = setting(p)
            val text = p.text("text")
            val until = p.text("until")
            val here = if ((p["this_project"] as? JsonPrimitive)?.booleanOrNull == true) open() ?: return@action ActionResult.Failed("no_project", "no project is open") else null
            when {
                held is ActionResult -> held
                text == null || text.length > Rule.MOST_TEXT -> ActionResult.Failed(BAD, "text is what the user said, up to ${Rule.MOST_TEXT} letters")
                until != null && last(until)?.takeIf { it >= today() } == null -> ActionResult.Failed(BAD, "until is today, this_week, this_month or a day to come, such as ${today().plusDays(7)}")
                rules.size >= Rule.MOST -> ActionResult.Failed(TOO_MANY, "there are ${rules.size} rules already: delete some first")
                else -> {
                    @Suppress("UNCHECKED_CAST")
                    val s = held as? Pair<HeldSetting, String>
                    val rule = Rule(UUID.randomUUID().toString(), text, s?.first?.key, s?.second, here?.first, here?.second, until?.let(::last))
                    put(rule)
                    ActionResult.Done(buildJsonObject { put("id", rule.id) })
                }
            }
        },
        action(
            CHANGE, "Change a rule", "Turns the rule with that id on or off, or changes its words, whether it is for the open project only (this_project), and its last day (until: as in rule.add, or $ALWAYS for none)",
            """{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "string"}, "on": {"type": "boolean"}, "text": {"type": "string", "maxLength": ${Rule.MOST_TEXT}},
                "this_project": {"type": "boolean"}, "until": {"type": "string"}}}""",
            """{"id": "…", "on": false}""",
        ) { p ->
            val rule = rules.firstOrNull { it.id == p.text("id") } ?: return@action ActionResult.Failed(BAD, "there is no such rule")
            val text = p.text("text") ?: rule.text
            val here = when ((p["this_project"] as? JsonPrimitive)?.booleanOrNull) {
                null -> rule.project to rule.projectName
                true -> open() ?: return@action ActionResult.Failed("no_project", "no project is open")
                false -> null to null
            }
            val said = p.text("until")
            val until = if (said == null) rule.until else if (said == ALWAYS) null else last(said)?.takeIf { it >= today() } ?: return@action ActionResult.Failed(BAD, "until is $ALWAYS, today, this_week, this_month or a day to come")
            if (text.length > Rule.MOST_TEXT) return@action ActionResult.Failed(BAD, "text has up to ${Rule.MOST_TEXT} letters")
            // One that had ended and is given more time holds again.
            val on = (p["on"] as? JsonPrimitive)?.booleanOrNull ?: (rule.on || rule.ended(today()))
            put(rule.copy(text = text, project = here.first, projectName = here.second, until = until, on = on, overruled = rule.overruled && !on))
            ActionResult.Done()
        },
        action(DELETE, "Delete a rule", "Deletes the rule with that id", """{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "string"}}}""", """{"id": "…"}""") { p ->
            remove(p.text("id").orEmpty())
            ActionResult.Done()
        },
        action(LIST, "List the rules", "The rules the user set, with their ids", """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}", risk = Risk.VIEW) {
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("rules") {
                        for (r in rules) addJsonObject {
                            put("id", r.id)
                            put("text", r.text)
                            r.setting?.let { put("setting", it) }
                            r.value?.let { put("value", it) }
                            r.projectName?.let { put("project", it) }
                            r.until?.let { put("until", it.toString()) }
                            put("on", r.on)
                        }
                    }
                },
            )
        },
        action(
            SET, "Change a setting",
            "Changes one of the app's settings now, until it is changed again: ${HeldSetting.entries.joinToString("; ") { s -> "${s.key} (${s.values.joinToString()})" }}. When the user wants it so from now on, or until some day, use rule.add",
            """{"type": "object", "additionalProperties": false, "required": ["setting", "value"], "properties": {"setting": {"enum": [${HeldSetting.entries.joinToString { "\"${it.key}\"" }}]}, "value": {"type": "string"}}}""",
            """{"setting": "theme", "value": "dark"}""",
        ) { p ->
            when (val held = setting(p)) {
                is ActionResult -> held
                is Pair<*, *> -> {
                    (held.first as HeldSetting).set(settings, held.second as String)
                    turn()
                    ActionResult.Done()
                }
                else -> ActionResult.Failed(BAD, "say which setting")
            }
        },
    )

    private fun action(id: String, name: String, description: String, params: String, vararg examples: String, risk: Risk = Risk.SETTINGS, run: (JsonObject) -> ActionResult): Action = object : Action {
        override val spec = ActionSpec(id, name, description, Json.parseToJsonElement(params).jsonObject, risk, Stability.PREVIEW, examples = examples.map { Json.parseToJsonElement(it).jsonObject })

        // The pages show them: changed where the pages are drawn.
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = withContext(Dispatchers.Main) { run(params) }
    }

    companion object {
        const val ADD = "rule.add"
        const val CHANGE = "rule.change"
        const val DELETE = "rule.delete"
        const val LIST = "rule.list"

        /** For [CHANGE]: until no day. */
        const val ALWAYS = "always"
        const val SET = "setting.set"
        const val BAD = "bad_rule"
        const val TOO_MANY = "too_many_rules"

        private const val RULES = "rules"
        private const val BEFORE = "before"
        private const val HELD = "held"
    }
}
