package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// What the form fills in for a new feature and asks of every one (ADR 0004, 2026-12-24).
@RunWith(AndroidJUnit4::class)
class FormActionsTest : AnalysisBench("form-rules") {
    private var me: Pair<String?, String>? = null

    @Before
    fun register() = FormActions(workspace) { me }.actions.forEach(registry::register)

    // 样: field points with 岩性, 倾角 (whole), 品位 (real), 采于 (a date), 记于 (a date and time) and 干 (yes or no).
    private fun project() {
        done(run(Workspace.CREATE, """{"name": "表单", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "样", "template": "field-point", "language": "zh"}"""))
        for ((name, type) in listOf("岩性" to "string", "倾角" to "integer", "品位" to "real", "采于" to "date", "记于" to "datetime", "干" to "boolean")) done(run(Workspace.FIELD_ADD, """{"layer": "样", "name": "$name", "type": "$type"}"""))
    }

    private fun add(properties: String, at: Double = 114.0): Long {
        run(Editing.START, """{"layer": "样"}""")
        val added = ok(run(Editing.ADD, """{"layer": "样", "geometry": {"type": "Point", "coordinates": [$at, 30.5]}, "properties": $properties}"""))
        return (added.getValue("fid") as JsonPrimitive).content.toLong()
    }

    private fun ok(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output.jsonObject

    private fun rule(field: String, rule: String) = ok(run(Workspace.FIELD_RULE, """{"layer": "样", "field": "$field"${if (rule.isEmpty()) "" else ", $rule"}}"""))

    private fun defaults(rest: String = "") = ok(run(FormActions.DEFAULTS, """{"layer": "样"$rest}""")).getValue("values").jsonObject.mapValues { (it.value as JsonPrimitive).contentOrNull }

    private fun broken(rest: String) = ok(run(FormActions.CHECK, """{"layer": "样", $rest}""")).getValue("broken").jsonArray.map { b ->
        b.jsonObject.let { o -> listOfNotNull(o["field"], o["what"], o["message"], o["like"]).joinToString(" ") { (it as JsonPrimitive).content } }
    }

    private fun why(o: Outcome) = assertIs<Outcome.Failed>(o, o.toString()).code

    @Test
    fun aNewFeatureGetsWhatTheRulesSay() {
        project()
        assertEquals(emptyMap(), defaults())
        rule("采于", """"default": {"kind": "now"}""")
        rule("记于", """"default": {"kind": "now"}""")
        rule("描述", """"default": {"kind": "now"}""")
        rule("品位", """"default": {"kind": "value", "value": "0.5"}""")
        rule("干", """"default": {"kind": "value", "value": "1"}""")
        // By the position it is to have, and by what the others were given: 0.5 × 100 + 114 = 164.
        rule("倾角", """"default": {"kind": "expr", "expr": "\"品位\" * 100 + round(longitude())"}""")
        val got = defaults(""", "geometry": {"type": "Point", "coordinates": [114.2, 30.5]}, "srs": "EPSG:4490", "values": {"点名": "D001"}""")
        assertEquals(LocalDate.now().toString(), got["采于"])
        assertTrue(abs(java.time.Instant.parse(got["记于"]).epochSecond - System.currentTimeMillis() / 1000) < 60, got["记于"])
        val written = LocalDateTime.parse(got["描述"], DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")).atZone(ZoneId.systemDefault()).toEpochSecond()
        assertTrue(System.currentTimeMillis() / 1000 - written in 0..120, got["描述"])
        assertEquals(listOf("0.5", "true", "164"), listOf(got["品位"], got["干"], got["倾角"]))
        assertTrue("点名" !in got)
        // What is there already stays, and is what the expression goes by.
        assertEquals("214", defaults(""", "geometry": {"type": "Point", "coordinates": [114.2, 30.5]}, "values": {"品位": 1.0, "采于": "2020-01-01"}""")["倾角"])
        // Half a degree of dip is none: the field stays empty rather than getting something near it.
        assertNull(defaults(""", "values": {"品位": 0.005}""")["倾角"])
    }

    @Test
    fun theLastOneIsTheOneAddedLastAndNotATeammates() {
        project()
        rule("岩性", """"default": {"kind": "last"}""")
        assertEquals(emptyMap(), defaults())
        add("""{"点名": "D001", "岩性": "灰岩"}""")
        add("""{"点名": "D002", "岩性": "页岩"}""")
        assertEquals("页岩", defaults()["岩性"])
        ok(run(Editing.SAVE, """{"layer": "样"}"""))
        assertEquals("页岩", defaults()["岩性"])
        // Changed and not saved: as it is now. Deleted: the one before.
        ok(run(Editing.VALUES, """{"layer": "样", "fid": 2, "values": {"岩性": "砂岩"}}"""))
        assertEquals("砂岩", defaults()["岩性"])
        ok(run(Editing.DELETE, """{"layer": "样", "fid": 2}"""))
        assertEquals("灰岩", defaults()["岩性"])
    }

    @Test
    fun aNicknameIsFilledInOnceThereIsOne() {
        project()
        rule("岩性", """"default": {"kind": "me"}""")
        assertEquals(emptyMap(), defaults())
        me = "张三" to "m1"
        assertEquals(mapOf("岩性" to "张三"), defaults().toMap())
        assertEquals(FormActions.BAD_DEFAULT, why(run(Workspace.FIELD_RULE, """{"layer": "样", "field": "倾角", "default": {"kind": "me"}}""")))
    }

    @Test
    fun whatIsNotAsAskedIsSaidAndStillSaved() {
        project()
        rule("岩性", """"required": true""")
        rule("点名", """"unique": true""")
        rule("品位", """"unique": true""")
        rule("倾角", """"check": "\"倾角\" <= 90 OR \"岩性\" = '断层'", "message": "倾角不会超过 90"""")
        assertEquals(listOf("岩性 required"), broken(""""values": {"倾角": 30}"""))
        assertEquals(listOf("岩性 required", "倾角 check 倾角不会超过 90"), broken(""""values": {"岩性": "  ", "倾角": 95}"""))
        // Nothing to go by is no fault, nor is what the condition lets through.
        assertEquals(emptyList(), broken(""""values": {"岩性": "灰岩"}"""))
        assertEquals(emptyList(), broken(""""values": {"岩性": "断层", "倾角": 95}"""))

        val fid = add("""{"点名": "Abc", "岩性": "灰岩", "倾角": 95, "品位": 5.0}""")
        assertEquals(listOf("倾角 check 倾角不会超过 90"), broken(""""fid": $fid"""))
        assertEquals(emptyList(), broken(""""fid": $fid, "values": {"倾角": 45}"""))
        ok(run(Editing.SAVE, """{"layer": "样"}"""))
        assertEquals("95", value(features("样").single(), "倾角"))
        // The same name in other letters and with a space, and 5 for 5.0; not with itself.
        assertEquals(listOf("点名 unique #1", "品位 unique Abc"), broken(""""values": {"点名": " aBC ", "岩性": "页岩", "品位": 5}"""))
        assertEquals(emptyList(), broken(""""fid": 1, "values": {"倾角": 45}"""))
        // One renamed and not saved yet is as it is now.
        ok(run(Editing.VALUES, """{"layer": "样", "fid": 1, "values": {"点名": "D9", "品位": null}}"""))
        assertEquals(emptyList(), broken(""""values": {"点名": "abc", "岩性": "页岩", "品位": 5}"""))
        assertEquals(listOf("点名 unique #1"), broken(""""values": {"点名": "d9", "岩性": "页岩"}"""))
    }

    @Test
    fun aRuleThatCannotBeIsRefusedAndTheOldOneStays() {
        project()
        rule("倾角", """"required": true""")
        fun set(field: String, rest: String) = run(Workspace.FIELD_RULE, """{"layer": "样", "field": "$field", $rest}""")
        assertEquals("not_number", why(set("倾角", """"default": {"kind": "value", "value": "陡"}""")))
        assertEquals(FormActions.BAD_DEFAULT, why(set("倾角", """"default": {"kind": "now"}""")))
        assertEquals(FormActions.BAD_DEFAULT, why(set("倾角", """"default": {"kind": "expr"}""")))
        assertEquals(AnalysisActions.EXPRESSION_FIELD, why(set("倾角", """"check": "\"倾伏\" < 9"""")))
        val bad = assertIs<Outcome.Failed>(set("倾角", """"default": {"kind": "expr", "expr": "1"}, "check": "\"倾角\" < """"))
        assertTrue(bad.message.startsWith(FormActions.IN_CHECK), bad.message)
        assertEquals(AnalysisActions.NO_FIELD, why(set("没有", """"required": true""")))
        assertEquals(listOf("倾角 required"), broken(""""values": {}"""))
    }

    /** By the field's id: a rename keeps the rule and what expressions call the field; a deleted field leaves a condition that asks nothing, and says it is broken. */
    @Test
    fun rulesFollowTheFieldsAndACopyOfTheLayer() {
        project()
        rule("倾角", """"required": true, "check": "\"倾角\" <= 90 AND \"品位\" < 10"""")
        done(run(Workspace.FIELD_RENAME, """{"layer": "样", "field": "倾角", "to": "倾 角"}"""))
        fun field(layer: String, name: String) = ok(run(Workspace.LAYER_INFO, """{"layer": "$layer"}""")).getValue("fields").jsonArray.map { it.jsonObject }.single { it["name"] == JsonPrimitive(name) }
        assertEquals(Json.parseToJsonElement("""{"required": true, "check": "\"倾 角\" <= 90 AND \"品位\" < 10"}"""), field("样", "倾 角")["rule"])
        assertEquals(listOf("倾 角 check"), broken(""""values": {"倾 角": 91, "品位": 1}"""))

        done(run(Workspace.LAYER_CREATE, """{"name": "像样的", "like": "样"}"""))
        assertEquals(field("样", "倾 角")["rule"], field("像样的", "倾 角")["rule"])

        done(run(Workspace.FIELD_DELETE, """{"layer": "样", "field": "品位"}"""))
        assertEquals(JsonPrimitive(true), field("样", "倾 角")["rule_broken"])
        assertEquals(emptyList(), broken(""""values": {"倾 角": 91}"""))
        assertNull(field("像样的", "倾 角")["rule_broken"])

        rule("倾 角", "")
        assertNull(field("样", "倾 角")["rule"])
        assertEquals(emptyMap(), workspace.current!!.forms.filterKeys { id -> workspace.current!!.layers.any { it.id == id && it.name == "样" } })
        // Open again, it is all still there.
        assertIs<Outcome.Done>(run(Workspace.CLOSE, "{}"))
        done(run(Workspace.OPEN, """{"name": "表单"}"""))
        assertEquals(listOf("倾 角 required"), ok(run(FormActions.CHECK, """{"layer": "像样的"}""")).getValue("broken").jsonArray.map { b -> b.jsonObject.let { "${(it["field"] as JsonPrimitive).content} ${(it["what"] as JsonPrimitive).content}" } })
    }
}
